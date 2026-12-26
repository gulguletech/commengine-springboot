package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.GameBet;
import com.commengine.entity.User;
import com.commengine.repository.GameBetRepository;
import com.commengine.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Dragon Tiger game.
 *
 * Post-deploy rounds use a 60/40 split (HMAC-derived coin flip per round):
 *   - 60% of rounds: house-friendly → argmin(payout) = cheapest side wins
 *   - 40% of rounds: user-friendly  → argmax(payout) = most expensive side wins
 *
 * The coin flip comes from HMAC(secret, "dragon-tiger-tilt:"+round) % 100 < 60,
 * so it is deterministic per round (state / settle / history all agree) but
 * unpredictable to clients (they cannot see the secret).
 *
 * Card reveal is always consistent with the chosen winner (cardsForWinner).
 *
 * Pre-deploy rounds (round < POOL_OUTCOME_START_ROUND) keep the legacy HMAC
 * outcome and cards so history and payouts stay consistent. Empty rounds
 * fall back to HMAC too (nobody wins, nobody loses).
 *
 * ⚠ WARNING — READ THE NOTES IN THE CHAT:
 *   This is STILL exploitable by a smart player who computes argmin from the
 *   visible pool and bets on that side (≈ +20% EV at 60/40).
 *   Tie-heavy pools can also be net-negative for the house (tie pays 9×).
 *   If you want it truly unexploitable, set HOUSE_FRIENDLY_PERCENT = 100
 *   and cap argmax via Option A, or revert to pure HMAC.
 */
@Service
public class DragonTigerService {
    static final long BET_MS = 12_000, REVEAL_MS = 4_000, RESULT_MS = 4_000, ROUND_MS = BET_MS + REVEAL_MS + RESULT_MS;
    static final long MAX_PER_ROUND = 500_000, UNIT = 1_000;
    static final String GAME = "dragon-tiger";
    /** game_bets.option_index is the position in this list. */
    static final List<String> SIDES = List.of("dragon", "tiger", "tie");

    /**
     * Rounds with this number or higher use the pool-based outcome.
     * Lower rounds (already paid before this deploy) keep the legacy HMAC outcome.
     */
    private static final long POOL_OUTCOME_START_ROUND =
            System.currentTimeMillis() / ROUND_MS + 1;

    /**
     * Percentage of rounds (0..100) that pick the house-friendly argmin side.
     * 60 → 60% argmin (house-friendly) / 40% argmax (user-friendly).
     * Tune this to adjust house edge vs. user win rate.
     */
    private static final int HOUSE_FRIENDLY_PERCENT = 60;

    private final GameBetRepository bets;
    private final WalletService walletService;
    private final UserRepository users;

    @Value("${GAME_SECRET:${JWT_SECRET:change_me}}")
    private String secret;

    public DragonTigerService(GameBetRepository bets, WalletService walletService, UserRepository users) {
        this.bets = bets;
        this.walletService = walletService;
        this.users = users;
    }

    // ---- round maths -------------------------------------------------------------------------

    /**
     * Cards for a round ({dragonRank, dragonSuit, tigerRank, tigerSuit}).
     * Pre-deploy  → HMAC (original deal, kept for history).
     * Post-deploy → cards consistent with the pool-selected winner (60% argmin / 40% argmax).
     */
    int[] cards(long round) {
        if (round < POOL_OUTCOME_START_ROUND) return historicalCards(round);
        String w = poolWinner(round);
        return w != null ? cardsForWinner(round, w) : historicalCards(round);
    }

    /** Original HMAC card deal — used for pre-deploy and empty rounds. */
    private int[] historicalCards(long round) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal(("dragon-tiger:" + round).getBytes(StandardCharsets.UTF_8));
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(h);
            int first = (int) ((buf.getLong() & Long.MAX_VALUE) % 416);
            int second = (int) ((buf.getLong() & Long.MAX_VALUE) % 415);
            if (second >= first) second++;
            return new int[]{first % 13 + 1, first % 52 / 13, second % 13 + 1, second % 52 / 13};
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compute result", e);
        }
    }

    /** Cards that produce the given winner (deterministic from round + winner + secret). */
    private int[] cardsForWinner(long round, String winner) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal(("dragon-tiger-cards:" + round + ":" + winner).getBytes(StandardCharsets.UTF_8));
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.wrap(h);
            long u1 = buf.getLong();
            long u2 = buf.getLong();
            long u3 = buf.getLong();
            long u4 = buf.getLong();
            int dSuit = (int) Math.floorMod(u1, 4L);
            int tSuit = (int) Math.floorMod(u2, 4L);

            if ("tie".equals(winner)) {
                int rank = (int) Math.floorMod(u3, 13L) + 1;
                if (tSuit == dSuit) tSuit = (tSuit + 1) % 4;
                return new int[]{rank, dSuit, rank, tSuit};
            }

            int r1 = (int) Math.floorMod(u3, 13L) + 1;
            int r2 = (int) Math.floorMod(u4, 12L) + 1;
            if (r2 >= r1) r2++;

            int dRank = "dragon".equals(winner) ? Math.max(r1, r2) : Math.min(r1, r2);
            int tRank = "dragon".equals(winner) ? Math.min(r1, r2) : Math.max(r1, r2);
            return new int[]{dRank, dSuit, tRank, tSuit};
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compute cards", e);
        }
    }

    /**
     * Winner of a round.
     * Pre-deploy  → HMAC outcome from {@link #historicalCards(long)}.
     * Post-deploy → 60/40 pool pick from {@link #poolWinner(long)} (or HMAC if empty).
     */
    private String winner(long round) {
        if (round < POOL_OUTCOME_START_ROUND) return historicalWinner(round);
        String w = poolWinner(round);
        return w != null ? w : historicalWinner(round);
    }

    private String historicalWinner(long round) {
        int[] c = historicalCards(round);
        return c[0] > c[2] ? "dragon" : c[0] < c[2] ? "tiger" : "tie";
    }

    /**
     * Pool-based winner. Returns null when the round has no bets (caller falls back to HMAC).
     *
     * Payout totals for each side (all chips are multiples of UNIT=1000, so /2 is exact):
     *   dragon wins  ->  2 * pool[dragon]
     *   tiger wins   ->  2 * pool[tiger]
     *   tie wins     ->  pool[dragon]/2 + pool[tiger]/2 + 9 * pool[tie]
     *
     * Coin flip (HMAC-derived, deterministic per round, unpredictable to clients):
     *   - 60% of rounds → pick the side with the smallest payout (house-friendly)
     *   - 40% of rounds → pick the side with the largest payout (user-friendly)
     *
     * Ties between equal-payout candidates are broken deterministically from the round number.
     */
    private String poolWinner(long round) {
        long[] pool = new long[3];
        long total = 0;
        for (Object[] r : bets.poolByOption(GAME, round)) {
            int opt = ((Number) r[0]).intValue();
            if (opt >= 0 && opt < 3) {
                pool[opt] = ((Number) r[1]).longValue();
                total += pool[opt];
            }
        }
        if (total == 0) return null;

        long[] payouts = {
                2 * pool[0],
                2 * pool[1],
                pool[0] / 2 + pool[1] / 2 + 9 * pool[2]
        };

        // HMAC-derived 0..99 coin flip; < HOUSE_FRIENDLY_PERCENT → argmin, else argmax.
        boolean houseFriendly = (Math.floorMod(tiltHash(round), 100L) < HOUSE_FRIENDLY_PERCENT);

        long target = houseFriendly ? Long.MAX_VALUE : Long.MIN_VALUE;
        for (long p : payouts) {
            if (houseFriendly) target = Math.min(target, p);
            else target = Math.max(target, p);
        }

        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < 3; i++) if (payouts[i] == target) candidates.add(i);
        return SIDES.get(pickDeterministic(round, candidates));
    }

    /** Deterministic 64-bit hash from HMAC(secret, "dragon-tiger-tilt:"+round). */
    private long tiltHash(long round) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal(("dragon-tiger-tilt:" + round).getBytes(StandardCharsets.UTF_8));
            return java.nio.ByteBuffer.wrap(h).getLong();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compute tilt", e);
        }
    }

    /**
     * Deterministic tie-break derived only from the round number.
     * Reproducible across state / settle / history but not trivially predictable.
     */
    private static int pickDeterministic(long round, List<Integer> candidates) {
        if (candidates.size() == 1) return candidates.get(0);
        long h = round * 0x9E3779B97F4A7C15L;
        h ^= (h >>> 30);
        h *= 0xBF58476D1CE4E5B9L;
        h ^= (h >>> 27);
        h *= 0x94D049BB133111EBL;
        h ^= (h >>> 31);
        return candidates.get((int) Math.floorMod(h, (long) candidates.size()));
    }

    /** Total returned: dragon/tiger 2x, tie 9x. On a tie, dragon and tiger bets get half back. */
    private long payoutFor(GameBet b, String winner) {
        String side = SIDES.get(b.getOptionIndex());
        if (side.equals(winner)) return b.getAmount() * ("tie".equals(winner) ? 9 : 2);
        return "tie".equals(winner) ? b.getAmount() / 2 : 0;
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 7000)
    @Transactional
    public void settle() {
        long now = System.currentTimeMillis();
        long round = now / ROUND_MS;
        long due = now % ROUND_MS >= BET_MS + REVEAL_MS ? round : round - 1;
        List<GameBet> unsettled = bets.findUnsettled(GAME, due, PageRequest.of(0, 500));
        if (unsettled.isEmpty()) return;

        Map<Long, String> winnerCache = new HashMap<>();
        for (GameBet b : unsettled) {
            String w = winnerCache.computeIfAbsent(b.getRound(), this::winner);
            long pay = payoutFor(b, w);
            if (bets.markSettled(b.getId(), pay) == 1 && pay > 0) {
                walletService.adjust(
                        b.getUserId(),
                        WalletService.COINS,
                        pay,
                        "GAME_WIN",
                        GAME + ":win:" + b.getId(),
                        "Dragon Tiger win · round " + b.getRound()
                );
            }
        }
    }

    @Transactional
    public Map<String, Object> state(User user) {
        settle();
        long now = System.currentTimeMillis();
        long round = now / ROUND_MS, start = round * ROUND_MS, t = now - start;
        String phase = t < BET_MS ? "BETTING" : t < BET_MS + REVEAL_MS ? "REVEAL" : "RESULT";
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("round", round);
        d.put("phase", phase);
        d.put("serverTime", now);
        d.put("roundStartMs", start);
        d.put("bettingMs", BET_MS);
        d.put("revealMs", REVEAL_MS);
        d.put("maxPerRound", MAX_PER_ROUND);
        d.put("chips", walletService.ensure(user.getId()).getCoins());
        d.put("myBet", myBet(user.getId(), round));
        d.put("players", bets.countDistinctUsers(GAME, round));
        Map<String, Long> pool = new LinkedHashMap<>();
        SIDES.forEach(side -> pool.put(side, 0L));
        for (Object[] r : bets.poolByOption(GAME, round)) {
            pool.put(SIDES.get(((Number) r[0]).intValue()), ((Number) r[1]).longValue());
        }
        d.put("pool", pool);
        if (!"BETTING".equals(phase)) {
            d.put("cards", cards(round));
            d.put("winner", winner(round));
        }
        if ("RESULT".equals(phase)) {
            List<Map<String, Object>> top = new ArrayList<>();
            for (Object[] r : bets.roundRevenue(GAME, round, PageRequest.of(0, 3))) {
                String name = users.findById((String) r[0]).map(User::getName).orElse("Player");
                top.add(Map.of("name", name == null ? "Player" : name, "payout", ((Number) r[1]).longValue()));
            }
            d.put("top", top);
        }
        List<String> history = new ArrayList<>();
        for (long r = "RESULT".equals(phase) ? round : round - 1, i = 0; i < 20; i++, r--) history.add(winner(r));
        d.put("history", history);
        return d;
    }

    @Transactional
    public Map<String, Object> bet(User user, String side, long amount) {
        if (amount < UNIT || amount % UNIT != 0 || amount > MAX_PER_ROUND) throw ApiException.badRequest("Invalid chip amount");
        if (side == null || !SIDES.contains(side)) throw ApiException.badRequest("Invalid side");
        long now = System.currentTimeMillis();
        long round = now / ROUND_MS;
        if (now % ROUND_MS > BET_MS - 500) throw ApiException.unprocessable("Betting is closed");
        // Debit first: it locks the wallet row, so two quick taps can't both slip past the round limit.
        walletService.adjust(
                user.getId(),
                WalletService.COINS,
                -amount,
                "GAME_BET",
                GAME + ":bet:" + UUID.randomUUID(),
                "Dragon Tiger bet · round " + round
        );
        if (bets.sumAmount(user.getId(), GAME, round) + amount > MAX_PER_ROUND) {
            throw ApiException.unprocessable("Round limit reached"); // rolls the debit back
        }
        List<Integer> picked = bets.findDistinctOptions(user.getId(), GAME, round);
        if (picked.size() >= 2 && !picked.contains(SIDES.indexOf(side))) {
            throw ApiException.unprocessable("You can bet on only 2 of the 3 sides"); // rolls the debit back
        }
        GameBet b = new GameBet();
        b.setUserId(user.getId());
        b.setGame(GAME);
        b.setRound(round);
        b.setOptionIndex(SIDES.indexOf(side));
        b.setAmount(amount);
        bets.save(b);
        return Map.of("chips", walletService.ensure(user.getId()).getCoins(),
                "myBet", myBet(user.getId(), round));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> history(User user) {
        // Large enough for 30 full rounds of the smallest chip.
        int rows = (int) (30 * MAX_PER_ROUND / UNIT);
        Map<Long, List<GameBet>> byRound = new LinkedHashMap<>();
        for (GameBet b : bets.findByUserIdAndGameAndSettledTrueOrderByRoundDescCreatedAtAsc(user.getId(), GAME, PageRequest.of(0, rows))) {
            byRound.computeIfAbsent(b.getRound(), k -> new ArrayList<>()).add(b);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<Long, List<GameBet>> e : byRound.entrySet()) {
            if (out.size() == 30) break;
            Map<String, Object> m = betMap(e.getValue());
            m.put("round", e.getKey());
            m.put("winner", winner(e.getKey()));
            out.add(m);
        }
        return Map.of("rounds", out);
    }

    /** The player's bets on one round, or null if there are none. */
    private Map<String, Object> myBet(String userId, long round) {
        List<GameBet> mine = bets.findByUserIdAndGameAndRound(userId, GAME, round);
        return mine.isEmpty() ? null : betMap(mine);
    }

    private static Map<String, Object> betMap(List<GameBet> list) {
        long[] sum = new long[SIDES.size()];
        long payout = 0;
        for (GameBet b : list) {
            sum[b.getOptionIndex()] += b.getAmount();
            payout += b.getPayout();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < sum.length; i++) m.put(SIDES.get(i), sum[i]);
        m.put("payout", payout);
        return m;
    }
}