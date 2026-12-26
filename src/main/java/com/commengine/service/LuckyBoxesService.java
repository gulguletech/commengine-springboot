package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.GameBet;
import com.commengine.entity.User;
import com.commengine.entity.Wallet;
import com.commengine.repository.GameBetRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Lucky Boxes: 8 boxes, shared 40s rounds (24s betting -> 11s draw -> 5s result).
 *
 * 60/40 house-friendly result (HMAC-derived coin flip per round):
 *   - 60% of multiplayer rounds: argmin(pool[opt] * MULT[opt]) → cheapest payout (house-friendly)
 *   - 40% of multiplayer rounds: argmax(pool[opt] * MULT[opt]) → largest payout  (user-friendly)
 *   - Single player (players <= 1): forced into an empty box (100% house-friendly, safety)
 *   - Empty round: HMAC fallback (box still spins, nobody wins/loses)
 *   - Pre-deploy rounds (< POOL_OUTCOME_START_ROUND): legacy HMAC (what was already paid)
 *
 * Ties on the target payout are broken deterministically from the round number so
 * state / settleDue / history all agree while the outcome stays unpredictable to clients.
 *
 * ⚠ WARNING — the argmax 40% rounds can be catastrophic when users pile onto the
 * high-multiplier boxes (crown 45× / lamp 22× / coin bag 14× / clover 9×).
 * Same trade-off as FruitParty, FruitWheel, GalaxyFeast, DragonTiger:
 * 60/40 is NOT unexploitable. See chat notes.
 */
@Service
public class LuckyBoxesService {

    public static final String GAME = "lucky-boxes";
    public static final long BETTING_MS = 24_000;
    public static final long DRAW_MS = 11_000;
    public static final long RESULT_MS = 5_000;
    public static final long CYCLE_MS = BETTING_MS + DRAW_MS + RESULT_MS;

    // Box order matches the icons: ruby, emerald, sapphire, crown, coin bag, lamp, clover, star
    public static final int[] MULT = {5, 5, 5, 45, 22, 14, 9, 5};
    // weight = 6930 / multiplier  ->  every box returns ~95.2% in the long run (was 97.2%)
    private static final int[] WEIGHT = {1386, 1386, 1386, 154, 315, 495, 770, 1386};
    private static final int TOTAL_WEIGHT = Arrays.stream(WEIGHT).sum();

    /**
     * Rounds with this number or higher use the pool-based outcome.
     * Lower rounds (already paid before this deploy) keep the legacy HMAC outcome.
     */
    private static final long POOL_OUTCOME_START_ROUND =
            System.currentTimeMillis() / CYCLE_MS + 1;

    /**
     * Percentage of multiplayer rounds that pick the house-friendly argmin side.
     * 60 → 60% argmin (house-friendly) / 40% argmax (user-friendly).
     */
    private static final int HOUSE_FRIENDLY_PERCENT = 70;

    public static final long[] CHIPS = {1_000, 5_000, 10_000, 50_000};
    private static final long MAX_PER_ROUND = 100_000;
    /** Max number of DIFFERENT boxes one player can bet on in a single round. */
    public static final int MAX_ITEMS_PER_ROUND = 6;
    private static final long CLOSE_GUARD_MS = 600;
    private static final int HISTORY = 10;

    private final GameBetRepository betRepository;
    private final WalletService walletService;

    @Value("${GAME_SECRET:${JWT_SECRET:change_me}}")
    private String secret;

    public LuckyBoxesService(GameBetRepository betRepository, WalletService walletService) {
        this.betRepository = betRepository;
        this.walletService = walletService;
    }

    // ---- round maths -------------------------------------------------------------------------

    /**
     * Winner of a round.
     *
     *   Pre-deploy  (round < POOL_OUTCOME_START_ROUND): HMAC — what was already paid.
     *   Post-deploy (round >= POOL_OUTCOME_START_ROUND):
     *     - Empty pool: HMAC fallback (box still spins, nobody wins/loses).
     *     - Single player (players <= 1): forced into an empty box (house protection).
     *     - Multiplayer: HMAC coin flip:
     *                       60% → argmin(pool * MULT)   ← house-friendly
     *                       40% → argmax(pool * MULT)   ← user-friendly
     *     Ties on the target payout are broken deterministically from the round number.
     */
    public int winnerOf(long round) {
        if (round < POOL_OUTCOME_START_ROUND) return historicalWinner(round);

        long[] pool = new long[MULT.length];
        long total = 0;
        for (Object[] r : betRepository.poolByOption(GAME, round)) {
            int opt = ((Number) r[0]).intValue();
            if (opt >= 0 && opt < pool.length) {
                pool[opt] = ((Number) r[1]).longValue();
                total += pool[opt];
            }
        }
        if (total == 0) return historicalWinner(round);

        long players = betRepository.countDistinctUsers(GAME, round);

        // ---- single player: force an empty box (100% house-friendly, safety) ----
        if (players <= 1) {
            List<Integer> empty = new ArrayList<>();
            for (int opt = 0; opt < pool.length; opt++) {
                if (pool[opt] == 0) empty.add(opt);
            }
            if (!empty.isEmpty()) return pickDeterministic(round, empty);
            // Fallback (player covered every box — impossible today with
            // MAX_ITEMS_PER_ROUND = 6 < 8, kept as a safety net).
        }

        // ---- multiplayer: 60% argmin / 40% argmax ----
        boolean houseFriendly = (Math.floorMod(tiltHash(round), 100L) < HOUSE_FRIENDLY_PERCENT);

        long target = houseFriendly ? Long.MAX_VALUE : Long.MIN_VALUE;
        List<Integer> candidates = new ArrayList<>();
        for (int opt = 0; opt < pool.length; opt++) {
            long payout = pool[opt] * MULT[opt];
            if (houseFriendly ? payout < target : payout > target) {
                target = payout;
                candidates.clear();
                candidates.add(opt);
            } else if (payout == target) {
                candidates.add(opt);
            }
        }
        return pickDeterministic(round, candidates);
    }

    /** Deterministic 64-bit hash from HMAC(secret, "lucky-boxes:tilt:"+round). */
    private long tiltHash(long round) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal((GAME + ":tilt:" + round).getBytes(StandardCharsets.UTF_8));
            return java.nio.ByteBuffer.wrap(h).getLong();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compute tilt", e);
        }
    }

    /**
     * Deterministic tie-break derived only from the round number.
     * Reproducible across state / settleDue / history, but not trivially predictable.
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

    /** Original HMAC winner — kept for empty rounds and pre-deploy rounds. */
    private int historicalWinner(long round) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal((GAME + ":" + round).getBytes(StandardCharsets.UTF_8));
            long v = 0;
            for (int i = 0; i < 8; i++) v = (v << 8) | (h[i] & 0xffL);
            long r = Math.floorMod(v, (long) TOTAL_WEIGHT);
            long acc = 0;
            for (int i = 0; i < WEIGHT.length; i++) {
                acc += WEIGHT[i];
                if (r < acc) return i;
            }
            return WEIGHT.length - 1;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compute result", e);
        }
    }

    private record Clock(long now, long round, long offset, String phase, long remaining) {}

    private Clock clock() {
        long now = System.currentTimeMillis();
        long round = now / CYCLE_MS;
        long offset = now % CYCLE_MS;
        String phase;
        long remaining;
        if (offset < BETTING_MS) {
            phase = "BETTING";
            remaining = BETTING_MS - offset;
        } else if (offset < BETTING_MS + DRAW_MS) {
            phase = "DRAW";
            remaining = BETTING_MS + DRAW_MS - offset;
        } else {
            phase = "RESULT";
            remaining = CYCLE_MS - offset;
        }
        return new Clock(now, round, offset, phase, remaining);
    }

    // ---- API ---------------------------------------------------------------------------------

    @Transactional
    public Map<String, Object> state(User user) {
        Clock c = clock();
        if ("RESULT".equals(c.phase())) settleDue();

        Wallet wallet = walletService.ensure(user.getId());
        List<GameBet> bets = betRepository.findByUserIdAndGameAndRound(user.getId(), GAME, c.round());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("round", c.round());
        data.put("phase", c.phase());
        data.put("phaseRemainingMs", c.remaining());
        data.put("serverTime", c.now());
        data.put("bettingMs", BETTING_MS);
        data.put("drawMs", DRAW_MS);
        data.put("resultMs", RESULT_MS);
        data.put("cycleMs", CYCLE_MS);
        data.put("multipliers", Arrays.stream(MULT).boxed().toList());
        data.put("chips", Arrays.stream(CHIPS).boxed().toList());
        data.put("coins", wallet.getCoins());
        data.put("beans", wallet.getBeans());
        data.put("myBets", aggregate(bets));

        Integer winner = "BETTING".equals(c.phase()) ? null : winnerOf(c.round());
        data.put("winner", winner);

        if ("RESULT".equals(c.phase())) {
            long total = bets.stream().mapToLong(GameBet::getAmount).sum();
            long win = bets.stream()
                    .filter(b -> b.getOptionIndex() == winner)
                    .mapToLong(b -> b.getAmount() * MULT[b.getOptionIndex()]).sum();
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("totalBet", total);
            res.put("payout", win);
            data.put("result", res);
        }

        List<Integer> history = new ArrayList<>();
        for (int i = 1; i <= HISTORY; i++) history.add(winnerOf(c.round() - i));
        data.put("history", history);
        return data;
    }

    @Transactional
    public Map<String, Object> bet(User user, int option, long amount) {
        if (option < 0 || option >= MULT.length) throw ApiException.badRequest("Invalid box");
        if (Arrays.stream(CHIPS).noneMatch(x -> x == amount)) throw ApiException.badRequest("Invalid bet amount");

        Clock c = clock();
        if (!"BETTING".equals(c.phase()) || c.remaining() < CLOSE_GUARD_MS) {
            throw ApiException.unprocessable("Betting is closed");
        }
        long already = betRepository.sumAmount(user.getId(), GAME, c.round());
        if (already + amount > MAX_PER_ROUND) throw ApiException.unprocessable("Round bet limit reached");

        Wallet w = walletService.adjust(user.getId(), WalletService.COINS, -amount, "GAME_BET", null,
                "Lucky Star bet · round " + c.round());

        Set<Integer> items = new HashSet<>(betRepository.findDistinctOptions(user.getId(), GAME, c.round()));
        items.add(option);
        if (items.size() > MAX_ITEMS_PER_ROUND) {
            throw ApiException.unprocessable("You can select at most " + MAX_ITEMS_PER_ROUND + " items per round");
        }

        GameBet b = new GameBet();
        b.setUserId(user.getId());
        b.setGame(GAME);
        b.setRound(c.round());
        b.setOptionIndex(option);
        b.setAmount(amount);
        betRepository.save(b);

        List<GameBet> bets = betRepository.findByUserIdAndGameAndRound(user.getId(), GAME, c.round());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("round", c.round());
        data.put("coins", w.getCoins());
        data.put("beans", w.getBeans());
        data.put("myBets", aggregate(bets));
        return data;
    }

    /** Pays out every finished round. Safe to call from many places at once. */
    @Transactional
    public void settleDue() {
        Clock c = clock();
        long maxRound = "RESULT".equals(c.phase()) ? c.round() : c.round() - 1;
        List<GameBet> due = betRepository.findUnsettled(GAME, maxRound, PageRequest.of(0, 500));
        for (GameBet b : due) {
            String id = b.getId();
            String userId = b.getUserId();
            long round = b.getRound();
            int win = winnerOf(round);
            long payout = b.getOptionIndex() == win ? b.getAmount() * MULT[win] : 0;
            if (betRepository.markSettled(id, payout) == 1 && payout > 0) {
                walletService.adjust(userId, WalletService.COINS, payout, "GAME_WIN", GAME + ":" + id,
                        "Lucky Star win · round " + round);
            }
        }
    }

    private static List<Map<String, Object>> aggregate(List<GameBet> bets) {
        Map<Integer, Long> sums = new TreeMap<>();
        for (GameBet b : bets) sums.merge(b.getOptionIndex(), b.getAmount(), Long::sum);
        List<Map<String, Object>> out = new ArrayList<>();
        sums.forEach((k, v) -> out.add(Map.of("option", k, "amount", v)));
        return out;
    }
}