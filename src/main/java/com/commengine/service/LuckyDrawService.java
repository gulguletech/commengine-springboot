package com.commengine.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stateless, clock-driven lucky draw. The round comes from the server clock and the winner from
 * HMAC-SHA256(secret, "lucky-draw:" + round), so everyone sees the same result.
 * Cycle: 24s BETTING -> 11s DRAW -> 5s RESULT -> next round (40s in total).
 */
@Service
public class LuckyDrawService {

    public static final long BETTING_MS = 24_000; // was 30s: 6s moved to the draw so the spin builds suspense (the cycle stays 40s, so round numbers do not change)
    public static final long DRAW_MS = 11_000; // the spin: starts fast and slows down until it stops on the winner (was 5s)
    public static final long RESULT_MS = 5_000;
    public static final long CYCLE_MS = BETTING_MS + DRAW_MS + RESULT_MS;
    public static final int OPTIONS = 6;
    private static final int HISTORY = 8;

    @Value("${GAME_SECRET:${JWT_SECRET:change_me}}")
    private String secret;

    /** Result of a round, from HMAC only. */
    public int winnerOf(long round) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal(("lucky-draw:" + round).getBytes(StandardCharsets.UTF_8));
            return (int) Math.floorMod(ByteBuffer.wrap(h).getLong(), (long) OPTIONS);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compute result", e);
        }
    }

    public Map<String, Object> state() {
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

        List<Integer> history = new ArrayList<>();
        for (int i = 1; i <= HISTORY; i++) history.add(winnerOf(round - i));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("round", round);
        data.put("phase", phase);
        data.put("phaseRemainingMs", remaining);
        data.put("serverTime", now);
        // Never reveal the winner while bets are open.
        data.put("winner", "BETTING".equals(phase) ? null : winnerOf(round));
        data.put("history", history);
        data.put("bettingMs", BETTING_MS);
        data.put("drawMs", DRAW_MS);
        data.put("resultMs", RESULT_MS);
        data.put("cycleMs", CYCLE_MS);
        data.put("options", OPTIONS);
        return data;
    }
}
