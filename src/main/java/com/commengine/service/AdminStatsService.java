package com.commengine.service;

import com.commengine.entity.*;
import com.commengine.repository.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
@Transactional(readOnly = true)
public class AdminStatsService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    private static final int TREND = 6; // cycles shown in the history bars

    /** Rocket keeps its own bet table; the other games share game_bets. */
    private static final String BETS = "(select id, user_id, game, round, amount, payout, settled, created_at from game_bets "
            + "union all select id, user_id, 'rocket' as game, round, amount, payout, settled, created_at from rocket_bets) b";
    private static final String SUMS = "coalesce(sum(b.amount),0) as coins_in, coalesce(sum(b.payout),0) as coins_out, "
            + "count(*) as bets, count(distinct b.user_id) as players";

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final AgencyRepository agencies;
    private final AgencyMemberRepository members;
    private final BdProfileRepository bds;
    private final DirectHostRepository directHosts;
    private final WalletTransactionRepository walletTx;

    private final AgencyLevelRepository levels;
    private final SuperAdminSettingsRepository superSettings;
    private final TargetSnapshotRepository snapshots;
    private final GiftLogRepository giftLogs;

    public AdminStatsService(AgencyLevelRepository levels, SuperAdminSettingsRepository superSettings,
                             TargetSnapshotRepository snapshots, GiftLogRepository giftLogs, JdbcTemplate jdbc, UserRepository users, AgencyRepository agencies, AgencyMemberRepository members,
                             BdProfileRepository bds, DirectHostRepository directHosts, WalletTransactionRepository walletTx) {
        this.levels = levels;
        this.superSettings = superSettings;
        this.snapshots = snapshots;
        this.giftLogs = giftLogs;
        this.jdbc = jdbc;
        this.users = users;
        this.agencies = agencies;
        this.members = members;
        this.bds = bds;
        this.directHosts = directHosts;
        this.walletTx = walletTx;
    }

    // ------------------------------------------------------------------ games

    /** coins_in = coins players bet, coins_out = coins paid back as winnings. */
    public Map<String, Object> gameStats(int days) {
        int n = Math.max(1, Math.min(days, 180));
        LocalDate today = LocalDate.now(ZONE);
        LocalDate first = today.minusDays(n - 1L);
        OffsetDateTime from = first.atStartOfDay(ZONE).toOffsetDateTime();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("allTime", jdbc.queryForMap("select " + SUMS + " from " + BETS));
        out.put("today", jdbc.queryForMap("select " + SUMS + " from " + BETS + " where b.created_at >= ?",
                today.atStartOfDay(ZONE).toOffsetDateTime()));
        out.put("range", jdbc.queryForMap("select " + SUMS + " from " + BETS + " where b.created_at >= ?", from));
        out.put("games", jdbc.queryForList("select b.game, " + SUMS + " from " + BETS
                + " where b.created_at >= ? group by b.game order by coins_in desc", from));

        Map<String, Map<String, Object>> byDay = new HashMap<>();
        jdbc.queryForList("select to_char(b.created_at at time zone 'Asia/Kolkata', 'YYYY-MM-DD') as day, " + SUMS
                + " from " + BETS + " where b.created_at >= ? group by 1", from)
                .forEach(r -> byDay.put((String) r.get("day"), r));
        List<Map<String, Object>> daily = new ArrayList<>(); // oldest first, empty days included
        for (LocalDate d = first; !d.isAfter(today); d = d.plusDays(1)) {
            daily.add(byDay.getOrDefault(d.toString(),
                    Map.of("day", d.toString(), "coins_in", 0, "coins_out", 0, "bets", 0, "players", 0)));
        }
        out.put("daily", daily);
        return out;
    }

    /**
     * One game's result over the last N hours. profit = coins bet minus coins paid back, settled bets only,
     * so a round still running is never counted as profit (it is reported as "pending").
     */
    public Map<String, Object> gameWindow(String game, int hours) {
        int h = Math.max(1, Math.min(hours, 720));
        String g = game == null ? "" : game.trim();
        Instant to = Instant.now();
        Instant from = to.minus(Duration.ofHours(h));
        OffsetDateTime f = from.atOffset(ZoneOffset.UTC), t = to.atOffset(ZoneOffset.UTC);

        String sums = "coalesce(sum(b.amount) filter (where b.settled),0) as coins_in, "
                + "coalesce(sum(b.payout) filter (where b.settled),0) as coins_out, "
                + "coalesce(sum(b.amount) filter (where not b.settled),0) as pending, "
                + "count(*) as bets, count(distinct b.user_id) as players";
        String where = " from " + BETS + " where b.game = ? and b.created_at >= ? and b.created_at <= ?";

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("game", g);
        out.put("hours", h);
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("total", jdbc.queryForMap("select " + sums + where, g, f, t));
        // ago = 0 is the most recent 60 minutes, 1 the 60 minutes before that, and so on.
        out.put("hourly", jdbc.queryForList("select least(floor(extract(epoch from (cast(? as timestamptz) - b.created_at)) / 3600), "
                + (h - 1) + ")::int as ago, " + sums + where + " group by 1 order by 1", t, g, f, t));
        return out;
    }

    public Map<String, Object> betHistory(String game, int page, int size, String from, String to) {
        int s = Math.max(1, Math.min(size, 100));
        int p = Math.max(0, page);
        String g = game == null ? "" : game.trim();
        List<String> conditions = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (!g.isEmpty()) {
            conditions.add("b.game = ?");
            args.add(g);
        }
        if (from != null && !from.isBlank()) {
            conditions.add("b.created_at >= ?");
            args.add(Instant.parse(from).atOffset(ZoneOffset.UTC));
        }
        if (to != null && !to.isBlank()) {
            conditions.add("b.created_at <= ?");
            args.add(Instant.parse(to).atOffset(ZoneOffset.UTC));
        }
        String where = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);
        long total = jdbc.queryForObject("select count(*) from " + BETS + where, Long.class, args.toArray());
        args.add(s);
        args.add((long) p * s);
        List<Map<String, Object>> items = jdbc.queryForList(
                "select b.id, b.game, b.round, b.amount, b.payout, b.settled, "
                        + "to_char(b.created_at at time zone 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') as at, b.user_id from "
                        + BETS + where + " order by b.created_at desc, b.id limit ? offset ?", args.toArray());
        Map<String, User> um = userMap(items.stream().map(r -> (String) r.get("user_id")).toList());
        items.forEach(r -> r.put("user", slim(um.get((String) r.get("user_id")))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total);
        out.put("page", p);
        out.put("pages", (total + s - 1) / s);
        return out;
    }

    /** One row per game round: everyone's bets and winnings added up. */
    public Map<String, Object> betRounds(String game, int page, int size, String from, String to) {
        int s = Math.max(1, Math.min(size, 100));
        int p = Math.max(0, page);
        List<Object> args = new ArrayList<>();
        String where = betFilter(game, from, to, args);
        long total = jdbc.queryForObject("select count(*) from (select 1 from " + BETS + where + " group by b.game, b.round) x",
                Long.class, args.toArray());
        args.add(s);
        args.add((long) p * s);
        List<Map<String, Object>> items = jdbc.queryForList(
                "select b.game, b.round, count(distinct b.user_id) as players, sum(b.amount) as bet, sum(b.payout) as won, "
                        + "bool_and(b.settled) as settled, "
                        + "to_char(max(b.created_at) at time zone 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS\"Z\"') as at from "
                        + BETS + where + " group by b.game, b.round order by max(b.created_at) desc, b.game limit ? offset ?",
                args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total);
        out.put("page", p);
        out.put("pages", (total + s - 1) / s);
        return out;
    }

    /** One round, one row per player: all of that player's bets added up. */
    public Map<String, Object> roundPlayers(String game, long round, String from, String to) {
        List<Object> args = new ArrayList<>();
        String where = betFilter(game, from, to, args);
        args.add(round);
        List<Map<String, Object>> items = jdbc.queryForList(
                "select b.user_id, sum(b.amount) as bet, sum(b.payout) as won, bool_and(b.settled) as settled from "
                        + BETS + where + (where.isEmpty() ? " where " : " and ") + "b.round = ? group by b.user_id order by bet desc, b.user_id",
                args.toArray());
        Map<String, User> um = userMap(items.stream().map(r -> (String) r.get("user_id")).toList());
        items.forEach(r -> r.put("user", slim(um.get((String) r.get("user_id")))));
        return Map.of("items", items);
    }

    private static String betFilter(String game, String from, String to, List<Object> args) {
        List<String> conditions = new ArrayList<>();
        if (game != null && !game.isBlank()) {
            conditions.add("b.game = ?");
            args.add(game.trim());
        }
        if (from != null && !from.isBlank()) {
            conditions.add("b.created_at >= ?");
            args.add(Instant.parse(from).atOffset(ZoneOffset.UTC));
        }
        if (to != null && !to.isBlank()) {
            conditions.add("b.created_at <= ?");
            args.add(Instant.parse(to).atOffset(ZoneOffset.UTC));
        }
        return conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);
    }

    // ------------------------------------------------------------------ 15-day gift collection

    private record Cycle(LocalDate first, LocalDate last) {
        Instant from() { return first.atStartOfDay(ZONE).toInstant(); }
        Instant to() { return last.plusDays(1).atStartOfDay(ZONE).toInstant(); }
        String label() {
            return first.getDayOfMonth() + "–" + last.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH));
        }
        /** 1st–15th or 16th–end of month. */
        static Cycle of(LocalDate d) {
            return d.getDayOfMonth() <= 15
                    ? new Cycle(d.withDayOfMonth(1), d.withDayOfMonth(15))
                    : new Cycle(d.withDayOfMonth(16), d.withDayOfMonth(d.lengthOfMonth()));
        }
        Cycle previous() { return of(first.minusDays(1)); }
    }

    public Map<String, Object> collections(int back) {
        int b = Math.max(0, Math.min(back, 48));
        LocalDate today = LocalDate.now(ZONE);
        Cycle selected = Cycle.of(today);
        for (int i = 0; i < b; i++) selected = selected.previous();
        LinkedList<Cycle> cycles = new LinkedList<>(); // oldest first, selected last
        for (Cycle c = selected; cycles.size() < TREND; c = c.previous()) cycles.addFirst(c);

        List<AgencyMember> allMembers = members.findAll();
        List<DirectHost> direct = directHosts.findAll();

        // When each host joined: gifts from before that don't count for the team (same rule as agency salary).
        Map<String, Instant> joined = new LinkedHashMap<>();
        direct.forEach(d -> joined.put(d.getUserId(), d.getCreatedAt()));
        allMembers.forEach(m -> joined.put(m.getUserId(), m.getJoinedAt()));

        Map<String, long[]> beans = new HashMap<>();
        joined.keySet().forEach(id -> beans.put(id, new long[TREND]));
        Map<String, long[]> coins = new HashMap<>();
        joined.keySet().forEach(id -> coins.put(id, new long[TREND]));
        for (int i = 0; i < TREND; i++) {
            Cycle c = cycles.get(i);
            Map<String, Long> sums = new HashMap<>();
            for (Object[] r : walletTx.sumGiftBeansByUser(c.from(), c.to())) sums.put((String) r[0], ((Number) r[1]).longValue());
            Map<String, Long> coinSums = new HashMap<>();
            if (!joined.isEmpty()) {
                for (Object[] r : giftLogs.sumByReceiver(joined.keySet(), c.from(), c.to())) coinSums.put((String) r[0], ((Number) r[1]).longValue());
            }
            for (var e : joined.entrySet()) {
                Instant j = e.getValue();
                if (!j.isBefore(c.to())) continue;
                beans.get(e.getKey())[i] = j.isAfter(c.from())
                        ? walletTx.sumGiftBeans(e.getKey(), j, c.to())
                        : sums.getOrDefault(e.getKey(), 0L);
                coins.get(e.getKey())[i] = j.isAfter(c.from())
                        ? giftLogs.sumReceivedByIds(List.of(e.getKey()), j, c.to())
                        : coinSums.getOrDefault(e.getKey(), 0L);
            }
        }

        // Past cycles use the saved target. The running cycle, or a cycle never saved, uses today's numbers.
        Map<String, Long> live = currentTargets();
        Map<String, Map<String, Long>> saved = new HashMap<>();
        snapshots.findByCycleStartIn(cycles.stream().map(c -> c.first().toString()).toList())
                .forEach(x -> saved.computeIfAbsent(x.getCycleStart(), k -> new HashMap<>()).put(x.getKey(), x.getTarget()));
        Cycle running = Cycle.of(today);
        List<Map<String, Long>> targets = new ArrayList<>();
        List<Boolean> estimated = new ArrayList<>();
        for (Cycle c : cycles) {
            Map<String, Long> old = c.equals(running) ? null : saved.get(c.first().toString());
            targets.add(old == null ? live : old);
            estimated.add(old == null && !c.equals(running));
        }

        List<Agency> ags = agencies.findAll();
        List<BdProfile> bdList = bds.findAll();
        List<User> supers = users.findBySuperAdminTrueOrderByNameAsc();

        Set<String> ids = new HashSet<>(joined.keySet());
        bdList.forEach(x -> ids.add(x.getUserId()));
        Map<String, User> um = userMap(ids);

        Map<String, List<String>> agencyHosts = new HashMap<>();
        allMembers.forEach(m -> agencyHosts.computeIfAbsent(m.getAgencyId(), k -> new ArrayList<>()).add(m.getUserId()));

        List<Map<String, Object>> hostRows = new ArrayList<>();
        for (AgencyMember m : allMembers) {
            Map<String, Object> row = node(m.getUserId(), slim(um.get(m.getUserId())), beans.get(m.getUserId()));
            row.put("agencyId", m.getAgencyId());
            row.put("coins", coins.get(m.getUserId()));
            hostTargets(row, beans.get(m.getUserId()), targets);
            hostRows.add(row);
        }
        for (DirectHost d : direct) {
            Map<String, Object> row = node(d.getUserId(), slim(um.get(d.getUserId())), beans.get(d.getUserId()));
            row.put("superAdminId", d.getSuperAdminId());
            row.put("coins", coins.get(d.getUserId()));
            hostTargets(row, beans.get(d.getUserId()), targets);
            hostRows.add(row);
        }

        List<Map<String, Object>> agencyRows = new ArrayList<>();
        for (Agency a : ags) {
            List<String> hosts = agencyHosts.getOrDefault(a.getId(), List.of());
            Map<String, Object> row = node(a.getId(), Map.of("name", a.getName(), "publicId", a.getCode()), total(hosts, beans));
            row.put("bdUserId", a.getBdUserId());
            row.put("superAdminId", a.getSuperAdminId());
            row.put("hostCount", hosts.size());
            teamTargets(row, total(hosts, coins), targets.stream().map(t -> t.getOrDefault("AG:" + a.getSuperAdminId(), 0L)).toList());
            agencyRows.add(row);
        }

        List<Map<String, Object>> bdRows = new ArrayList<>();
        for (BdProfile p : bdList) {
            List<Agency> mine = ags.stream().filter(a -> p.getUserId().equals(a.getBdUserId())).toList();
            Set<String> hosts = new HashSet<>();
            mine.forEach(a -> hosts.addAll(agencyHosts.getOrDefault(a.getId(), List.of())));
            Map<String, Object> row = node(p.getUserId(), slim(um.get(p.getUserId())), total(hosts, beans));
            row.put("superAdminId", p.getSuperAdminId());
            row.put("agencyCount", mine.size());
            row.put("hostCount", hosts.size());
            // a BD has no target of its own: it is the per-agency target of each of its agencies added up
            teamTargets(row, total(hosts, coins), targets.stream()
                    .map(t -> mine.stream().mapToLong(a -> t.getOrDefault("AG:" + a.getSuperAdminId(), 0L)).sum()).toList());
            bdRows.add(row);
        }

        List<Map<String, Object>> superRows = new ArrayList<>();
        for (User u : supers) {
            List<Agency> mine = ags.stream().filter(a -> u.getId().equals(a.getSuperAdminId())).toList();
            Set<String> hosts = new HashSet<>(); // a set, so nobody is counted twice
            mine.forEach(a -> hosts.addAll(agencyHosts.getOrDefault(a.getId(), List.of())));
            direct.stream().filter(d -> u.getId().equals(d.getSuperAdminId())).forEach(d -> hosts.add(d.getUserId()));
            Map<String, Object> row = node(u.getId(), slim(u), total(hosts, beans));
            row.put("bdCount", bdList.stream().filter(x -> u.getId().equals(x.getSuperAdminId())).count());
            row.put("agencyCount", mine.size());
            row.put("hostCount", hosts.size());
            teamTargets(row, total(hosts, coins), targets.stream().map(t -> t.getOrDefault("SA:" + u.getId(), 0L)).toList());
            superRows.add(row);
        }

        Map<String, Object> cycle = new LinkedHashMap<>();
        cycle.put("back", b);
        cycle.put("label", selected.label());
        cycle.put("daysLeft", b == 0 ? selected.last().toEpochDay() - today.toEpochDay() + 1 : 0);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cycle", cycle);
        out.put("cycleLabels", cycles.stream().map(Cycle::label).toList());
        out.put("estimated", estimated);
        List<String> options = new ArrayList<>(); // index = "back"
        for (Cycle c = running; options.size() <= 48; c = c.previous()) options.add(c.label());
        out.put("options", options);
        out.put("superAdmins", superRows);
        out.put("bds", bdRows);
        out.put("agencies", agencyRows);
        out.put("hosts", hostRows);
        return out;
    }

    /** Keeps the running cycle's targets up to date; the last save before it ends is what history shows. */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 30_000)
    @Transactional
    public void saveTargets() {
        String start = Cycle.of(LocalDate.now(ZONE)).first().toString();
        snapshots.saveAll(currentTargets().entrySet().stream()
                .map(e -> new TargetSnapshot(start, e.getKey(), e.getValue())).toList());
    }

    private Map<String, Long> currentTargets() {
        Map<String, Long> t = new HashMap<>();
        superSettings.findAll().forEach(s -> {
            t.put("SA:" + s.getUserId(), s.getTargetCoins());
            t.put("AG:" + s.getUserId(), s.getAgencyTargetCoins());
        });
        levels.findAllByOrderByLevelAsc().forEach(l -> t.put("LEVEL:" + l.getLevel(), l.getDiamonds()));
        return t;
    }

    private static void teamTargets(Map<String, Object> row, long[] done, List<Long> target) {
        row.put("done", done);
        row.put("target", target);
    }

    /** A host's target is the next salary level. "level" is the one reached in that cycle. */
    private static void hostTargets(Map<String, Object> row, long[] beans, List<Map<String, Long>> targets) {
        List<Long> target = new ArrayList<>();
        List<Integer> reached = new ArrayList<>();
        for (int i = 0; i < TREND; i++) {
            long have = beans[i], next = 0, top = 0;
            int level = 0;
            for (var e : targets.get(i).entrySet()) {
                if (!e.getKey().startsWith("LEVEL:")) continue;
                long need = e.getValue();
                top = Math.max(top, need);
                if (have >= need) level = Math.max(level, Integer.parseInt(e.getKey().substring(6)));
                else if (next == 0 || need < next) next = need;
            }
            target.add(next > 0 ? next : top);
            reached.add(level);
        }
        row.put("done", beans);
        row.put("target", target);
        row.put("level", reached);
    }

    // ------------------------------------------------------------------ helpers

    private static long[] total(Collection<String> ids, Map<String, long[]> beans) {
        long[] sum = new long[TREND];
        for (String id : ids) {
            long[] v = beans.get(id);
            if (v != null) for (int i = 0; i < TREND; i++) sum[i] += v[i];
        }
        return sum;
    }

    private static Map<String, Object> node(String id, Map<String, Object> info, long[] trend) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", info == null ? "Unknown user" : info.get("name"));
        m.put("publicId", info == null ? null : info.get("publicId"));
        m.put("beans", trend[TREND - 1]);
        m.put("trend", trend);
        return m;
    }

    private Map<String, User> userMap(Collection<String> ids) {
        Map<String, User> um = new HashMap<>();
        users.findAllById(ids).forEach(u -> um.put(u.getId(), u));
        return um;
    }

    private static Map<String, Object> slim(User u) {
        if (u == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", u.getName());
        m.put("publicId", u.getPublicId());
        return m;
    }
}
