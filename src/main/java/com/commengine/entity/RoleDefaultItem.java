package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * One free item that everybody who gets a position receives automatically (set in the admin panel, "Role defaults").
 * role = SUPER_ADMIN / BD / AGENCY / HOST. kind = WARE (a store item: frame, bubble, entry effect, background) or BADGE.
 */
@Entity
@Table(
        name = "role_default_items",
        uniqueConstraints = @UniqueConstraint(name = "uq_role_default", columnNames = {"role", "kind", "target_id"}),
        indexes = @Index(name = "idx_role_default_role", columnList = "role, sort_order")
)
@Getter
@Setter
@NoArgsConstructor
public class RoleDefaultItem {

    public static final String SUPER_ADMIN = "SUPER_ADMIN";
    public static final String BD = "BD";
    public static final String AGENCY = "AGENCY";
    public static final String HOST = "HOST";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(nullable = false, length = 16)
    private String role;

    /** WARE or BADGE (same values as OfficialGrant). */
    @Column(nullable = false, length = 8)
    private String kind;

    /** StoreItem id (WARE) or Badge id (BADGE). */
    @Column(name = "target_id", nullable = false)
    private String targetId;

    /** How long the item lasts after it is given. Wares: 1..365 days. Badges: null = permanent. */
    @Column(name = "days")
    private Integer days;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
