package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.*;
import com.commengine.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@Service
public class AgencyPayoutService {

    private static final Logger log = LoggerFactory.getLogger(AgencyPayoutService.class);
    private static final int CATCH_UP = 12; // cycles retried if the server was down
    private static final Duration GRACE = Duration.ofMinutes(10); // let late gift writes land

    private final AgencyPayoutRepository payouts;
    private final DollarTransactionRepository dollars;
    private final AgencyPayoutSettingsRepository settingsRepo;
    private final AgencyRepository agencies;
    private final AgencyMemberRepository members;
    private final AgencyLevelRepository levels;
    private final WalletTransactionRepository walletTx;
    private final WalletService wallets;
    private final UserRepository users;
    private final TransactionTemplate tx;
    private final PayoutNotifier notifier;

    public AgencyPayoutService(AgencyPayoutRepository payouts, DollarTransactionRepository dollars,
                               AgencyPayoutSettingsRepository settingsRepo, AgencyRepository agencies,
                               AgencyMemberRepository members, AgencyLevelRepository levels,
                               WalletTransactionRepository walletTx, WalletService wallets, UserRepository users,
                               PlatformTransactionManager txm, PayoutNotifier notifier) {
        this.notifier = notifier;
        this.payouts = payouts;
        this.dollars = dollars;
        this.settingsRepo = settingsRepo;
        this.agencies = agencies;
        this.members = members;
        this.levels = levels;
        this.walletTx = walletTx;
        this.wallets = wallets;
        this.users = users;
        this.tx = new TransactionTemplate(txm);
    }

    public AgencyPayoutSettings settings() {
        return settingsRepo.findById(1).orElseGet(AgencyPayoutSettings::new);
    }

    // ------------------------------------------------------------------ settlement

    @Scheduled(fixedDelay = 900_000, initialDelay = 120_000)
    public synchronized void settleDue() {
        convertDueCycles();
        payMonthlyCommission(); // after converting, so the month's last cycle is included
    }

    private void convertDueCycles() {
        AgencyPayoutSettings s = settings();
        if (!s.isEnabled() || s.getStartCycle() == null) return;
        LinkedList<PayoutCycle> due = new LinkedList<>();
        PayoutCycle c = PayoutCycle.current().previous();
        for (int i = 0; i < CATCH_UP && c.key().compareTo(s.getStartCycle()) >= 0; i++, c = c.previous()) {
            if (c.to().plus(GRACE).isBefore(Instant.now())) due.addFirst(c); // oldest first
        }
        if (due.isEmpty()) return;
        List<AgencyLevel> ladder = levels.findAll();
        for (Agency a : agencies.findAll()) {
            if (!a.isActive()) continue;
            for (AgencyMember m : members.findByAgencyIdOrderByJoinedAtAsc(a.getId())) {
                for (PayoutCycle cycle : due) {
                    try {
                        tx.executeWithoutResult(st -> settle(a, m, cycle, ladder, s));
                    } catch (RuntimeException e) {
                        log.error("Payout failed: user {} cycle {}", m.getUserId(), cycle.key(), e);
                    }
                }
            }
        }
    }

    /** Agency commission: both cycles of a month are credited together once that month is over (India time). */
    private void payMonthlyCommission() {
        LocalDate monthStart = LocalDate.now(PayoutCycle.ZONE).withDayOfMonth(1);
        if (monthStart.atStartOfDay(PayoutCycle.ZONE).toInstant().plus(GRACE).isAfter(Instant.now())) monthStart = monthStart.minusMonths(1);
        Map<String, BigDecimal> paid = new LinkedHashMap<>(); // one notification per owner, not one per host
        for (AgencyPayout p : payouts.findCommissionDue(monthStart.toString())) {
            try {
                Boolean done = tx.execute(st -> {
                    if (payouts.claimCommission(p.getId()) != 1) return false;
                    credit(p.getOwnerId(), p.getAgencyUsd(), "COMMISSION", "agency-cycle:" + p.getCycleStart() + ":" + p.getUserId(),
                            "Commission, " + PayoutCycle.of(LocalDate.parse(p.getCycleStart())).label());
                    return true;
                });
                if (Boolean.TRUE.equals(done)) paid.merge(p.getOwnerId(), p.getAgencyUsd(), BigDecimal::add);
            } catch (RuntimeException e) {
                log.error("Commission failed: payout {}", p.getId(), e);
            }
        }
        paid.forEach((ownerId, total) -> notifier.tell(ownerId,
                "Your agency commission of " + PayoutNotifier.usd(total) + " has been added to your dollar balance."));
    }

    private void settle(Agency a, AgencyMember m, PayoutCycle c, List<AgencyLevel> ladder, AgencyPayoutSettings s) {
        if (payouts.existsByUserIdAndCycleStart(m.getUserId(), c.key())) return;
        AgencyPayout p = calculate(a, m, c, ladder, s);
        // No dollars for the host (e.g. no levels set) = keep the beans.
        if (p == null || p.getHostUsd().signum() <= 0) return;
        if (p.getAgencyUsd().signum() > 0) p.setCommissionDue(true);
        payouts.saveAndFlush(p); // the unique key stops a second instance here, before any money moves
        String ref = "agency-cycle:" + c.key();
        wallets.adjust(m.getUserId(), WalletService.BEANS, -p.getBeans(), "AGENCY_CONVERSION", ref,
                "Converted to dollars, " + c.label());
        credit(m.getUserId(), p.getHostUsd(), "HOST_SALARY", ref, "Diamonds converted, " + c.label());
        notifier.tell(m.getUserId(), p.getBeans() + " diamonds (" + c.label() + ") were converted to "
                + PayoutNotifier.usd(p.getHostUsd()) + " and added to your dollar balance.");
    }

    /** What this member's cycle is worth now; null when there is nothing to convert. Writes nothing. */
    private AgencyPayout calculate(Agency a, AgencyMember m, PayoutCycle c, List<AgencyLevel> ladder, AgencyPayoutSettings s) {
        Instant from = m.getJoinedAt().isAfter(c.from()) ? m.getJoinedAt() : c.from();
        if (!from.isBefore(c.to())) return null;
        long gifts = walletTx.sumGiftBeans(m.getUserId(), from, c.to());
        long beans = Math.min(gifts, ((Number) wallets.getBalance(m.getUserId()).get("beans")).longValue());
        if (beans <= 0) return null;
        PayoutMath.Result r = PayoutMath.of(beans, ladder, s.getHostRemainderPercent(), s.getAgencyRemainderPercent());
        boolean owner = AgencyMember.OWNER.equals(m.getRole());
        AgencyPayout p = new AgencyPayout();
        p.setCycleStart(c.key());
        p.setAgencyId(a.getId());
        p.setUserId(m.getUserId());
        p.setOwnerId(a.getOwnerId());
        p.setRole(m.getRole());
        p.setBeans(beans);
        p.setLevel(r.level());
        p.setRemainderBeans(r.remainderBeans());
        p.setRemainderUsd(r.hostRemainderUsd());
        p.setHostUsd(r.hostUsd());
        p.setAgencyUsd(owner ? BigDecimal.ZERO : r.agencyUsd());
        return p;
    }

    private void credit(String userId, BigDecimal amount, String type, String ref, String note) {
        DollarTransaction t = new DollarTransaction();
        t.setUserId(userId);
        t.setAmount(amount);
        t.setType(type);
        t.setRef(ref);
        t.setNote(note);
        dollars.save(t);
    }

    // ------------------------------------------------------------------ app

    /** Dollar balance + every cycle: the caller's own conversion and, for owners, commission per host. */
    public Map<String, Object> history(User user) {
        boolean member = members.findByUserId(user.getId()).isPresent();
        List<AgencyPayout> list = payouts.findByUserIdOrOwnerIdOrderByCycleStartDesc(user.getId(), user.getId());
        Map<String, User> um = userMap(list.stream().map(AgencyPayout::getUserId).toList());
        Map<String, Map<String, Object>> cycles = new LinkedHashMap<>();
        for (AgencyPayout p : list) {
            Map<String, Object> c = cycles.computeIfAbsent(p.getCycleStart(), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("cycleStart", k);
                m.put("label", PayoutCycle.of(LocalDate.parse(k)).label());
                m.put("own", null);
                m.put("commissionUsd", BigDecimal.ZERO);
                m.put("commissions", new ArrayList<Map<String, Object>>());
                m.put("totalUsd", BigDecimal.ZERO);
                m.put("commissionPending", false);
                return m;
            });
            BigDecimal add = BigDecimal.ZERO;
            if (p.getUserId().equals(user.getId())) {
                c.put("own", row(p));
                add = add.add(p.getHostUsd());
            }
            if (p.getOwnerId().equals(user.getId()) && p.getAgencyUsd().signum() > 0) {
                Map<String, Object> r = row(p);
                r.put("name", um.containsKey(p.getUserId()) ? um.get(p.getUserId()).getName() : "Host");
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rows = (List<Map<String, Object>>) c.get("commissions");
                rows.add(r);
                c.put("commissionUsd", ((BigDecimal) c.get("commissionUsd")).add(p.getAgencyUsd()));
                if (Boolean.TRUE.equals(p.getCommissionDue())) c.put("commissionPending", true);
                else add = add.add(p.getAgencyUsd()); // the total is only what has reached the balance
            }
            c.put("totalUsd", ((BigDecimal) c.get("totalUsd")).add(add));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("showDollarWallet", member && settings().isShowDollarWallet());
        out.put("balanceUsd", dollars.balance(user.getId()));
        out.put("cycles", new ArrayList<>(cycles.values()));
        out.put("adjustments", dollars.findByUserIdOrderByCreatedAtDesc(user.getId()).stream()
                .filter(t -> "ADMIN_ADJUST".equals(t.getType())).map(t -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", t.getId());
                    m.put("amount", t.getAmount());
                    m.put("note", t.getNote());
                    m.put("createdAt", t.getCreatedAt());
                    return m;
                }).toList());
        return out;
    }

    private static Map<String, Object> row(AgencyPayout p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", p.getUserId());
        m.put("role", p.getRole());
        m.put("beans", p.getBeans());
        m.put("level", p.getLevel());
        m.put("remainderBeans", p.getRemainderBeans());
        m.put("remainderUsd", p.getRemainderUsd());
        m.put("hostUsd", p.getHostUsd());
        m.put("agencyUsd", p.getAgencyUsd());
        return m;
    }

    private Map<String, User> userMap(Collection<String> ids) {
        Map<String, User> um = new HashMap<>();
        users.findAllById(ids).forEach(u -> um.put(u.getId(), u));
        return um;
    }

    // ------------------------------------------------------------------ admin

    /** Paid rows for the cycle, plus estimates for members not converted yet (running or pending cycle). */
    public Map<String, Object> adminCycle(int back) {
        PayoutCycle c = PayoutCycle.current();
        for (int i = 0; i < Math.max(0, Math.min(back, 48)); i++) c = c.previous();
        AgencyPayoutSettings s = settings();
        List<AgencyLevel> ladder = levels.findAll();
        Map<String, Agency> ags = new HashMap<>();
        agencies.findAll().forEach(a -> ags.put(a.getId(), a));

        List<AgencyPayout> list = new ArrayList<>(payouts.findByCycleStart(c.key()));
        Set<String> paid = new HashSet<>();
        list.forEach(p -> paid.add(p.getUserId()));
        boolean open = back == 0 || (s.isEnabled() && s.getStartCycle() != null && c.key().compareTo(s.getStartCycle()) >= 0);
        if (open) {
            for (AgencyMember m : members.findAll()) {
                Agency a = ags.get(m.getAgencyId());
                if (a == null || !a.isActive() || paid.contains(m.getUserId())) continue;
                AgencyPayout p = calculate(a, m, c, ladder, s);
                if (p != null) list.add(p);
            }
        }
        Map<String, User> um = userMap(list.stream().flatMap(p -> java.util.stream.Stream.of(p.getUserId(), p.getOwnerId())).toList());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (AgencyPayout p : list) {
            Map<String, Object> m = row(p);
            Agency a = ags.get(p.getAgencyId());
            User u = um.get(p.getUserId());
            User o = um.get(p.getOwnerId());
            m.put("agencyId", p.getAgencyId());
            m.put("agencyName", a == null ? "Deleted agency" : a.getName());
            m.put("name", u == null ? "Unknown user" : u.getName());
            m.put("publicId", u == null ? null : u.getPublicId());
            m.put("ownerId", p.getOwnerId());
            m.put("ownerName", o == null ? "Unknown user" : o.getName());
            m.put("paid", p.getId() != null);
            m.put("balanceUsd", dollars.balance(p.getUserId()));
            m.put("ownerBalanceUsd", dollars.balance(p.getOwnerId()));
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("label", c.label());
        out.put("settings", settings());
        out.put("rows", rows);
        return out;
    }

    @Transactional
    public AgencyPayoutSettings update(Boolean enabled, Integer hostPercent, Integer agencyPercent, Boolean showWallet) {
        AgencyPayoutSettings s = settings();
        for (Integer v : new Integer[]{hostPercent, agencyPercent}) {
            if (v != null && (v < 0 || v > 100)) throw ApiException.badRequest("Percent must be 0 to 100");
        }
        if (hostPercent != null) s.setHostRemainderPercent(hostPercent);
        if (agencyPercent != null) s.setAgencyRemainderPercent(agencyPercent);
        if (showWallet != null) s.setShowDollarWallet(showWallet);
        if (enabled != null) {
            // switching on starts from the running cycle, so older beans are never converted
            if (enabled && !s.isEnabled()) s.setStartCycle(PayoutCycle.current().key());
            s.setEnabled(enabled);
        }
        return settingsRepo.save(s);
    }

    /** Admin correction or cash-out: positive adds, negative deducts. Never below zero. */
    @Transactional
    public synchronized BigDecimal adjust(String userId, BigDecimal amount, String note) {
        if (userId == null || users.lockById(userId).isEmpty()) throw ApiException.notFound("User not found");
        if (amount == null) throw ApiException.badRequest("Enter an amount");
        BigDecimal value = amount.setScale(2, RoundingMode.DOWN);
        if (value.signum() == 0) throw ApiException.badRequest("Amount must not be zero");
        if (dollars.balance(userId).add(value).signum() < 0) throw ApiException.unprocessable("Insufficient dollar balance");
        credit(userId, value, "ADMIN_ADJUST", UUID.randomUUID().toString(), note);
        notifier.tell(userId, PayoutNotifier.usd(value) + (value.signum() > 0 ? " was added to" : " was deducted from")
                + " your dollar balance." + (note == null || note.isBlank() ? "" : " Note: " + note.trim()));
        return dollars.balance(userId);
    }
}
