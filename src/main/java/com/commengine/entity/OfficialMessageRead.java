package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** When a user last opened their inbox: official messages newer than this count as unread. */
@Entity
@Table(name = "official_message_reads")
@Getter
@Setter
@NoArgsConstructor
public class OfficialMessageRead {
    @Id
    @Column(name = "user_id")
    private String userId;
    @Column(name = "read_at", nullable = false)
    private Instant readAt;
}
