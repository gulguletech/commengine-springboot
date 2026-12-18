package com.commengine.repository;

import com.commengine.entity.GameBet;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface GameBetRepository extends JpaRepository<GameBet, String> {

    List<GameBet> findByUserIdAndGameAndRound(String userId, String game, long round);

    /** How many bets (one chip tap = one row) this player already placed in a round. */
    long countByUserIdAndGameAndRound(String userId, String game, long round);

    /** The distinct items (options/boxes) this player has already bet on in a round. */
    @Query("select distinct b.optionIndex from GameBet b where b.userId = :uid and b.game = :game and b.round = :round")
    List<Integer> findDistinctOptions(@Param("uid") String uid, @Param("game") String game, @Param("round") long round);

    @Query("select coalesce(sum(b.amount), 0) from GameBet b where b.userId = :uid and b.game = :game and b.round = :round")
    long sumAmount(@Param("uid") String uid, @Param("game") String game, @Param("round") long round);

    @Query("select b from GameBet b where b.game = :game and b.settled = false and b.round <= :maxRound order by b.round asc")
    List<GameBet> findUnsettled(@Param("game") String game, @Param("maxRound") long maxRound, Pageable pageable);

    // Only one caller can flip settled false -> true, so a bet is paid at most once.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update GameBet b set b.settled = true, b.payout = :payout where b.id = :id and b.settled = false")
    int markSettled(@Param("id") String id, @Param("payout") long payout);

    // ---- Galaxy Feast: in-game history, daily revenue rank, per-round ranking ----------------

    List<GameBet> findByUserIdAndGameAndSettledTrueOrderByRoundDescCreatedAtAsc(String userId, String game, Pageable pageable);

    @Query("select coalesce(sum(b.payout), 0) from GameBet b where b.userId = :uid and b.game = :game and b.settled = true and b.createdAt >= :from")
    long sumPayoutSince(@Param("uid") String uid, @Param("game") String game, @Param("from") Instant from);

    /** rows of [userId, totalPayout], best first */
    @Query("select b.userId, sum(b.payout) from GameBet b where b.game = :game and b.settled = true and b.createdAt >= :from group by b.userId having sum(b.payout) > 0 order by sum(b.payout) desc")
    List<Object[]> topRevenue(@Param("game") String game, @Param("from") Instant from, Pageable pageable);

    /** rows of [userId, totalPayout] for one round, best first */
    @Query("select b.userId, sum(b.payout) from GameBet b where b.game = :game and b.round = :round and b.settled = true group by b.userId having sum(b.payout) > 0 order by sum(b.payout) desc")
    List<Object[]> roundRevenue(@Param("game") String game, @Param("round") long round, Pageable pageable);

    // ---- Lucky 77: live pool per option, top winners of a round (with what they bet) ------

    /** rows of [optionIndex, totalAmount] for one round (everyone's bets) */
    @Query("select b.optionIndex, coalesce(sum(b.amount), 0) from GameBet b where b.game = :game and b.round = :round group by b.optionIndex")
    List<Object[]> poolByOption(@Param("game") String game, @Param("round") long round);

    /** rows of [userId, totalBet, totalPayout] for one round, best payout first */
    @Query("select b.userId, sum(b.amount), sum(b.payout) from GameBet b where b.game = :game and b.round = :round and b.settled = true group by b.userId having sum(b.payout) > 0 order by sum(b.payout) desc")
    List<Object[]> roundTopWithBet(@Param("game") String game, @Param("round") long round, Pageable pageable);

    // ---- Fruit Party ------------------------------------------------------------------------

    @Query("select count(b) from GameBet b where b.game = :game and b.settled = false and b.round <= :maxRound")
    long countUnsettled(@Param("game") String game, @Param("maxRound") long maxRound);

    /**
     * Distinct users who placed at least one bet on a round of a given game.
     * Used by Fruit Party to distinguish single-player rounds (one distinct user)
     * from multiplayer rounds (two or more).
     *
     * Scoped by :game so other games are untouched, and it is a pure read —
     * no side effects, safe to call from any transaction.
     */
    @Query("select count(distinct b.userId) from GameBet b where b.game = :game and b.round = :round")
    long countDistinctUsers(@Param("game") String game, @Param("round") long round);
}