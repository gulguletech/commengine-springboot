package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** One person who has opened another person's profile. One row per (profile, visitor); repeat visits just refresh the time. */
@Entity
@Table(
        name = "profile_visits",
        uniqueConstraints = @UniqueConstraint(name = "uq_profile_visit", columnNames = {"profile_id", "visitor_id"})
)
@Getter
@Setter
@NoArgsConstructor
public class ProfileVisit {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "profile_id", nullable = false)
    private String profileId;

    @Column(name = "visitor_id", nullable = false)
    private String visitorId;

    @Column(name = "first_visited_at", nullable = false, updatable = false)
    private Instant firstVisitedAt = Instant.now();

    @Column(name = "last_visited_at", nullable = false)
    private Instant lastVisitedAt = Instant.now();
}
