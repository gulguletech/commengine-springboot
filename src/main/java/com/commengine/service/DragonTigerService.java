package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.DragonTigerBet;
import com.commengine.entity.User;
import com.commengine.repository.DragonTigerBetRepository;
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
 * Dragon Tiger game. Uses the application's shared COINS wallet through WalletService.
 * The existing game rules, round timing, card generation and API response field names are preserved.
 * Round: BET 12s, REVEAL 4s, RESULT 4s. Cards are sent only after betting closes.
 */
@Service
public class DragonTigerService {
    static final long BET_MS = 12_000, REVEAL_MS = 4_000, RESULT_MS = 4_000, ROUND_MS = BET_MS + REVEAL_MS + RESULT_MS;
    static final long MAX_PER_ROUND = 50_000, UNIT = 100;

    private final DragonTigerBetRepository bets;
    private final WalletService walletService;
    private final UserRepository users;

    @Value("${GAME_SECRET:${JWT_SECRET:change_me}}")
    private String secret;

    public DragonTigerService(DragonTigerBetRepository bets, WalletService walletService, UserRepository users) {
        this.bets = bets;
        this.walletService = walletService;
        this.users = users;
    }

    /** {dragonRank, dragonSuit, tigerRank, tigerSuit}; rank 1 (A, lowest) to 13 (K). */
    int[] cards(long round) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal(("dragon-tiger:" + round).getBytes(StandardCharsets.UTF_8));
            int[] out = new int[4];
            for (int i = 0; i < 4; i++) {
                int v = ((h[i * 4] & 0x7f) << 24) | ((h[i * 4 + 1] & 0xff) << 16) | ((h[i * 4 + 2] & 0xff) << 8) | (h[i * 4 + 3] & 0xff);
                out[i] = i % 2 == 0 ? v % 13 + 1 : v % 4;
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compute result", e);
        }
    }

    private String winner(long round) {
        int[] c = cards(round);
        return c[0] > c[2] ? "dragon" : c[0] < c[2] ? "tiger" : "tie";
    }

    /** Total returned: dragon/tiger 2x, tie 9x. On a tie, dragon and tiger bets get half back. */
    private long payoutFor(DragonTigerBet b) {
        return switch (winner(b.getRound())) {
            case "dragon" -> b.getDragon() * 2;
            case "tiger" -> b.getTiger() * 2;
            default -> b.getTie() * 9 + (b.getDragon() + b.getTiger()) / 2;
        };
    }


    @Scheduled(fixedDelay = 1000, initialDelay = 7000)
    @Transactional
    public void settle() {
        long now = System.currentTimeMillis();
        long round = now / ROUND_MS;
        long due = now % ROUND_MS >= BET_MS + REVEAL_MS ? round : round - 1;
        for (DragonTigerBet b : bets.findUnsettled(due, PageRequest.of(0, 500))) {
            long pay = payoutFor(b);
            if (bets.markSettled(b.getId(), pay) == 1 && pay > 0) {
                walletService.adjust(
                        b.getUserId(),
                        WalletService.COINS,
                        pay,
                        "GAME_WIN",
                        "dragon-tiger:win:" + b.getId(),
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
        d.put("myBet", bets.findByUserIdAndRound(user.getId(), round).map(DragonTigerService::betMap).orElse(null));
        d.put("players", bets.countByRound(round));
        if (!"BETTING".equals(phase)) {
            d.put("cards", cards(round));
            d.put("winner", winner(round));
        }
        if ("RESULT".equals(phase)) {
            List<Map<String, Object>> top = new ArrayList<>();
            for (DragonTigerBet b : bets.findByRoundAndPayoutGreaterThanOrderByPayoutDesc(round, 0, PageRequest.of(0, 3))) {
                String name = users.findById(b.getUserId()).map(User::getName).orElse("Player");
                top.add(Map.of("name", name == null ? "Player" : name, "payout", b.getPayout()));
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
        if (!List.of("dragon", "tiger", "tie").contains(side)) throw ApiException.badRequest("Invalid side");
        long now = System.currentTimeMillis();
        long round = now / ROUND_MS;
        if (now % ROUND_MS > BET_MS - 500) throw ApiException.unprocessable("Betting is closed");
        long d = side.equals("dragon") ? amount : 0, t = side.equals("tiger") ? amount : 0, e = side.equals("tie") ? amount : 0;
        DragonTigerBet b = bets.findByUserIdAndRound(user.getId(), round).orElse(null);
        if (b != null && b.getDragon() + b.getTiger() + b.getTie() + amount > MAX_PER_ROUND) {
            throw ApiException.unprocessable("Round limit reached");
        }
        String id = b == null ? null : b.getId();
        // Each accepted bet request gets its own ledger reference. If anything later in this
        // transaction fails, Spring rolls back both the bet update and the wallet adjustment.
        walletService.adjust(
                user.getId(),
                WalletService.COINS,
                -amount,
                "GAME_BET",
                "dragon-tiger:bet:" + UUID.randomUUID(),
                "Dragon Tiger bet · round " + round
        );
        if (id == null) {
            b = new DragonTigerBet();
            b.setUserId(user.getId());
            b.setRound(round);
            b.setDragon(d);
            b.setTiger(t);
            b.setTie(e);
            bets.save(b);
        } else if (bets.add(id, d, t, e) != 1) {
            throw ApiException.unprocessable("Betting is closed");
        }
        return Map.of("chips", walletService.ensure(user.getId()).getCoins(),
                "myBet", betMap(bets.findByUserIdAndRound(user.getId(), round).orElseThrow()));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> history(User user) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (DragonTigerBet b : bets.findByUserIdAndSettledTrueOrderByRoundDesc(user.getId(), PageRequest.of(0, 30))) {
            Map<String, Object> m = betMap(b);
            m.put("round", b.getRound());
            m.put("winner", winner(b.getRound()));
            out.add(m);
        }
        return Map.of("rounds", out);
    }

    private static Map<String, Object> betMap(DragonTigerBet b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dragon", b.getDragon());
        m.put("tiger", b.getTiger());
        m.put("tie", b.getTie());
        m.put("payout", b.getPayout());
        return m;
    }
}
