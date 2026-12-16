package com.commengine.repository;

import com.commengine.entity.CoinSeller;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface CoinSellerRepository extends JpaRepository<CoinSeller, String> {
    Optional<CoinSeller> findBySellerId(String sellerId);
    boolean existsBySellerId(String sellerId);
    boolean existsByPhone(String phone);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from CoinSeller s where s.id = :id")
    Optional<CoinSeller> lockById(@Param("id") String id);

    /** Atomic: balance can never go below zero. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update CoinSeller s set s.coins = s.coins - :amt where s.id = :id and s.coins >= :amt")
    int deduct(@Param("id") String id, @Param("amt") long amt);
}
