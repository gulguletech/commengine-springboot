package com.commengine.service;

import com.commengine.entity.Badge;
import com.commengine.entity.OfficialGrant;
import com.commengine.entity.RoleDefaultItem;
import com.commengine.repository.OfficialGrantRepository;
import com.commengine.repository.RoleDefaultItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Gives one user every default item of one role. Runs in its OWN transaction (REQUIRES_NEW) so a problem here can never
 * roll back the join / approval that triggered it. Items the user already holds (unexpired, not taken back) are skipped,
 * so joining again or "Apply to current members" never stacks the same item twice.
 */
@Service
public class RoleDefaultsGranter {

    public static final String SYSTEM = "SYSTEM";

    private final RoleDefaultItemRepository defaults;
    private final OfficialGrantRepository grants;
    private final StoreService store;
    private final BadgeService badges;

    public RoleDefaultsGranter(RoleDefaultItemRepository defaults, OfficialGrantRepository grants, StoreService store, BadgeService badges) {
        this.defaults = defaults;
        this.grants = grants;
        this.store = store;
        this.badges = badges;
    }

    private boolean alreadyHas(String userId, String kind, String targetId) {
        Instant now = Instant.now();
        return grants.findByUserIdAndKindAndTargetIdAndRevokedAtIsNull(userId, kind, targetId).stream()
                .anyMatch(g -> g.getExpiresAt() == null || g.getExpiresAt().isAfter(now));
    }

    /** @return how many items were given now */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int grant(String userId, String role) {
        List<RoleDefaultItem> items = defaults.findByRoleOrderBySortOrderAscCreatedAtAsc(role);
        int given = 0;
        for (RoleDefaultItem d : items) {
            if (alreadyHas(userId, d.getKind(), d.getTargetId())) continue;
            OfficialGrant g = new OfficialGrant();
            g.setUserId(userId);
            g.setKind(d.getKind());
            g.setTargetId(d.getTargetId());
            g.setGivenBy(SYSTEM);
            g.setSourceRole(role);
            if (OfficialGrant.WARE.equals(d.getKind())) {
                int days = d.getDays() == null ? 30 : d.getDays();
                Map<String, Object> shown = store.giveDefault(userId, d.getTargetId(), days);
                if (shown == null) continue; // item was removed / turned off since
                g.setTargetName((String) shown.get("name"));
                g.setCategory((String) shown.get("category"));
                g.setImageUrl((String) shown.get("imageUrl"));
                g.setExpiresAt((Instant) shown.get("expiresAt"));
            } else {
                Badge b = badges.find(d.getTargetId());
                if (b == null || !b.isActive()) continue;
                g.setTargetName(b.getName());
                g.setCategory("BADGE");
                g.setImageUrl(b.getImageUrl());
                g.setExpiresAt(badges.give(userId, b, d.getDays()));
            }
            grants.save(g);
            given++;
        }
        return given;
    }

    /** The person lost `role`: takes back every item that position handed out (store items off their account, badges removed). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int revoke(String userId, String role) {
        List<OfficialGrant> mine = grants.findByUserIdAndGivenByAndSourceRoleAndRevokedAtIsNull(userId, SYSTEM, role);
        for (OfficialGrant g : mine) {
            if (OfficialGrant.WARE.equals(g.getKind())) store.revokeOfficial(userId, g.getTargetId());
            else badges.take(userId, g.getTargetId());
            g.setRevokedAt(Instant.now());
            grants.save(g);
        }
        return mine.size();
    }
}
