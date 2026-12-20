package com.commengine.repository;

import com.commengine.entity.WalletTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, String>, JpaSpecificationExecutor<WalletTransaction> {

    List<WalletTransaction> findByUserIdOrderByCreatedAtDesc(String userId, Pageable pageable);

    /** Wallet history without the given types (game bets/wins are hidden from the wallet). */
    List<WalletTransaction> findByUserIdAndTypeNotInOrderByCreatedAtDesc(String userId, Collection<String> types, Pageable pageable);

    /** Coins a user was credited by a coin seller since a moment (the seller part of the VIP recharge amount, see VipService). */
    @Query("select coalesce(sum(t.amount), 0) from WalletTransaction t where t.userId = :userId and t.currency = 'COINS' and t.type in :types and t.amount > 0 and t.createdAt >= :since")
    long sumRechargeSince(@Param("userId") String userId, @Param("types") Collection<String> types, @Param("since") Instant since);

    boolean existsByUserIdAndTypeAndRef(String userId, String type, String ref);

    // ---- admin panel ----
    Page<WalletTransaction> findByType(String type, Pageable pageable);

    Page<WalletTransaction> findByUserId(String userId, Pageable pageable);

    long countByTypeAndCreatedAtAfter(String type, Instant after);

    @Query("select coalesce(sum(-t.amount), 0) from WalletTransaction t where t.type = :type and t.createdAt >= :after")
    long sumSpentSince(@Param("type") String type, @Param("after") Instant after);

    /** [userId, beans] for everyone who received gifts inside [from, to). */
    @Query("select t.userId, sum(t.amount) from WalletTransaction t where t.currency = 'BEANS' and t.type = 'GIFT_RECEIVED' and t.createdAt >= :from and t.createdAt < :to group by t.userId")
    java.util.List<Object[]> sumGiftBeansByUser(@Param("from") Instant from, @Param("to") Instant to);

    /** Beans (= diamonds) a user earned from gifts inside [from, to). */
    @Query("select coalesce(sum(t.amount), 0) from WalletTransaction t where t.userId = :userId and t.currency = 'BEANS' and t.type = 'GIFT_RECEIVED' and t.createdAt >= :from and t.createdAt < :to")
    long sumGiftBeans(@Param("userId") String userId, @Param("from") Instant from, @Param("to") Instant to);
}
