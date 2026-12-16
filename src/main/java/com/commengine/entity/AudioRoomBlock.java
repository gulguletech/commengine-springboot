package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** A person the host / an admin blacklisted from one audio room: they are removed and cannot rejoin it. */
@Entity
@Table(
        name = "audio_room_blocks",
        uniqueConstraints = @UniqueConstraint(name = "uq_room_block", columnNames = {"room_id", "user_id"})
)
@Getter
@Setter
@NoArgsConstructor
public class AudioRoomBlock {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "room_id", nullable = false)
    private String roomId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "blocked_by", nullable = false)
    private String blockedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
