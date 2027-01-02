package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    /** Short 7-digit ID people can search and share (the long `id` stays internal). */
    @Column(name = "public_id", unique = true, length = 12)
    private String publicId;

    @Column(nullable = false)
    private String name;

    /** Null for accounts created with Google. */
    @Column(unique = true)
    private String phone;

    /** Google account id (the "sub" claim). Null for phone accounts. */
    @Column(name = "google_sub", unique = true, length = 64)
    private String googleSub;

    @Column(length = 320)
    private String email;

    @Column(nullable = false)
    private Integer age;

    @Enumerated(EnumType.STRING)
    private Gender gender;

    @Column(length = 300)
    private String bio;

    /** One of Catalog.LANGUAGES. Null for accounts made before languages existed. */
    @Column(length = 30)
    private String language;

    /** Every language the user speaks, comma separated ("Hindi,Telugu"). `language` keeps the first one for older app versions. */
    @Column(name = "languages", length = 300)
    private String languages;

    /** All languages the user speaks (falls back to the old single `language`). */
    public java.util.List<String> languageList() {
        return com.commengine.util.Catalog.languageList(languages, language);
    }

    /** Sets the full list; `language` becomes the first entry. */
    public void applyLanguages(java.util.List<String> list) {
        this.languages = com.commengine.util.Catalog.joinLanguages(list);
        this.language = list == null || list.isEmpty() ? null : list.get(0);
    }

    /**
     * The highest VIP level (2, 4, 5, 6, 7 or 8) the user holds, copied from their VIP grants so every user payload can
     * show it without a query. Only counts while vipTierExpiresAt is in the future - use vipLevel().
     */
    @Column(name = "vip_tier", columnDefinition = "integer default 0")
    private Integer vipTier;

    public java.time.Instant getVipTierExpiresAt() {
        return developer ? DEVELOPER_UNTIL : vipTierExpiresAt;
    }

    /** When the level in vipTier ends. */
    @Column(name = "vip_tier_expires_at")
    private java.time.Instant vipTierExpiresAt;

    /** VIP level in force right now: 0 (none), 2, 4, 5, 6, 7 or 8. */
    public int vipLevel() {
        if (developer) return 8;
        return vipTier != null && vipTier > 0 && vipTierExpiresAt != null && vipTierExpiresAt.isAfter(java.time.Instant.now()) ? vipTier : 0;
    }

    /** The VIP everyone can see and buy into (levels 5-8). Levels 2 and 4 are quiet perks and are not shown as VIP. */
    public boolean isVip() {
        return vipLevel() >= 5;
    }

    /** Own room background the user bought (7 days): image or video. The old VIP picture has no expiry and is not usable. */
    @Column(name = "custom_bg_url", length = 600)
    private String customBgUrl;

    @Column(name = "custom_bg_public_id", length = 300)
    private String customBgPublicId;

    /** "image" or "video"; null for pictures uploaded under the old VIP. */
    @Column(name = "custom_bg_kind", length = 10)
    private String customBgKind;

    /** When the bought own background runs out. null = old VIP picture (kept in rooms that already use it, cannot be picked again). */
    @Column(name = "custom_bg_expires_at")
    private java.time.Instant customBgExpiresAt;

    public boolean customBgActive() {
        return customBgUrl != null && customBgExpiresAt != null && customBgExpiresAt.isAfter(java.time.Instant.now());
    }

    /** Short looping video profile picture (VIP 5+, 3 MB max). */
    /** Expo push token of the user's phone (one device, the latest login). */
    @Column(name = "push_token", length = 200)
    private String pushToken;

    @Column(name = "avatar_video_url", length = 600)
    private String avatarVideoUrl;

    @Column(name = "avatar_video_public_id", length = 300)
    private String avatarVideoPublicId;

    /** The video picture, only while the user still has VIP 5+. */
    public String activeAvatarVideoUrl() {
        return avatarVideoUrl != null && vipLevel() >= 5 ? avatarVideoUrl : null;
    }

    private String avatarUrl;

    @Column(nullable = false)
    private boolean isVerified = false;

    @Column(nullable = false)
    private boolean isOnline = false;

    @Column(nullable = false)
    private Instant lastSeen = Instant.now();

    /** Set from the admin panel. A banned user cannot log in, call the API, or connect to sockets. */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean banned = false;

    /** Set from the admin panel. A ghost moderator enters any audio room unseen and listen-only. */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean ghost = false;

    /** Official super admin (set from the admin panel). A super admin can never also be in an agency. */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean superAdmin = false;

    /** Set ONLY in the database: every item and every VIP feature, free. No API or admin screen writes it. */
    @Column(name = "developer", nullable = false, columnDefinition = "boolean default false")
    private boolean developer = false;

    public static final java.time.Instant DEVELOPER_UNTIL = java.time.Instant.parse("2099-12-31T00:00:00Z");

    private Instant bannedAt;

    @Column(length = 200)
    private String banReason;

    /** Set when the user deleted their own account (the row is kept, but anonymised, so old records stay valid). */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    // ---- equipped store items (denormalised so DtoMapper can attach them to every user payload without a DB call) ----

    @Column(name = "frame_item_id") private String frameItemId;
    @Column(name = "frame_url", length = 600) private String frameUrl;
    @Column(name = "frame_expires_at") private Instant frameExpiresAt;

    @Column(name = "bubble_item_id") private String bubbleItemId;
    @Column(name = "bubble_url", length = 600) private String bubbleUrl;
    @Column(name = "bubble_text_color", length = 9) private String bubbleTextColor;
    @Column(name = "bubble_expires_at") private Instant bubbleExpiresAt;

    @Column(name = "entry_item_id") private String entryItemId;
    @Column(name = "entry_name", length = 60) private String entryName;
    @Column(name = "entry_video_url", length = 600) private String entryVideoUrl;
    @Column(name = "entry_expires_at") private Instant entryExpiresAt;

    /** null expiry = a free item that never runs out. */
    private static boolean live(Instant expiresAt) {
        return expiresAt == null || expiresAt.isAfter(Instant.now());
    }

    public String activeFrameUrl() {
        return frameUrl != null && live(frameExpiresAt) ? frameUrl : null;
    }

    public boolean hasActiveBubble() {
        return bubbleUrl != null && live(bubbleExpiresAt);
    }

    public boolean hasActiveEntryEffect() {
        return entryVideoUrl != null && live(entryExpiresAt);
    }

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    @PreUpdate
    public void onUpdate() {
        this.updatedAt = Instant.now();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof User other)) return false;
        return id != null && id.equals(other.id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
