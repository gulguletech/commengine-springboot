package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** A host who works directly under a super admin, without an agency ("Direct / Solo"). */
@Entity
@Table(name = "direct_hosts")
@Getter
@Setter
@NoArgsConstructor
public class DirectHost {

    @Id
    @Column(name = "user_id")
    private String userId;

    /** Null when a manager added this host directly (see managerId). */
    @Column(name = "super_admin_id")
    private String superAdminId;

    /** The manager this was added under directly. Empty when it sits under someone else (the parent's manager counts). */
    @Column(name = "manager_id", length = 40)
    private String managerId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
