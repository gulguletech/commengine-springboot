package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** An official badge made in the admin panel and given to users by a super admin. */
@Entity
@Table(name = "badges")
@Getter
@Setter
@NoArgsConstructor
public class Badge {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(nullable = false, length = 40)
    private String name;

    @Column(name = "image_url", nullable = false, length = 600)
    private String imageUrl;

    @Column(name = "image_public_id", length = 300)
    private String imagePublicId;

    @Column(nullable = false)
    private boolean active = true;

    /** Set ONLY in the database: just this user can see or use the item. */
    @Column(name = "exclusive_user_id", length = 64)
    private String exclusiveUserId;

    public boolean visibleTo(String userId) {
        return exclusiveUserId == null || exclusiveUserId.isBlank() || exclusiveUserId.equals(userId);
    }

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
