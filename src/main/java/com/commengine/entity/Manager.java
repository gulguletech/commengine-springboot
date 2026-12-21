package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * A manager: signs in to the manager panel with the generated managerId + password. Everything added under a manager
 * (super admins, BDs, agencies, hosts, and all of THEIR people) counts for that manager's target.
 */
@Entity
@Table(name = "managers")
@Getter
@Setter
@NoArgsConstructor
public class Manager {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    /** Login id shown to the manager, e.g. MG482913. */
    @Column(name = "manager_id", nullable = false, unique = true, length = 16)
    private String managerId;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, unique = true, length = 20)
    private String phone;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    /** Bumped on password reset or when the account is turned off; older tokens stop working. */
    @Column(name = "password_changed_at", nullable = false)
    private Instant passwordChangedAt = Instant.now();

    /** Gift coins the whole team should collect in one 15-day cycle. 0 = no target set. */
    @Column(name = "target_coins", nullable = false, columnDefinition = "bigint default 0")
    private long targetCoins = 0;

    @Column(nullable = false, columnDefinition = "boolean default true")
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "last_login_at")
    private Instant lastLoginAt;
}
