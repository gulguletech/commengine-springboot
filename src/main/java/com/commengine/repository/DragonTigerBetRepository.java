package com.commengine.repository;

import com.commengine.entity.DragonTigerBet;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface DragonTigerBetRepository extends JpaRepository<DragonTigerBet, String> {
    Optional<DragonTigerBet> findByUserIdAndRound(String userId, long round);

    @Query("select b from DragonTigerBet b where b.settled = false and b.round <= :max order by b.round")
    List<DragonTigerBet> findUnsettled(@Param("max") long max, Pageable page);

    /** Only one caller can settle a bet. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update DragonTigerBet b set b.settled = true, b.payout = :payout where b.id = :id and b.settled = false")
    int markSettled(@Param("id") String id, @Param("payout") long payout);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update DragonTigerBet b set b.dragon = b.dragon + :d, b.tiger = b.tiger + :t, b.tie = b.tie + :e where b.id = :id and b.settled = false")
    int add(@Param("id") String id, @Param("d") long d, @Param("t") long t, @Param("e") long e);

    List<DragonTigerBet> findByUserIdAndSettledTrueOrderByRoundDesc(String userId, Pageable page);

    List<DragonTigerBet> findByRoundAndPayoutGreaterThanOrderByPayoutDesc(long round, long min, Pageable page);

    long countByRound(long round);
}
