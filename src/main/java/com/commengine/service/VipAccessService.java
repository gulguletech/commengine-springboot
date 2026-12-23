package com.commengine.service;

import com.commengine.entity.VipGrant;
import com.commengine.repository.VipGrantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Read-only questions about who holds which VIP level. Kept apart from VipService so the store can ask them without a
 * circular dependency (VipService changes store things, the store only reads VIP).
 */
@Service
public class VipAccessService {

    private final VipGrantRepository grants;

    private final com.commengine.repository.UserRepository users;

    private boolean developer(String userId) {
        return users.findById(userId).map(com.commengine.entity.User::isDeveloper).orElse(false);
    }

    public VipAccessService(VipGrantRepository grants, com.commengine.repository.UserRepository users) {
        this.users = users;
        this.grants = grants;
    }

    /** The highest VIP level the user holds right now (0 = none). */
    @Transactional(readOnly = true)
    public int level(String userId) {
        if (developer(userId)) return 8;
        int best = 0;
        for (VipGrant g : grants.findByUserIdAndExpiresAtAfter(userId, Instant.now())) best = Math.max(best, g.getLevel());
        return best;
    }

    /**
     * Until when the user may use an item made for VIP `itemLevel`: the latest end among their active levels that are at
     * least that high (a higher level also opens every lower level's items). null = they may not use it.
     */
    @Transactional(readOnly = true)
    public Instant accessUntil(String userId, int itemLevel) {
        if (developer(userId)) return com.commengine.entity.User.DEVELOPER_UNTIL;
        Instant best = null;
        for (VipGrant g : grants.findByUserIdAndExpiresAtAfter(userId, Instant.now())) {
            if (g.getLevel() >= itemLevel && (best == null || g.getExpiresAt().isAfter(best))) best = g.getExpiresAt();
        }
        return best;
    }

    /** Active levels of one user, highest first. */
    @Transactional(readOnly = true)
    public List<VipGrant> active(String userId) {
        if (developer(userId)) {
            VipGrant g = new VipGrant();
            g.setUserId(userId);
            g.setLevel(8);
            g.setExpiresAt(com.commengine.entity.User.DEVELOPER_UNTIL);
            return List.of(g);
        }
        return grants.findByUserIdAndExpiresAtAfter(userId, Instant.now()).stream()
                .sorted((a, b) -> Integer.compare(b.getLevel(), a.getLevel())).toList();
    }
}
