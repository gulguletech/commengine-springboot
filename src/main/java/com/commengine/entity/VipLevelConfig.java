package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** What the admin set for one VIP level (5-8). Levels 2 and 4 have no settings: they are only given. */
@Entity
@Table(name = "vip_levels")
@Getter
@Setter
@NoArgsConstructor
public class VipLevelConfig {

    @Id
    @Column(name = "vip_level")
    private int level;

    /** Rupees to recharge within the window to earn this level (column keeps its old name). */
    @Column(name = "recharge_required", nullable = false)
    private long rechargeRequired;

    /** How long the level lasts once earned. */
    @Column(name = "duration_days", nullable = false)
    private int durationDays = 15;

    /** Coins for 7 days of an own image room background. 0 = free. -1 = not available at this level. */
    @Column(name = "image_bg_price", nullable = false)
    private long imageBgPrice;

    /** Coins for 7 days of an own video room background. 0 = free. -1 = not available at this level. */
    @Column(name = "video_bg_price", nullable = false)
    private long videoBgPrice;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
