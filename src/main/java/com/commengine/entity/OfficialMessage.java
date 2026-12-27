package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** A message from the MachaMachi Team, shown in the app inbox. userId null = sent to everyone. */
@Entity
@Table(name = "official_messages", indexes = @Index(name = "idx_official_msg_user", columnList = "user_id, created_at"))
@Getter
@Setter
@NoArgsConstructor
public class OfficialMessage {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;
    @Column(name = "user_id")
    private String userId;
    @Column(nullable = false, length = 1000)
    private String text;
    /** true = written by the user to the team (userId is the writer). */
    @Column(name = "from_user", nullable = false, columnDefinition = "boolean not null default false")
    private boolean fromUser;
    @Column(name = "seen_by_admin", nullable = false, columnDefinition = "boolean not null default false")
    private boolean seenByAdmin;
    @Column(name = "sent_by", length = 100)
    private String sentBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
