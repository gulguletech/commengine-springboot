package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.AdminBdRequests;
import com.commengine.dto.SuperAdminRequests;
import com.commengine.entity.*;
import com.commengine.repository.*;
import com.commengine.security.AdminLoginRateLimiter;
import com.commengine.security.JwtService;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Managers. Admin side: create / list / reset password / target / on-off.
 * Manager panel side: sign in, see the whole team under them and its gift collection (the "manager target"),
 * add super admins / BDs / agencies / hosts, and give store items, official items and VIPs for a few days.
 *
 * "Under a manager" is worked out from the tree, never copied: a super admin, BD, agency or host added straight to a
 * manager carries that manager's id; everything below it (BDs of that super admin, hosts of that agency ...) follows.
 */
@Service
public class ManagerService {

    // ---- what a manager may give (change here) ----
    public static final int MAX_STORE_DAYS = 30;     // normal store items
    public static final int MAX_OFFICIAL_DAYS = 7;   // official-only items
    public static final int MAX_VIP_DAYS = 7;
    public static final int MAX_VIP_LEVEL = 7;       // VIP 2, 4, 5, 6, 7 (not 8)

    private static final long MAX_TARGET = 1_000_000_000_000L;
    private static final String PW_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final SecureRandom RNG = new SecureRandom();

    private final ManagerRepository managers;
    private final UserRepository users;
    private final SuperAdminSettingsRepository superSettings;
    private final BdProfileRepository bds;
    private final AgencyRepository agencies;
    private final AgencyMemberRepository members;
    private final DirectHostRepository directHosts;
    private final OfficialGrantRepository officialGrants;
    private final VipGrantRepository vipGrants;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final AdminLoginRateLimiter limiter;
    private final AdminStatsService stats;
    private final SuperAdminService superAdminService;
    private final BdService bdService;
    private final AgencyService agencyService;
    private final StoreService store;
    private final VipService vip;
    private final RoleDefaultsService roleDefaults;
    private final SocketIOServer server;
    private final String dummyHash;

    public ManagerService(ManagerRepository managers, UserRepository users, SuperAdminSettingsRepository superSettings,
                          BdProfileRepository bds, AgencyRepository agencies, AgencyMemberRepository members,
                          DirectHostRepository directHosts, OfficialGrantRepository officialGrants, VipGrantRepository vipGrants,
                          PasswordEncoder encoder, JwtService jwt, AdminLoginRateLimiter limiter, AdminStatsService stats,
                          SuperAdminService superAdminService, BdService bdService, AgencyService agencyService,
                          StoreService store, VipService vip, RoleDefaultsService roleDefaults, SocketIOServer server) {
        this.managers = managers; this.users = users; this.superSettings = superSettings; this.bds = bds;
        this.agencies = agencies; this.members = members; this.directHosts = directHosts;
        this.officialGrants = officialGrants; this.vipGrants = vipGrants; this.encoder = encoder; this.jwt = jwt;
        this.limiter = limiter; this.stats = stats; this.superAdminService = superAdminService; this.bdService = bdService;
        this.agencyService = agencyService; this.store = store; this.vip = vip; this.roleDefaults = roleDefaults;
        this.server = server;
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    // ================================================================== admin side

    /** Returns the manager plus the generated password (the only time it is shown). */
    @Transactional
    public Map<String, Object> create(String name, String phone, Long targetCoins) {
        name = name == null ? "" : name.trim();
        phone = phone == null ? "" : phone.trim();
        if (name.isEmpty() || name.length() > 100) throw ApiException.badRequest("Name is required");
        if (!phone.matches("^\\+?[0-9]{7,15}$")) throw ApiException.badRequest("Enter a valid phone number");
        if (managers.existsByPhone(phone)) throw ApiException.conflict("A manager with this phone already exists");
        long target = targetCoins == null ? 0 : targetCoins;
        if (target < 0 || target > MAX_TARGET) throw ApiException.badRequest("Invalid target");

        String managerId;
        do { managerId = "MG" + (100000 + RNG.nextInt(900000)); } while (managers.existsByManagerId(managerId));
        String password = newPassword();

        Manager m = new Manager();
        m.setManagerId(managerId);
        m.setName(name);
        m.setPhone(phone);
        m.setPasswordHash(encoder.encode(password));
        m.setTargetCoins(target);
        managers.save(m);

        Map<String, Object> out = toMap(m);
        out.put("password", password);
        return out;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list() {
        return managers.findAll().stream()
                .sorted(Comparator.comparing(Manager::getCreatedAt).reversed())
                .map(m -> { Map<String, Object> o = toMap(m); o.put("counts", counts(scope(m.getId()))); return o; })
                .toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> details(String id) {
        Manager m = require(id);
        Map<String, Object> o = toMap(m);
        o.put("counts", counts(scope(m.getId())));
        return o;
    }

    @Transactional
    public Map<String, Object> resetPassword(String id) {
        Manager m = require(id);
        String password = newPassword();
        m.setPasswordHash(encoder.encode(password));
        m.setPasswordChangedAt(Instant.now()); // signs the manager out everywhere
        managers.save(m);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("managerId", m.getManagerId());
        out.put("password", password);
        return out;
    }

    @Transactional
    public Map<String, Object> update(String id, String name, Long targetCoins, Boolean active) {
        Manager m = require(id);
        if (name != null) {
            if (name.trim().isEmpty() || name.trim().length() > 100) throw ApiException.badRequest("Name is required");
            m.setName(name.trim());
        }
        if (targetCoins != null) {
            if (targetCoins < 0 || targetCoins > MAX_TARGET) throw ApiException.badRequest("Invalid target");
            m.setTargetCoins(targetCoins);
        }
        if (active != null) m.setActive(active);
        managers.save(m);
        return toMap(m);
    }

    // ================================================================== panel: sign in

    @Transactional
    public Map<String, Object> login(String managerId, String password, String ip) {
        if (managerId == null || managerId.isBlank() || password == null || password.isBlank())
            throw ApiException.badRequest("Manager ID and password are required");
        String key = "manager:" + ip;
        limiter.checkAllowed(key);
        Manager m = managers.findByManagerId(managerId.trim().toUpperCase()).orElse(null);
        boolean ok = encoder.matches(password, m != null ? m.getPasswordHash() : dummyHash);
        if (m == null || !ok) {
            limiter.recordFailure(key);
            throw ApiException.unauthorized("Invalid manager ID or password");
        }
        if (!m.isActive()) throw ApiException.unauthorized("This manager account is turned off");
        limiter.recordSuccess(key);
        m.setLastLoginAt(Instant.now());
        managers.save(m);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("token", jwt.signManagerToken(m.getId(), m.getPasswordChangedAt().getEpochSecond()));
        data.put("expiresInMs", jwt.getAdminExpirationMs());
        data.put("manager", me(m));
        return data;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> me(Manager m) {
        Manager fresh = managers.findById(m.getId()).orElseThrow();
        Map<String, Object> o = toMap(fresh);
        o.put("counts", counts(scope(fresh.getId())));
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("storeDays", MAX_STORE_DAYS);
        limits.put("officialDays", MAX_OFFICIAL_DAYS);
        limits.put("vipDays", MAX_VIP_DAYS);
        List<Integer> levels = new ArrayList<>();
        for (int l : VipService.LEVELS) if (l <= MAX_VIP_LEVEL) levels.add(l);
        limits.put("vipLevels", levels);
        o.put("limits", limits);
        return o;
    }

    // ================================================================== panel: the team and its target

    /** Everyone under the manager, with the same numbers the admin "Official target" page shows, plus the team total. */
    @Transactional(readOnly = true)
    @SuppressWarnings("unchecked")
    public Map<String, Object> dashboard(Manager m, int back) {
        Manager fresh = managers.findById(m.getId()).orElseThrow();
        Scope sc = scope(fresh.getId());
        Map<String, Object> all = stats.collections(back);

        List<Map<String, Object>> allSa = (List<Map<String, Object>>) all.get("superAdmins");
        List<Map<String, Object>> allBd = (List<Map<String, Object>>) all.get("bds");
        List<Map<String, Object>> allAg = (List<Map<String, Object>>) all.get("agencies");
        List<Map<String, Object>> allHost = (List<Map<String, Object>>) all.get("hosts");

        Map<String, String> saName = names(allSa), bdName = names(allBd), agName = names(allAg);

        List<Map<String, Object>> sa = allSa.stream().filter(r -> sc.sa.contains((String) r.get("id"))).collect(Collectors.toList());
        List<Map<String, Object>> bd = allBd.stream().filter(r -> sc.bd.contains((String) r.get("id"))).collect(Collectors.toList());
        List<Map<String, Object>> ag = allAg.stream().filter(r -> sc.agency.contains((String) r.get("id"))).collect(Collectors.toList());
        List<Map<String, Object>> hosts = allHost.stream().filter(r -> sc.host.contains((String) r.get("id"))).collect(Collectors.toList());

        sa.forEach(r -> r.put("under", "Direct"));
        bd.forEach(r -> r.put("under", saName.getOrDefault((String) r.get("superAdminId"), "Direct")));
        ag.forEach(r -> {
            String b = (String) r.get("bdUserId"), s = (String) r.get("superAdminId");
            r.put("under", b != null && bdName.containsKey(b) ? "BD " + bdName.get(b) : s != null && saName.containsKey(s) ? saName.get(s) : "Direct");
        });
        hosts.forEach(r -> {
            String a = (String) r.get("agencyId"), s = (String) r.get("superAdminId");
            r.put("under", a != null && agName.containsKey(a) ? agName.get(a) : s != null && saName.containsKey(s) ? saName.get(s) : "Direct");
        });

        long[] coins = new long[6], beans = new long[6];
        for (Map<String, Object> h : hosts) {
            long[] c = (long[]) h.get("coins"), b = (long[]) h.get("done");
            for (int i = 0; i < 6; i++) {
                if (c != null) coins[i] += c[i];
                if (b != null) beans[i] += b[i];
            }
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("coins", coins);
        totals.put("beans", beans);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cycle", all.get("cycle"));
        out.put("cycleLabels", all.get("cycleLabels"));
        out.put("options", all.get("options"));
        out.put("manager", toMap(fresh));
        out.put("totals", totals);
        out.put("counts", counts(sc));
        out.put("superAdmins", sa);
        out.put("bds", bd);
        out.put("agencies", ag);
        out.put("hosts", hosts);
        return out;
    }

    // ================================================================== panel: add people under the manager

    /**
     * kind = SUPER_ADMIN | BD | AGENCY | HOST. parentId (optional) = one of the manager's own people to place the new
     * one under; empty = directly under the manager. Only people who don't already hold that role can be added, so a
     * manager can never take over someone else's team.
     */
    @Transactional
    public Map<String, Object> addMember(Manager manager, String kind, String userRef, String agencyName, String parentId) {
        Manager m = managers.findById(manager.getId()).orElseThrow();
        User u = resolveUser(userRef);
        if (u.isBanned()) throw ApiException.badRequest("This user is banned");
        String k = kind == null ? "" : kind.trim().toUpperCase();
        String parent = parentId == null || parentId.isBlank() ? null : parentId.trim();
        Scope sc = scope(m.getId());
        if (parent != null && !sc.sa.contains(parent) && !sc.bd.contains(parent) && !sc.agency.contains(parent))
            throw ApiException.badRequest("Pick a parent from your own team");

        switch (k) {
            case "SUPER_ADMIN" -> {
                if (parent != null) throw ApiException.badRequest("A super admin sits directly under you");
                if (u.isSuperAdmin()) throw ApiException.conflict(u.getName() + " is already a super admin");
                SuperAdminRequests.Create c = new SuperAdminRequests.Create();
                c.setUserId(u.getId());
                superAdminService.adminAdd(c);
                SuperAdminSettings s = superSettings.findById(u.getId()).orElseThrow();
                s.setManagerId(m.getId());
                superSettings.save(s);
            }
            case "BD" -> {
                if (parent != null && !sc.sa.contains(parent)) throw ApiException.badRequest("A BD can only go under a super admin of yours");
                AdminBdRequests.Create c = new AdminBdRequests.Create();
                c.setUserId(u.getId());
                c.setSuperAdminId(parent);
                bdService.adminCreateBd(c); // throws if already a BD
                if (parent == null) {
                    BdProfile p = bds.findById(u.getId()).orElseThrow();
                    p.setManagerId(m.getId());
                    bds.save(p);
                }
            }
            case "AGENCY" -> {
                if (agencyName == null || agencyName.trim().length() < 2) throw ApiException.badRequest("Enter the agency name");
                String bdUser = null, saId = null;
                if (parent != null) {
                    if (sc.bd.contains(parent)) {
                        bdUser = parent;
                        saId = bds.findById(parent).map(BdProfile::getSuperAdminId).orElse(null);
                    } else if (sc.sa.contains(parent)) {
                        saId = parent;
                    } else throw ApiException.badRequest("An agency can only go under a BD or super admin of yours");
                }
                Agency a = agencyService.createFor(u, agencyName.trim(), null, null, null, null, null, bdUser, saId);
                if (parent == null) {
                    a.setManagerId(m.getId());
                    agencies.save(a);
                }
            }
            case "HOST" -> {
                if (members.existsByUserId(u.getId()) || directHosts.existsById(u.getId()))
                    throw ApiException.conflict(u.getName() + " is already hosting");
                if (parent != null && sc.agency.contains(parent)) {
                    agencyService.adminAddMember(parent, u.getId());
                } else if (parent != null && !sc.sa.contains(parent)) {
                    throw ApiException.badRequest("A host can only go under an agency or super admin of yours");
                } else {
                    DirectHost d = new DirectHost();
                    d.setUserId(u.getId());
                    if (parent != null) d.setSuperAdminId(parent); else d.setManagerId(m.getId());
                    directHosts.save(d);
                    roleDefaults.onRole(u.getId(), RoleDefaultItem.HOST);
                }
            }
            default -> throw ApiException.badRequest("Choose what to add: super admin, BD, agency or host");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("added", slim(u));
        out.put("kind", k);
        return out;
    }

    // ================================================================== panel: give items and VIP

    @Transactional(readOnly = true)
    public List<Map<String, Object>> catalog(String q) {
        return store.officialCatalog(q);
    }

    /** Gives days of a store item or an official-only item to anyone. */
    @Transactional
    public Map<String, Object> giveItem(Manager manager, String userRef, String itemId, Integer daysIn) {
        Manager m = managers.findById(manager.getId()).orElseThrow();
        User receiver = resolveUser(userRef);
        if (receiver.isBanned()) throw ApiException.badRequest("This user is banned");
        Map<String, Object> item = itemId == null ? null : store.describe(itemId);
        if (item == null) throw ApiException.notFound("Item not found");
        boolean official = Boolean.TRUE.equals(item.get("officialOnly"));
        int max = official ? MAX_OFFICIAL_DAYS : MAX_STORE_DAYS;
        int days = daysIn == null ? 1 : daysIn;
        if (days < 1 || days > max) throw ApiException.badRequest((official ? "Official items" : "Store items") + " can be given for 1 to " + max + " days");

        Map<String, Object> given = store.giveDefault(receiver.getId(), itemId, days);
        if (given == null) throw ApiException.unprocessable("This item can't be given right now");

        // same pop-up the receiver gets when a super admin gives something
        Map<String, Object> from = new LinkedHashMap<>();
        from.put("id", m.getId());
        from.put("publicId", m.getManagerId());
        from.put("name", m.getName() + " (Manager)");
        from.put("avatarUrl", null);
        Map<String, Object> note = new LinkedHashMap<>();
        note.put("item", item);
        note.put("days", days);
        note.put("from", from);
        server.getRoomOperations("user:" + receiver.getId()).sendEvent("store:item-received", note);

        OfficialGrant g = new OfficialGrant();
        g.setKind(OfficialGrant.WARE);
        g.setUserId(receiver.getId());
        g.setTargetId(itemId);
        g.setTargetName((String) given.get("name"));
        g.setCategory((String) given.get("category"));
        g.setImageUrl((String) given.get("imageUrl"));
        g.setGivenBy(m.getId());
        g.setExpiresAt((Instant) given.get("expiresAt"));
        officialGrants.save(g);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("to", slim(receiver));
        out.put("name", given.get("name"));
        out.put("days", days);
        return out;
    }

    @Transactional
    public Map<String, Object> giveVip(Manager manager, String userRef, int level, Integer daysIn) {
        Manager m = managers.findById(manager.getId()).orElseThrow();
        if (!VipService.isLevel(level) || level > MAX_VIP_LEVEL) throw ApiException.badRequest("Pick a VIP level you are allowed to give");
        int days = daysIn == null ? 1 : daysIn;
        if (days < 1 || days > MAX_VIP_DAYS) throw ApiException.badRequest("VIP can be given for 1 to " + MAX_VIP_DAYS + " days");
        User receiver = resolveUser(userRef);
        if (receiver.isBanned()) throw ApiException.badRequest("This user is banned");
        Instant wanted = Instant.now().plusSeconds(days * 86_400L);
        VipGrant have = vipGrants.findByUserIdAndLevel(receiver.getId(), level).orElse(null);
        if (have != null && have.getExpiresAt().isAfter(wanted))
            throw ApiException.unprocessable(receiver.getName() + " already has VIP " + level + " for longer than that");
        VipGrant g = vip.grant(receiver.getId(), level, days, VipGrant.MANAGER, m.getId(), false);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("to", slim(receiver));
        out.put("level", level);
        out.put("days", days);
        out.put("expiresAt", g.getExpiresAt());
        return out;
    }

    // ================================================================== helpers

    /** Everyone under one manager, as ids. */
    private record Scope(Set<String> sa, Set<String> bd, Set<String> agency, Set<String> host) {}

    private Scope scope(String managerPk) {
        Set<String> sa = superSettings.findAll().stream().filter(s -> managerPk.equals(s.getManagerId()))
                .map(SuperAdminSettings::getUserId).collect(Collectors.toCollection(HashSet::new));
        Set<String> bd = bds.findAll().stream().filter(b -> managerPk.equals(b.getManagerId()) || sa.contains(b.getSuperAdminId()))
                .map(BdProfile::getUserId).collect(Collectors.toCollection(HashSet::new));
        Set<String> ag = agencies.findAll().stream()
                .filter(a -> managerPk.equals(a.getManagerId()) || sa.contains(a.getSuperAdminId()) || bd.contains(a.getBdUserId()))
                .map(Agency::getId).collect(Collectors.toCollection(HashSet::new));
        Set<String> host = new HashSet<>();
        directHosts.findAll().stream().filter(d -> managerPk.equals(d.getManagerId()) || sa.contains(d.getSuperAdminId()))
                .forEach(d -> host.add(d.getUserId()));
        members.findAll().stream().filter(x -> ag.contains(x.getAgencyId())).forEach(x -> host.add(x.getUserId()));
        return new Scope(sa, bd, ag, host);
    }

    private static Map<String, Object> counts(Scope s) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("superAdmins", s.sa.size());
        c.put("bds", s.bd.size());
        c.put("agencies", s.agency.size());
        c.put("hosts", s.host.size());
        return c;
    }

    private static Map<String, String> names(List<Map<String, Object>> rows) {
        Map<String, String> m = new HashMap<>();
        for (Map<String, Object> r : rows) m.put((String) r.get("id"), String.valueOf(r.get("name")));
        return m;
    }

    private Manager require(String id) {
        return managers.findById(id).orElseThrow(() -> ApiException.notFound("Manager not found"));
    }

    private User resolveUser(String ref) {
        String r = ref == null ? "" : ref.trim();
        if (r.isEmpty()) throw ApiException.badRequest("Enter the user's ID or phone number");
        return users.findByPublicId(r).or(() -> users.findById(r)).or(() -> users.findByPhone(r))
                .orElseThrow(() -> ApiException.notFound("No user with that ID"));
    }

    private static Map<String, Object> slim(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.getId());
        m.put("publicId", u.getPublicId());
        m.put("name", u.getName());
        m.put("avatarUrl", u.getAvatarUrl());
        return m;
    }

    private static String newPassword() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 10; i++) sb.append(PW_CHARS.charAt(RNG.nextInt(PW_CHARS.length())));
        return sb.toString();
    }

    public static Map<String, Object> toMap(Manager m) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("id", m.getId());
        o.put("managerId", m.getManagerId());
        o.put("name", m.getName());
        o.put("phone", m.getPhone());
        o.put("targetCoins", m.getTargetCoins());
        o.put("active", m.isActive());
        o.put("createdAt", m.getCreatedAt());
        o.put("lastLoginAt", m.getLastLoginAt());
        return o;
    }
}
