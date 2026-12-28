package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/** Append-only dollar ledger. A user's dollar balance is the sum of their rows. */
@Entity
@Table(name = "dollar_transactions",
        uniqueConstraints = @UniqueConstraint(name = "uq_dollar_tx_user_type_ref", columnNames = {"user_id", "type", "ref"}),
        indexes = @Index(name = "idx_dollar_tx_user", columnList = "user_id, created_at"))
@Getter
@Setter
@NoArgsConstructor
public class DollarTransaction {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;
    @Column(name = "user_id", nullable = false)
    private String userId;
    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;
    /** HOST_SALARY, COMMISSION or ADMIN_ADJUST */
    @Column(nullable = false, length = 30)
    private String type;
    @Column(length = 120)
    private String ref;
    @Column(length = 200)
    private String note;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
