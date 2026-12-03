package com.commengine.repository;

import com.commengine.entity.RocketBet;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RocketBetRepository extends JpaRepository<RocketBet, String> {

    Optional<RocketBet> findByUserIdAndRound(String userId, long round);

    /** Finished rounds that still have to be paid (lost bets are closed with payout 0). */
    @Query("select b from RocketBet b where b.settled = false and b.round <= :maxRound order by b.round asc")
    List<RocketBet> findUnsettled(@Param("maxRound") long maxRound, Pageable pageable);

    /** Bets of a running round that asked to escape automatically at or below this multiplier. */
    @Query("select b from RocketBet b where b.round = :round and b.settled = false and b.autoEscapeX100 is not null and b.autoEscapeX100 <= :mx")
    List<RocketBet> findAutoDue(@Param("round") long round, @Param("mx") int mx, Pageable pageable);

    /** Only one caller can flip settled false -> true, so a bet is paid at most once. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RocketBet b set b.settled = true, b.cashoutX100 = :cash, b.payout = :payout, b.cashedAt = :at where b.id = :id and b.settled = false")
    int markSettled(@Param("id") String id, @Param("cash") Integer cash, @Param("payout") long payout, @Param("at") Instant at);

    /** Player's own bet may only change while the round is still unsettled. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RocketBet b set b.amount = b.amount + :add, b.autoEscapeX100 = :auto where b.id = :id and b.settled = false")
    int addFuel(@Param("id") String id, @Param("add") long add, @Param("auto") Integer auto);

    List<RocketBet> findByUserIdAndSettledTrueOrderByRoundDesc(String userId, Pageable pageable);

    @Query("select count(b), coalesce(sum(b.amount), 0) from RocketBet b where b.round = :round")
    List<Object[]> roundTotals(@Param("round") long round);

    /** Latest escapes of a round (live feed). */
    @Query("select b from RocketBet b where b.round = :round and b.cashoutX100 is not null order by b.cashedAt desc")
    List<RocketBet> latestEscapes(@Param("round") long round, Pageable pageable);

    /** rows of [userId, amount, payout, cashoutX100] for one round, biggest payout first (podium) */
    @Query("select b.userId, b.amount, b.payout, b.cashoutX100 from RocketBet b where b.round = :round and b.settled = true and b.payout > 0 order by b.payout desc")
    List<Object[]> roundTop(@Param("round") long round, Pageable pageable);
}
