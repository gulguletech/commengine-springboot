package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * One thing on the store shelf. Managed from the admin panel.
 * Priced PER DAY in coins; a user picks how many days when buying. A free item costs nothing and is usable by everyone.
 */
@Entity
@Table(name = "store_items", indexes = @Index(name = "idx_store_items_category", columnList = "category, active"))
@Getter
@Setter
@NoArgsConstructor
public class StoreItem {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private StoreCategory category;

    @Column(nullable = false, length = 60)
    private String name;

    /** Free items are usable by every user without buying. */
    @Column(nullable = false)
    private boolean free = false;

    /** Coins per day. 0 when free. */
    @Column(name = "price_per_day", nullable = false)
    private long pricePerDay = 0;

    /** Main artwork: frame PNG, bubble PNG, background image. For ENTRY_EFFECT this is the small preview image. */
    @Column(name = "image_url", length = 600)
    private String imageUrl;

    @Column(name = "image_public_id", length = 300)
    private String imagePublicId;

    /** ENTRY_EFFECT only: the MP4 played when the user enters a room. */
    @Column(name = "video_url", length = 600)
    private String videoUrl;

    @Column(name = "video_public_id", length = 300)
    private String videoPublicId;

    /** BUBBLE only: colour of the message text drawn on the bubble, e.g. #FFFFFF. */
    @Column(name = "text_color", length = 9)
    private String textColor;

    /** BACKGROUND only: 0..0.8 darkness drawn over the picture so white UI stays readable. */
    @Column(name = "scrim")
    private Double scrim;

    /**
     * FRAME only: how the frame sits around the avatar, set by the admin in the frame editor. All relative to the
     * avatar's diameter: frameScale = frame image width / avatar diameter, frameOffsetX/Y = shift of the frame's centre
     * from the avatar's centre (right / down positive), frameAspect = image width / height. Null = old frame
     * (square, 512 px, hole = 70% of the width).
     */
    @Column(name = "frame_scale") private Double frameScale;
    @Column(name = "frame_offset_x") private Double frameOffsetX;
    @Column(name = "frame_offset_y") private Double frameOffsetY;
    @Column(name = "frame_aspect") private Double frameAspect;

    /** VIP-exclusive: free for active VIP members, not for sale to anyone else. Price is ignored. */
    @Column(name = "vip_only", nullable = false, columnDefinition = "boolean default false")
    private boolean vipOnly = false;

    /**
     * Which VIP level (2, 4, 5, 6, 7 or 8) this item belongs to when vipOnly. A user of that level or higher uses it for
     * free; nobody can buy it. Items of level 2 and 4 are hidden in the store from everyone below those levels.
     * null on a vipOnly item = an old VIP item (treated as level 5).
     */
    @Column(name = "vip_level")
    private Integer vipLevel;

    /** Sets the VIP level and keeps vipOnly in step (null = a normal item). */
    public void setVipLevel(Integer level) {
        this.vipLevel = level;
        this.vipOnly = level != null;
    }

    /** The level this item needs, 0 when it is not a VIP item. */
    public int requiredVipLevel() {
        return !vipOnly ? 0 : (vipLevel == null ? 5 : vipLevel);
    }

    /**
     * Officials-only: shown and usable only by officials (super admins, BDs, agency owners). Never for sale, never a
     * reward, never given to ordinary users. A super admin hands it to other officials from the super admin portal.
     */
    @Column(name = "official_only", nullable = false, columnDefinition = "boolean default false")
    private boolean officialOnly = false;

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

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
