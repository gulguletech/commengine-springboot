package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/** One member's bean-to-dollar conversion for one 15-day cycle. Unique per (user, cycle) so it can't be paid twice. */
@Entity
@Table(name = "agency_payouts",
        uniqueConstraints = @UniqueConstraint(name = "uq_agency_payout_user_cycle", columnNames = {"user_id", "cycle_start"}),
        indexes = {@Index(name = "idx_agency_payout_owner", columnList = "owner_id"),
                @Index(name = "idx_agency_payout_cycle", columnList = "cycle_start")})
@Getter
@Setter
@NoArgsConstructor
public class AgencyPayout {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;
    @Column(name = "cycle_start", nullable = false, length = 10)
    private String cycleStart;
    @Column(name = "agency_id", nullable = false)
    private String agencyId;
    @Column(name = "user_id", nullable = false)
    private String userId;
    /** Who received the commission. */
    @Column(name = "owner_id", nullable = false)
    private String ownerId;
    /** OWNER or HOST at the time of conversion. */
    @Column(nullable = false, length = 10)
    private String role;
    @Column(nullable = false)
    private long beans;
    @Column(name = "level_no", nullable = false)
    private int level;
    @Column(name = "remainder_beans", nullable = false)
    private long remainderBeans;
    /** Part of hostUsd that came from the remainder. */
    @Column(name = "remainder_usd", nullable = false, precision = 14, scale = 2)
    private BigDecimal remainderUsd;
    @Column(name = "host_usd", nullable = false, precision = 14, scale = 2)
    private BigDecimal hostUsd;
    /** Commission to the owner (0 for the owner's own beans). */
    @Column(name = "agency_usd", nullable = false, precision = 14, scale = 2)
    private BigDecimal agencyUsd;
    /** True while the commission waits for the month to end. Null on older rows, which were paid with the cycle. */
    @Column(name = "commission_due")
    private Boolean commissionDue;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
