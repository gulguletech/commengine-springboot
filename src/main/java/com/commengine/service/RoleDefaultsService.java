package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.RoleDefaultRequests;
import com.commengine.entity.AgencyMember;
import com.commengine.entity.Badge;
import com.commengine.entity.OfficialGrant;
import com.commengine.entity.RoleDefaultItem;
import com.commengine.entity.User;
import com.commengine.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Admin panel -> "Role defaults": which free items (store items and badges) each position gets automatically the moment
 * someone takes it: SUPER_ADMIN, BD, AGENCY (owner) and HOST (joins an agency, or is a super admin's direct host).
 *
 * The join flows call onRole(...). It never throws: the item hand-out is a bonus and must not break the join.
 */
@Service
public class RoleDefaultsService {

    private static final Logger log = LoggerFactory.getLogger(RoleDefaultsService.class);
    private static final List<String> ROLES = List.of(RoleDefaultItem.SUPER_ADMIN, RoleDefaultItem.BD, RoleDefaultItem.AGENCY, RoleDefaultItem.HOST);
    private static final Map<String, String> LABELS = Map.of(
            RoleDefaultItem.SUPER_ADMIN, "Super admin",
            RoleDefaultItem.BD, "BD",
            RoleDefaultItem.AGENCY, "Agency (owner)",
            RoleDefaultItem.HOST, "Host");

    private final RoleDefaultItemRepository defaults;
    private final RoleDefaultsGranter granter;
    private final StoreService store;
    private final BadgeService badges;
    private final UserRepository users;
    private final BdProfileRepository bds;
    private final AgencyRepository agencies;
    private final AgencyMemberRepository members;
    private final DirectHostRepository directHosts;

    public RoleDefaultsService(RoleDefaultItemRepository defaults, RoleDefaultsGranter granter, StoreService store, BadgeService badges,
                               UserRepository users, BdProfileRepository bds, AgencyRepository agencies, AgencyMemberRepository members,
                               DirectHostRepository directHosts) {
        this.defaults = defaults;
        this.granter = granter;
        this.store = store;
        this.badges = badges;
        this.users = users;
        this.bds = bds;
        this.agencies = agencies;
        this.members = members;
        this.directHosts = directHosts;
    }

    // ------------------------------------------------------------------ called by the join flows

    /** A user just got `role`: give them its default items. Safe to call from inside any transaction; never throws. */
    public void onRole(String userId, String role) {
        try {
            int n = granter.grant(userId, role);
            if (n > 0) log.info("Gave {} default item(s) of role {} to user {}", n, role, userId);
        } catch (Exception e) {
            log.warn("Role default items for {} / {} failed: {}", userId, role, e.toString());
        }
    }

    /**
     * A user lost `role` (removed as super admin / BD, agency deleted or owner changed, removed from an agency): takes back the
     * items that position gave. If they still hold another position that gives the same item, they get it again.
     * Runs AFTER the removal has committed (so it can't clash with the removal's own save) and never throws.
     */
    public void onRoleLost(String userId, String role) {
        Runnable work = () -> {
            try {
                int n = granter.revoke(userId, role);
                if (n > 0) log.info("Took back {} default item(s) of role {} from user {}", n, role, userId);
                for (String held : heldRoles(userId)) {
                    if (!held.equals(role)) granter.grant(userId, held);
                }
            } catch (Exception e) {
                log.warn("Taking back role default items for {} / {} failed: {}", userId, role, e.toString());
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            work.run();
                        }
                    });
        } else {
            work.run();
        }
    }

    /** The positions a user holds right now. */
    private List<String> heldRoles(String userId) {
        List<String> out = new ArrayList<>();
        User u = users.findById(userId).orElse(null);
        if (u == null || u.isBanned()) return out;
        if (u.isSuperAdmin()) out.add(RoleDefaultItem.SUPER_ADMIN);
        if (bds.existsById(userId)) out.add(RoleDefaultItem.BD);
        if (agencies.findByOwnerId(userId).isPresent()) out.add(RoleDefaultItem.AGENCY);
        boolean agencyHost = members.findByUserId(userId).filter(m -> AgencyMember.HOST.equals(m.getRole())).isPresent();
        if (agencyHost || directHosts.existsById(userId)) out.add(RoleDefaultItem.HOST);
        return out;
    }

    // ------------------------------------------------------------------ admin panel

    private static String role(String r) {
        String v = r == null ? "" : r.trim().toUpperCase();
        if (!ROLES.contains(v)) throw ApiException.badRequest("Role must be SUPER_ADMIN, BD, AGENCY or HOST");
        return v;
    }

    private Map<String, Object> json(RoleDefaultItem d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("role", d.getRole());
        m.put("kind", d.getKind());
        m.put("targetId", d.getTargetId());
        m.put("days", d.getDays());
        m.put("permanent", d.getDays() == null);
        boolean ware = OfficialGrant.WARE.equals(d.getKind());
        if (ware) {
            Map<String, Object> it = store.describe(d.getTargetId());
            m.put("missing", it == null);
            m.put("name", it == null ? "(removed item)" : it.get("name"));
            m.put("category", it == null ? null : String.valueOf(it.get("category")));
            m.put("imageUrl", it == null ? null : it.get("thumbUrl") != null ? it.get("thumbUrl") : it.get("imageUrl"));
            m.put("officialOnly", it != null && Boolean.TRUE.equals(it.get("officialOnly")));
        } else {
            Badge b = badges.find(d.getTargetId());
            m.put("missing", b == null);
            m.put("name", b == null ? "(removed badge)" : b.getName());
            m.put("category", "BADGE");
            m.put("imageUrl", b == null ? null : b.getImageUrl());
            m.put("officialOnly", false);
        }
        return m;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String r : ROLES) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", r);
            m.put("label", LABELS.get(r));
            m.put("items", defaults.findByRoleOrderBySortOrderAscCreatedAtAsc(r).stream().map(this::json).toList());
            out.add(m);
        }
        return out;
    }

    /** What can be picked: every paid store item (frames, bubbles, entry effects, backgrounds, officials-only) + active badges. */
    @Transactional(readOnly = true)
    public Map<String, Object> catalog(String q) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("wares", store.officialCatalog(q));
        String needle = q == null ? "" : q.trim().toLowerCase();
        out.put("badges", badges.giveable().stream()
                .filter(b -> needle.isEmpty() || String.valueOf(b.get("name")).toLowerCase().contains(needle)).toList());
        return out;
    }

    @Transactional
    public Map<String, Object> add(RoleDefaultRequests.Add r) {
        String role = role(r.getRole());
        String kind = r.getKind() == null ? "" : r.getKind().trim().toUpperCase();
        Integer days = r.getDays();
        if (OfficialGrant.WARE.equals(kind)) {
            Map<String, Object> it = store.describe(r.getTargetId());
            if (it == null) throw ApiException.notFound("Item not found");
            if (Boolean.TRUE.equals(it.get("free")) || Boolean.TRUE.equals(it.get("vipOnly")))
                throw ApiException.badRequest("Free and VIP-only items can't be a role default");
            if (RoleDefaultItem.HOST.equals(role) && Boolean.TRUE.equals(it.get("officialOnly")))
                throw ApiException.badRequest("\"" + it.get("name") + "\" is for officials only (super admin, BD, agency), hosts can't use it");
            if (days == null) days = 30;
            if (days > 365) throw ApiException.badRequest("A store item can last 1 to 365 days");
        } else if (OfficialGrant.BADGE.equals(kind)) {
            Badge b = badges.find(r.getTargetId());
            if (b == null) throw ApiException.notFound("Badge not found");
            if (!b.isActive()) throw ApiException.badRequest("This badge is turned off");
        } else {
            throw ApiException.badRequest("Kind must be WARE or BADGE");
        }
        if (defaults.findByRoleAndKindAndTargetId(role, kind, r.getTargetId()).isPresent())
            throw ApiException.conflict("Already a default for this role");
        RoleDefaultItem d = new RoleDefaultItem();
        d.setRole(role);
        d.setKind(kind);
        d.setTargetId(r.getTargetId());
        d.setDays(days);
        d.setSortOrder(defaults.findByRoleOrderBySortOrderAscCreatedAtAsc(role).size());
        defaults.save(d);
        return json(d);
    }

    @Transactional
    public Map<String, Object> update(String id, RoleDefaultRequests.Update r) {
        RoleDefaultItem d = defaults.findById(id).orElseThrow(() -> ApiException.notFound("Not found"));
        boolean ware = OfficialGrant.WARE.equals(d.getKind());
        if (!ware && Boolean.TRUE.equals(r.getPermanent())) {
            d.setDays(null);
        } else if (r.getDays() != null) {
            if (ware && r.getDays() > 365) throw ApiException.badRequest("A store item can last 1 to 365 days");
            d.setDays(r.getDays());
        } else if (ware) {
            throw ApiException.badRequest("Enter the number of days");
        }
        defaults.save(d);
        return json(d);
    }

    @Transactional
    public void remove(String id) {
        if (!defaults.existsById(id)) throw ApiException.notFound("Not found");
        defaults.deleteById(id);
    }

    /** Everyone who holds the role right now. */
    private Set<String> holders(String role) {
        Set<String> ids = new LinkedHashSet<>();
        switch (role) {
            case RoleDefaultItem.SUPER_ADMIN -> users.findBySuperAdminTrueOrderByNameAsc().forEach(u -> ids.add(u.getId()));
            case RoleDefaultItem.BD -> bds.findAll().forEach(p -> ids.add(p.getUserId()));
            case RoleDefaultItem.AGENCY -> agencies.findAll().forEach(a -> { if (a.getOwnerId() != null) ids.add(a.getOwnerId()); });
            default -> {
                members.findAll().stream().filter(m -> AgencyMember.HOST.equals(m.getRole())).forEach(m -> ids.add(m.getUserId()));
                directHosts.findAll().forEach(d -> ids.add(d.getUserId()));
            }
        }
        return ids;
    }

    /** "Apply to current members": gives the role's defaults to everyone who already holds it (items they have are skipped). */
    public Map<String, Object> applyToHolders(String roleName) {
        String role = role(roleName);
        Set<String> ids = holders(role);
        int people = 0;
        int items = 0;
        for (String uid : ids) {
            try {
                int n = granter.grant(uid, role);
                if (n > 0) {
                    people++;
                    items += n;
                }
            } catch (Exception e) {
                log.warn("Apply role defaults {} to {} failed: {}", role, uid, e.toString());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("holders", ids.size());
        out.put("people", people);
        out.put("items", items);
        return out;
    }
}
