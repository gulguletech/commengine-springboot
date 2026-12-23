package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** A tab in the app's gift sheet (Luck, Exclusive, Music...). Managed from the admin panel; gifts point at one via gifts.category_id. */
@Entity
@Table(name = "gift_categories")
@Getter
@Setter
@NoArgsConstructor
public class GiftCategory {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(nullable = false, length = 30)
    private String name;

    /** The built-in Lucky Gift tab: multiplier sends with coins back to the sender. */
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean lucky = false;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
