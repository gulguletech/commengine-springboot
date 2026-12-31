package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/** Dollars a user sent to a coin seller for payout. PENDING until the seller marks it PAID. */
@Entity
@Table(name = "seller_payouts",
        uniqueConstraints = @UniqueConstraint(name = "uq_seller_payout_request", columnNames = {"user_id", "request_id"}),
        indexes = @Index(name = "idx_seller_payout_seller", columnList = "seller_pk, created_at"))
@Getter
@Setter
@NoArgsConstructor
public class SellerPayout {
    public static final String PENDING = "PENDING";
    public static final String PAID = "PAID";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;
    @Column(name = "request_id", nullable = false, length = 64)
    private String requestId;
    @Column(name = "user_id", nullable = false)
    private String userId;
    @Column(name = "user_public_id", length = 12)
    private String userPublicId;
    @Column(name = "user_name", length = 100)
    private String userName;
    @Column(name = "seller_pk", nullable = false)
    private String sellerPk;
    @Column(name = "seller_id", nullable = false, length = 16)
    private String sellerId;
    @Column(name = "seller_name", nullable = false, length = 100)
    private String sellerName;
    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;
    /** How the host wants to be paid (UPI ID, phone...). */
    @Column(name = "pay_to", nullable = false, length = 120)
    private String payTo;
    @Column(nullable = false, length = 10)
    private String status = PENDING;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
    @Column(name = "paid_at")
    private Instant paidAt;
}
