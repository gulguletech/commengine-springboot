package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * One VIP level a user holds right now (or held). A user has at most one row per level; the level they use is the
 * highest one that has not expired. Levels: 2 (new host), 4 (given by an official), 5-8 (earned by recharging or given).
 */
@Entity
@Table(
        name = "vip_grants",
        uniqueConstraints = @UniqueConstraint(name = "uq_vip_grant_user_level", columnNames = {"user_id", "vip_level"}),
        indexes = @Index(name = "idx_vip_grant_expires", columnList = "expires_at")
)
@Getter
@Setter
@NoArgsConstructor
public class VipGrant {

    public static final String AUTO = "AUTO";           // earned by recharging (levels 5-8)
    public static final String AGENCY = "AGENCY";       // joined an agency as a host (level 2)
    public static final String ADMIN = "ADMIN";         // given from the admin panel (website)
    public static final String MANAGER = "MANAGER";     // given from the manager panel
    public static final String SUPER_ADMIN = "SUPER_ADMIN"; // given by a super admin in the app (level 4)

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "vip_level", nullable = false)
    private int level;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(nullable = false, length = 20)
    private String source = ADMIN;

    /** Who gave it (user id / admin id), null for automatic ones. */
    @Column(name = "given_by", length = 64)
    private String givenBy;

    /** AUTO only: recharges made after this moment count towards the next level. */
    @Column(name = "cycle_start_at")
    private Instant cycleStartAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    public boolean isActive() {
        return expiresAt != null && expiresAt.isAfter(Instant.now());
    }
}
