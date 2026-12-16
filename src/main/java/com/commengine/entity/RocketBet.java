package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * One row per player per Rocket round (the player's whole "fuel" for that round).
 * cashoutX100 is the multiplier x100 the player escaped at (null = never escaped / lost).
 */
@Entity
@Table(
        name = "rocket_bets",
        uniqueConstraints = @UniqueConstraint(name = "uk_rocket_bets_user_round", columnNames = {"user_id", "round"}),
        indexes = {
                @Index(name = "idx_rocket_bets_created", columnList = "created_at"),
                @Index(name = "idx_rocket_bets_round", columnList = "round"),
                @Index(name = "idx_rocket_bets_unsettled", columnList = "settled, round"),
                @Index(name = "idx_rocket_bets_user", columnList = "user_id, settled, round")
        }
)
@Getter
@Setter
@NoArgsConstructor
public class RocketBet {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(name = "round", nullable = false)
    private long round;

    /** Total coins put in this round. */
    @Column(name = "amount", nullable = false)
    private long amount;

    /** Escape automatically at this multiplier x100 (e.g. 204 = 2.04x). Null = manual only. */
    @Column(name = "auto_escape_x100")
    private Integer autoEscapeX100;

    @Column(name = "cashout_x100")
    private Integer cashoutX100;

    @Column(name = "settled", nullable = false)
    private boolean settled = false;

    @Column(name = "payout", nullable = false)
    private long payout = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "cashed_at")
    private Instant cashedAt;
}
