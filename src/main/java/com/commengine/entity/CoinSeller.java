package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** A coin seller: signs in with the generated sellerId + password, holds a coin stock given by the admin. */
@Entity
@Table(name = "coin_sellers")
@Getter
@Setter
@NoArgsConstructor
public class CoinSeller {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    /** Login id shown to the seller, e.g. CS482913. */
    @Column(name = "seller_id", nullable = false, unique = true, length = 16)
    private String sellerId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, unique = true, length = 20)
    private String phone;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    /** Bumped on password reset; older seller tokens stop working. */
    @Column(name = "password_changed_at", nullable = false)
    private Instant passwordChangedAt = Instant.now();

    /** Coins the seller currently has available to sell. */
    @Column(nullable = false)
    private long coins;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "last_login_at")
    private Instant lastLoginAt;
}
