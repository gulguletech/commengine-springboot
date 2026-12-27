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
 * Every round is decided only by HMAC-SHA256(secret, game + ":" + round).
 * Bets, pool size and player count never affect the result.
 */
@Service
public class DragonTigerService {
    static final long BET_MS = 12_000, REVEAL_MS = 4_000, RESULT_MS = 4_000, ROUND_MS = BET_MS + REVEAL_MS + RESULT_MS;
    static final long MAX_PER_ROUND = 500_000, UNIT = 1_000;
    static final String GAME = "dragon-tiger";
    /** game_bets.option_index is the position in this list. */
    static final List<String> SIDES = List.of("dragon", "tiger", "tie");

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

    /** Cards for a round ({dragonRank, dragonSuit, tigerRank, tigerSuit}), dealt by HMAC only. */
    int[] cards(long round) {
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

    private String winner(long round) {
        int[] c = cards(round);
        return c[0] > c[2] ? "dragon" : c[0] < c[2] ? "tiger" : "tie";
    }

    /** Total returned: dragon/tiger 2x, tie 8x. A tie result pays only tie bets; dragon and tiger bets lose. */
    private long payoutFor(GameBet b, String winner) {
        String side = SIDES.get(b.getOptionIndex());
        if (side.equals(winner)) return b.getAmount() * ("tie".equals(winner) ? 8 : 2);
        return 0;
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