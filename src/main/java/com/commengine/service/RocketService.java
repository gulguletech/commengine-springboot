package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.RocketBet;
import com.commengine.entity.User;
import com.commengine.entity.Wallet;
import com.commengine.repository.RocketBetRepository;
import com.commengine.repository.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/**
 * Rocket (crash game). Every round: players buy fuel (bet) -> the rocket lifts off and the
 * multiplier grows -> it explodes at a secret crash point. Whoever escapes before the explosion
 * is paid  fuel x multiplier. Escape manually, or set an auto-escape multiplier.
 *
 * Round length is NOT fixed (low crash points end fast), so the timeline is computed from the
 * crash points themselves: every round = BETTING + LIFT + flight(crash) + RESULT.
 *
 * Security: the crash point comes from a secret HMAC and is NEVER sent to clients before the
 * rocket has exploded (the end of the flight is not sent either). The multiplier at any moment
 * is a pure function of time, so the server can validate every escape by itself.
 * Bets are debited immediately, payouts are done by the server (settler), never by the client.
 */
@Service
public class RocketService {

    public static final String GAME = "rocket";

    public static final long BETTING_MS = 10_000;
    public static final long LIFT_MS = 1_200;       // engine ignition at 1.00x, before the multiplier starts to grow
    public static final long RESULT_MS = 5_000;
    /** Round numbers count from here so they stay small. */
    public static final long EPOCH_MS = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();

    /** multiplier(t) = e^(GROWTH * t), t in seconds after lift-off. 2x @ 3.9s, 5x @ 8.9s, 10x @ 12.8s, 50x @ 21.7s */
    public static final double GROWTH = 0.18;
    /** Return-to-player used by every round before ROCKET_RTP_FROM_ROUND: P(crash >= x) = 0.97 / x. Never change this. */
    private static final double LEGACY_RTP = 0.97;
    public static final int MIN_CRASH_X100 = 100;
    public static final int MAX_CRASH_X100 = 5000;           // 50x cap
    public static final int MIN_ESCAPE_X100 = 101;           // 1.01x: nobody can escape at 1.00x for free

    public static final long UNIT = 1_000;                   // bets are multiples of this
    public static final long[] CHIPS = {1_000, 5_000, 10_000, 50_000};
    /** Safe limits for the rocket's exposure (the old cap was 50,000,000 per player per round). Env: ROCKET_MAX_BET */
    private static final long DEFAULT_MAX_PER_ROUND = 5_000_000;
    private static final long CLOSE_GUARD_MS = 500;
    private static final int HISTORY = 12;
    private static final int PAGE = 500;

    private final RocketBetRepository betRepository;
    private final WalletService walletService;
    private final UserRepository userRepository;

    @Value("${GAME_SECRET:${JWT_SECRET:change_me}}")
    private String secret;

    /**
     * House edge control. P(crash >= x) = RTP / x, so a player who always escapes at the same multiplier gets back
     * RTP (minus a little more because the crash point is floored). 0.95 = 5% house edge.
     * The new RTP only applies to rounds >= ROCKET_RTP_FROM_ROUND, so rounds that are already scheduled, unsettled
     * or shown in history keep their old crash point and the round timeline does not shift.
     * Deploy: read "round" from the rocket state API, set ROCKET_RTP_FROM_ROUND = that round + 100, ROCKET_RTP = 0.95.
     */
    @Value("${ROCKET_RTP:0.97}")
    private double rtp = LEGACY_RTP;

    @Value("${ROCKET_RTP_FROM_ROUND:9223372036854775807}")
    private long rtpFromRound = Long.MAX_VALUE;

    /** Max total fuel one player can put into one round. */
    @Value("${ROCKET_MAX_BET:5000000}")
    private long maxPerRound = DEFAULT_MAX_PER_ROUND;

    /** Max payout of one bet (0 = no cap). If you set it, tell players in the game rules. */
    @Value("${ROCKET_MAX_PAYOUT:0}")
    private long maxPayout = 0;

    public RocketService(RocketBetRepository betRepository, WalletService walletService, UserRepository userRepository) {
        this.betRepository = betRepository;
        this.walletService = walletService;
        this.userRepository = userRepository;
    }

    // ---- crash point ---------------------------------------------------------------------------

    private final ThreadLocal<Mac> macs = new ThreadLocal<>();

    private Mac mac() throws Exception {
        Mac m = macs.get();
        if (m == null) {
            m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            macs.set(m);
        }
        return m;
    }

    /** Crash multiplier x100 of a round (100 = instant crash, 5000 = 50x cap). */
    public int crashOf(long round) {
        try {
            byte[] h = mac().doFinal((GAME + ":" + round).getBytes(StandardCharsets.UTF_8));
            long v = 0;
            for (int i = 0; i < 8; i++) v = (v << 8) | (h[i] & 0xffL);
            double u = (v >>> 11) / (double) (1L << 53);               // uniform in [0, 1)
            double factor = round >= rtpFromRound ? Math.max(0.80, Math.min(0.99, rtp)) : LEGACY_RTP;
            double crash = factor / (1.0 - u);
            long x100 = (long) Math.floor(crash * 100.0);
            return (int) Math.max(MIN_CRASH_X100, Math.min(MAX_CRASH_X100, x100));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot compute result", e);
        }
    }

    /** Milliseconds after lift-off at which the multiplier reaches crash/100 (0 for an instant crash). */
    static long flightMs(int crashX100) {
        if (crashX100 <= MIN_CRASH_X100) return 0;
        return (long) Math.ceil(1000.0 * Math.log(crashX100 / 100.0) / GROWTH);
    }

    /** Multiplier x100 reached `afterLiftMs` after lift-off, always strictly below the crash point. */
    static int mx100At(long afterLiftMs, int crashX100) {
        if (afterLiftMs <= 0) return 100;
        int m = (int) Math.floor(100.0 * Math.exp(GROWTH * afterLiftMs / 1000.0));
        return Math.max(100, Math.min(m, crashX100 - 1));
    }

    // ---- timeline ------------------------------------------------------------------------------

    private record Slot(long round, long start, long length) {}

    private record Clock(long now, long round, long start, long flightStart, long liftOff, long crashTime, long end,
                         int crash, String phase) {}

    private static final int CP_STEP = 256;
    private final List<Long> checkpoints = new ArrayList<>(List.of(EPOCH_MS));   // start time of round i * CP_STEP
    private volatile Slot cur;

    private Slot slot(long round, long start) {
        long len = BETTING_MS + LIFT_MS + flightMs(crashOf(round)) + RESULT_MS;
        return new Slot(round, start, len);
    }

    private synchronized Slot locate(long now) {
        while (checkpoints.get(checkpoints.size() - 1) <= now) {
            int idx = checkpoints.size() - 1;
            long start = checkpoints.get(idx);
            long round = (long) idx * CP_STEP;
            for (int i = 0; i < CP_STEP; i++) start += slot(round + i, start).length();
            checkpoints.add(start);
        }
        int lo = 0, hi = checkpoints.size() - 1;                 // last checkpoint <= now
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (checkpoints.get(mid) <= now) lo = mid; else hi = mid - 1;
        }
        long round = (long) lo * CP_STEP;
        long start = checkpoints.get(lo);
        while (true) {
            Slot s = slot(round, start);
            if (now < start + s.length()) return s;
            start += s.length();
            round++;
        }
    }

    private Slot slotAt(long now) {
        Slot s = cur;
        if (s != null && now >= s.start() && now < s.start() + s.length()) return s;
        if (s != null && now >= s.start()) {
            Slot n = s;
            for (int i = 0; i < 4 && now >= n.start() + n.length(); i++) n = slot(n.round() + 1, n.start() + n.length());
            if (now < n.start() + n.length()) {
                cur = n;
                return n;
            }
        }
        Slot f = locate(now);
        cur = f;
        return f;
    }

    /** Overridable clock (tests). */
    protected long nowMs() {
        return System.currentTimeMillis();
    }

    private Clock clock() {
        long now = nowMs();
        Slot s = slotAt(now);
        int crash = crashOf(s.round());
        long flightStart = s.start() + BETTING_MS;
        long liftOff = flightStart + LIFT_MS;
        long crashTime = liftOff + flightMs(crash);
        long end = crashTime + RESULT_MS;
        String phase = now < flightStart ? "BETTING" : now < crashTime ? "FLIGHT" : "RESULT";
        return new Clock(now, s.round(), s.start(), flightStart, liftOff, crashTime, end, crash, phase);
    }

    // ---- API -----------------------------------------------------------------------------------

    @Transactional
    public Map<String, Object> state(User user) {
        Clock c = clock();
        if ("RESULT".equals(c.phase())) settleDue();

        RocketBet bet = betRepository.findByUserIdAndRound(user.getId(), c.round()).orElse(null);
        if (bet != null && "FLIGHT".equals(c.phase()) && !bet.isSettled() && bet.getAutoEscapeX100() != null) {
            int mx = mx100At(c.now() - c.liftOff(), c.crash());
            if (bet.getAutoEscapeX100() <= mx) {
                payEscape(bet, bet.getAutoEscapeX100());
                bet = betRepository.findByUserIdAndRound(user.getId(), c.round()).orElse(null);
            }
        }
        Wallet wallet = walletService.ensure(user.getId());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("round", c.round());
        data.put("phase", c.phase());
        data.put("serverTime", c.now());
        data.put("roundStartMs", c.start());
        data.put("flightStartMs", c.flightStart());
        data.put("liftMs", LIFT_MS);
        data.put("bettingMs", BETTING_MS);
        data.put("resultMs", RESULT_MS);
        data.put("growth", GROWTH);
        data.put("minEscapeX100", MIN_ESCAPE_X100);
        data.put("maxEscapeX100", MAX_CRASH_X100);
        data.put("unit", UNIT);
        data.put("chips", Arrays.stream(CHIPS).boxed().toList());
        data.put("maxPerRound", maxPerRound);
        data.put("coins", wallet.getCoins());
        data.put("beans", wallet.getBeans());
        data.put("myBet", bet == null ? null : betMap(bet));

        List<Object[]> totals = betRepository.roundTotals(c.round());
        Map<String, Object> players = new LinkedHashMap<>();
        players.put("count", totals.isEmpty() ? 0 : ((Number) totals.get(0)[0]).longValue());
        players.put("totalBet", totals.isEmpty() ? 0 : ((Number) totals.get(0)[1]).longValue());
        data.put("players", players);

        if (!"BETTING".equals(c.phase())) {
            List<Map<String, Object>> feed = new ArrayList<>();
            for (RocketBet e : betRepository.latestEscapes(c.round(), PageRequest.of(0, 6))) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", e.getUserId());      // replaced with a masked name below
                m.put("cashoutX100", e.getCashoutX100());
                m.put("payout", e.getPayout());
                feed.add(m);
            }
            data.put("feed", maskFeed(feed));
        }

        if ("RESULT".equals(c.phase())) {
            data.put("crashX100", c.crash());
            data.put("crashTimeMs", c.crashTime());
            data.put("nextRoundAtMs", c.end());
            data.put("top", withProfiles(betRepository.roundTop(c.round(), PageRequest.of(0, 3))));
        }

        int start = "RESULT".equals(c.phase()) ? 0 : 1;
        List<Integer> history = new ArrayList<>();
        for (int i = start; i < start + HISTORY; i++) {
            if (c.round() - i >= 0) history.add(crashOf(c.round() - i));
        }
        data.put("history", history);
        return data;
    }

    /** Fuel up. One bet per round; tapping again before lift-off adds more fuel. */
    @Transactional
    public Map<String, Object> placeBet(User user, long amount, Integer autoEscapeX100) {
        if (amount < UNIT || amount % UNIT != 0) throw ApiException.badRequest("Invalid fuel amount");
        if (amount > maxPerRound) throw ApiException.unprocessable("Round bet limit reached");
        if (autoEscapeX100 != null && (autoEscapeX100 < MIN_ESCAPE_X100 || autoEscapeX100 > MAX_CRASH_X100)) {
            throw ApiException.badRequest("Auto escape must be between 1.01x and 50x");
        }

        Clock c = clock();
        if (!"BETTING".equals(c.phase()) || c.flightStart() - c.now() < CLOSE_GUARD_MS) {
            throw ApiException.unprocessable("Betting is closed");
        }
        RocketBet existing = betRepository.findByUserIdAndRound(user.getId(), c.round()).orElse(null);
        if (existing != null && existing.getAmount() + amount > maxPerRound) {
            throw ApiException.unprocessable("Round bet limit reached");
        }

        // Debit first (throws "Insufficient coins" and rolls everything back if the balance is too low)
        Wallet w = walletService.adjust(user.getId(), WalletService.COINS, -amount, "GAME_BET", null,
                "Rocket fuel · round " + c.round());

        if (existing == null) {
            RocketBet b = new RocketBet();
            b.setUserId(user.getId());
            b.setRound(c.round());
            b.setAmount(amount);
            b.setAutoEscapeX100(autoEscapeX100);
            betRepository.save(b);
        } else if (betRepository.addFuel(existing.getId(), amount, autoEscapeX100) != 1) {
            throw ApiException.unprocessable("Betting is closed");
        }

        RocketBet bet = betRepository.findByUserIdAndRound(user.getId(), c.round()).orElseThrow();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("round", c.round());
        data.put("coins", w.getCoins());
        data.put("beans", w.getBeans());
        data.put("myBet", betMap(bet));
        return data;
    }

    /** Escape now. The server decides the multiplier from its own clock. */
    @Transactional
    public Map<String, Object> escape(User user) {
        Clock c = clock();
        if (!"FLIGHT".equals(c.phase())) {
            throw ApiException.unprocessable("RESULT".equals(c.phase()) ? "The rocket already exploded" : "The rocket has not launched yet");
        }
        RocketBet bet = betRepository.findByUserIdAndRound(user.getId(), c.round())
                .orElseThrow(() -> ApiException.unprocessable("You have no fuel in this round"));
        if (bet.isSettled()) throw ApiException.unprocessable("You already escaped");

        int mx = mx100At(c.now() - c.liftOff(), c.crash());
        if (mx < MIN_ESCAPE_X100) throw ApiException.unprocessable("Too early");
        if (!payEscape(bet, mx)) throw ApiException.unprocessable("You already escaped");

        Wallet w = walletService.ensure(user.getId());
        RocketBet done = betRepository.findByUserIdAndRound(user.getId(), c.round()).orElseThrow();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("round", c.round());
        data.put("cashoutX100", done.getCashoutX100());
        data.put("payout", done.getPayout());
        data.put("coins", w.getCoins());
        data.put("beans", w.getBeans());
        data.put("myBet", betMap(done));
        return data;
    }

    /** The player's own finished rounds, newest first. Shown only inside the game. */
    @Transactional(readOnly = true)
    public Map<String, Object> history(User user, int limit) {
        int size = Math.max(1, Math.min(limit, 50));
        List<Map<String, Object>> out = new ArrayList<>();
        for (RocketBet b : betRepository.findByUserIdAndSettledTrueOrderByRoundDesc(user.getId(), PageRequest.of(0, size))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("round", b.getRound());
            m.put("time", b.getCreatedAt().toString());
            m.put("crashX100", crashOf(b.getRound()));
            m.put("amount", b.getAmount());
            m.put("cashoutX100", b.getCashoutX100());
            m.put("payout", b.getPayout());
            out.add(m);
        }
        return Map.of("rounds", out);
    }

    /** Crash points of the latest finished rounds (newest first) for the "explosion point" screen. */
    public Map<String, Object> crashes(int count) {
        int n = Math.max(1, Math.min(count, 100));
        Clock c = clock();
        long last = "RESULT".equals(c.phase()) ? c.round() : c.round() - 1;
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (last - i >= 0) list.add(crashOf(last - i));
        }
        return Map.of("crashes", list, "lastRound", last);
    }

    /** Pays every finished round and every auto-escape that is due. Safe to call from many places at once. */
    @Transactional
    public void settleDue() {
        Clock c = clock();

        if ("FLIGHT".equals(c.phase())) {
            int mx = mx100At(c.now() - c.liftOff(), c.crash());
            if (mx >= MIN_ESCAPE_X100) {
                for (RocketBet b : betRepository.findAutoDue(c.round(), mx, PageRequest.of(0, PAGE))) {
                    payEscape(b, b.getAutoEscapeX100());
                }
            }
        }

        long maxRound = "RESULT".equals(c.phase()) ? c.round() : c.round() - 1;
        for (RocketBet b : betRepository.findUnsettled(maxRound, PageRequest.of(0, PAGE))) {
            int crash = crashOf(b.getRound());
            Integer auto = b.getAutoEscapeX100();
            if (auto != null && auto < crash) {
                payEscape(b, auto);                                   // escaped automatically before the explosion
            } else {
                betRepository.markSettled(b.getId(), null, 0, Instant.now());   // lost
            }
        }
    }

    // ---- helpers -------------------------------------------------------------------------------

    /** Closes the bet as an escape at mx/100 and pays it. Only the first caller wins. */
    private boolean payEscape(RocketBet b, int mx100) {
        long payout = b.getAmount() * mx100 / 100;
        if (maxPayout > 0) payout = Math.min(payout, maxPayout);
        if (betRepository.markSettled(b.getId(), mx100, payout, Instant.now()) != 1) return false;
        if (payout > 0) {
            walletService.adjust(b.getUserId(), WalletService.COINS, payout, "GAME_WIN", GAME + ":" + b.getId(),
                    "Rocket win · round " + b.getRound());
        }
        return true;
    }

    private static Map<String, Object> betMap(RocketBet b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("amount", b.getAmount());
        m.put("autoEscapeX100", b.getAutoEscapeX100());
        m.put("cashoutX100", b.getCashoutX100());
        m.put("payout", b.getPayout());
        m.put("settled", b.isSettled());
        return m;
    }

    /** feed rows come with the user id in "name"; swap it for a masked display name + avatar. */
    private List<Map<String, Object>> maskFeed(List<Map<String, Object>> rows) {
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> r : rows) ids.add((String) r.get("name"));
        Map<String, User> users = new HashMap<>();
        if (!ids.isEmpty()) userRepository.findAllById(ids).forEach(u -> users.put(u.getId(), u));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            User u = users.get((String) r.get("name"));
            String n = u == null || u.getName() == null || u.getName().isBlank() ? "Player" : u.getName().trim();
            int keep = Math.max(1, Math.min(5, n.length() - 1));
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("name", n.substring(0, Math.min(keep, n.length())) + "**");
            m.put("avatarUrl", u == null ? null : u.getAvatarUrl());
            out.add(m);
        }
        return out;
    }

    private List<Map<String, Object>> withProfiles(List<Object[]> rows) {
        List<String> ids = new ArrayList<>();
        for (Object[] r : rows) ids.add((String) r[0]);
        Map<String, User> users = new HashMap<>();
        if (!ids.isEmpty()) userRepository.findAllById(ids).forEach(u -> users.put(u.getId(), u));
        List<Map<String, Object>> out = new ArrayList<>();
        int rank = 1;
        for (Object[] r : rows) {
            User u = users.get((String) r[0]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rank", rank++);
            m.put("userId", r[0]);
            m.put("name", u == null ? "Player" : u.getName());
            m.put("avatarUrl", u == null ? null : u.getAvatarUrl());
            m.put("amount", ((Number) r[1]).longValue());
            m.put("payout", ((Number) r[2]).longValue());
            m.put("cashoutX100", r[3] == null ? null : ((Number) r[3]).intValue());
            out.add(m);
        }
        return out;
    }
}
