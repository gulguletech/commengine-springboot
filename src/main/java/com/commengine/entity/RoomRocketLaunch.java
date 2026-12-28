package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/** A launched rocket. The unique key is what allows each rocket only once a day in a room. */
@Entity
@Table(name = "room_rocket_launches",
        uniqueConstraints = @UniqueConstraint(name = "uq_room_rocket_day_level", columnNames = {"room_id", "launch_day", "level"}))
@Getter
@Setter
@NoArgsConstructor
public class RoomRocketLaunch {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "room_id", nullable = false, length = 64)
    private String roomId;

    /** India date */
    @Column(name = "launch_day", nullable = false)
    private LocalDate day;

    @Column(name = "level", nullable = false)
    private int level;

    @Column(name = "launched_by", nullable = false, length = 64)
    private String launchedBy;

    /** JSON list of winners and what each got. */
    @Column(name = "winners", columnDefinition = "text")
    private String winners;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
