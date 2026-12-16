package com.commengine.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** Seller ledger. type: ADMIN_CREDIT (+), ADMIN_DEBIT (-), SELL (- , coins sent to an app user). */
@Entity
@Table(name = "coin_seller_txs", indexes = @Index(name = "idx_cs_tx_seller_created", columnList = "seller_pk, created_at"))
@Getter
@Setter
@NoArgsConstructor
public class CoinSellerTx {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "seller_pk", nullable = false)
    private String sellerPk;

    @Column(nullable = false, length = 20)
    private String type;

    /** Signed change to the seller's balance. */
    @Column(nullable = false)
    private long amount;

    @Column(name = "balance_after", nullable = false)
    private long balanceAfter;

    /** Only for SELL: who received the coins. */
    @Column(name = "user_id")
    private String userId;

    @Column(name = "user_public_id", length = 12)
    private String userPublicId;

    @Column(name = "user_name", length = 100)
    private String userName;

    @Column(length = 200)
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();
}
