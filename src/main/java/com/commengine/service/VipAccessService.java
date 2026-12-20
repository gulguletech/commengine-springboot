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

    public VipAccessService(VipGrantRepository grants) {
        this.grants = grants;
    }

    /** The highest VIP level the user holds right now (0 = none). */
    @Transactional(readOnly = true)
    public int level(String userId) {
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
        Instant best = null;
        for (VipGrant g : grants.findByUserIdAndExpiresAtAfter(userId, Instant.now())) {
            if (g.getLevel() >= itemLevel && (best == null || g.getExpiresAt().isAfter(best))) best = g.getExpiresAt();
        }
        return best;
    }

    /** Active levels of one user, highest first. */
    @Transactional(readOnly = true)
    public List<VipGrant> active(String userId) {
        return grants.findByUserIdAndExpiresAtAfter(userId, Instant.now()).stream()
                .sorted((a, b) -> Integer.compare(b.getLevel(), a.getLevel())).toList();
    }
}
