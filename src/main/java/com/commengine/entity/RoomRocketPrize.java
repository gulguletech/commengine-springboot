package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** One prize the admin put on a rocket: coins, or a store item for some days. */
@Entity
@Table(name = "room_rocket_prizes")
@Getter
@Setter
@NoArgsConstructor
public class RoomRocketPrize {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "level", nullable = false)
    private int level;

    /** COINS or ITEM */
    @Column(name = "type", nullable = false, length = 10)
    private String type;

    @Column(name = "coins", nullable = false)
    private long coins;

    @Column(name = "item_id", length = 64)
    private String itemId;

    @Column(name = "item_days", nullable = false)
    private int itemDays;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
