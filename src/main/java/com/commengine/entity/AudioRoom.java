package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "audio_rooms")
@Getter
@Setter
@NoArgsConstructor
public class AudioRoom {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(nullable = false)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private RoomType type = RoomType.PUBLIC;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private RoomStatus status = RoomStatus.ACTIVE;

    @Column(nullable = false, unique = true)
    private String channelName;

    private String coverUrl;

    /** One of Catalog.ROOM_CATEGORIES (FUN, MUSIC, GAME, ...). */
    @Column(length = 20)
    private String category;

    /** The host's language when the room was created. */
    @Column(length = 30)
    private String language;

    /** How many seats the room has: 4, 8, 12, 16 or 20. The host picks it when creating the room and can change it later. */
    @Column(name = "seat_count", nullable = false, columnDefinition = "integer default 12")
    private int seatCount = 8;

    /** Every language the host speaks when the room was created ("Hindi,Telugu"). Home's language filter matches on any of them. */
    @Column(name = "languages", length = 300)
    private String languages;

    /** Never serialize this to a client response — see AudioRoomService#sanitize. */
    private String passcode;

    // ---- background from the store (denormalised copy, set by the host) ----
    @Column(name = "background_item_id")
    private String backgroundItemId;
    @Column(name = "background_url", length = 600)
    private String backgroundUrl;
    @Column(name = "background_thumb_url", length = 600)
    private String backgroundThumbUrl;
    private Double backgroundScrim;
    /** The host's own VIDEO background (the image url above is its still picture). null = a picture background. */
    @Column(name = "background_video_url", length = 600)
    private String backgroundVideoUrl;
    /** When the host's rental of a paid background runs out. null = free background. */
    private Instant backgroundExpiresAt;

    public boolean hasActiveBackground() {
        return backgroundUrl != null && (backgroundExpiresAt == null || backgroundExpiresAt.isAfter(Instant.now()));
    }

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    private Instant endedAt;

    /**
     * A host keeps ONE persistent room. It is online while somebody is inside it and offline (hidden from every list,
     * nobody can join) once the last person leaves. The host coming back flips it online again.
     */
    @Column(name = "online", nullable = false, columnDefinition = "boolean default true")
    private boolean online = true;

    /**
     * Set by an admin. An always-online room never goes offline: it stays listed on Home and joinable even when
     * nobody is inside (host gone, last person left, sweeper run, host pressing "close room").
     */
    @Column(name = "always_online", nullable = false, columnDefinition = "boolean default false")
    private boolean alwaysOnline = false;

    /**
     * Set by an admin. 1 = always the first room on Home, 2 = second, and so on. null = not ranked: every room
     * without a number is shuffled each time the list is loaded (see AudioRoomService#listRooms).
     */
    @Column(name = "sort_number")
    private Integer sortNumber;

    /** Set by an admin (e.g. "Official"). Shown on the room card instead of the category; null = show the category. */
    @Column(name = "label", length = 30)
    private String label;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "host_id", nullable = false)
    private User host;

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AudioRoom other)) return false;
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() { return getClass().hashCode(); }
}
