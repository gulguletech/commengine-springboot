package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One row per player per round. */
@Entity
@Table(name = "dragon_tiger_bets",
        uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "round"}),
        indexes = @Index(columnList = "settled, round"))
@Getter
@Setter
@NoArgsConstructor
public class DragonTigerBet {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;
    @Column(name = "user_id", nullable = false)
    private String userId;
    @Column(name = "round", nullable = false)
    private long round;
    private long dragon;
    private long tiger;
    private long tie;
    private long payout;
    private boolean settled;
}
