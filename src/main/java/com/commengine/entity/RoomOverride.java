package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** One row (id = 1): the admin's background image / video forced on every audio room until expiresAt. */
@Entity
@Table(name = "room_override")
@Getter
@Setter
@NoArgsConstructor
public class RoomOverride {

    @Id
    private Integer id = 1;

    @Column(name = "video_url", length = 600)
    private String videoUrl;
    @Column(name = "video_public_id", length = 300)
    private String videoPublicId;

    @Column(name = "image_url", length = 600)
    private String imageUrl;
    @Column(name = "image_public_id", length = 300)
    private String imagePublicId;

    @Column(name = "expires_at")
    private Instant expiresAt;

    public boolean isActive() {
        return expiresAt != null && expiresAt.isAfter(Instant.now()) && (videoUrl != null || imageUrl != null);
    }
}
