package com.commengine.service;

import com.commengine.entity.GameBet;
import com.commengine.repository.GameBetRepository;
import com.commengine.repository.RocketBetRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/** One user's game history, one row per game round (game_bets + rocket_bets). */
@Service
public class GameRoundService {

    private static final String ROWS = "(select game, round, amount, payout, settled, created_at from game_bets where user_id = :uid"
            + " union all select 'rocket', round, amount, payout, settled, created_at from rocket_bets where user_id = :uid) t"
            + " where (:game = '' or game = :game)";

    @PersistenceContext
    private EntityManager em;

    private final GameBetRepository bets;
    private final RocketBetRepository rocketBets;

    public GameRoundService(GameBetRepository bets, RocketBetRepository rocketBets) {
        this.bets = bets;
        this.rocketBets = rocketBets;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> rounds(String userId, String game, int page, int size) {
        int p = Math.max(0, page);
        int s = Math.min(Math.max(1, size), 50);
        String g = game == null ? "" : game.trim();

        List<?> found = query("select game, round, sum(amount), sum(payout), min(case when settled then 1 else 0 end), max(created_at) from "
                + ROWS + " group by game, round order by max(created_at) desc", userId, g)
                .setFirstResult(p * s).setMaxResults(s).getResultList();

        List<Map<String, Object>> items = new ArrayList<>();
        for (Object o : found) {
            Object[] r = (Object[]) o;
            String name = (String) r[0];
            long round = num(r[1]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("game", name);
            m.put("round", round);
            m.put("bet", num(r[2]));
            m.put("won", num(r[3]));
            m.put("settled", num(r[4]) == 1);
            m.put("at", instant(r[5]));
            m.put("picks", picks(userId, name, round));
            m.put("cashoutX100", RocketService.GAME.equals(name)
                    ? rocketBets.findByUserIdAndRound(userId, round).map(b -> b.getCashoutX100()).orElse(null) : null);
            items.add(m);
        }

        long total = num(query("select count(*) from (select game, round from " + ROWS + " group by game, round) x", userId, g).getSingleResult());
        Object[] sums = (Object[]) query("select coalesce(sum(amount), 0), coalesce(sum(payout), 0) from " + ROWS, userId, g).getSingleResult();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("total", total);
        out.put("page", p);
        out.put("size", s);
        out.put("pages", (int) Math.ceil(total / (double) s));
        out.put("totalBet", num(sums[0]));
        out.put("totalWon", num(sums[1]));
        return out;
    }

    /** What was bet on in the round: option (0-based) and coins. Rocket has no options. */
    private List<Map<String, Object>> picks(String userId, String game, long round) {
        Map<Integer, Long> sums = new TreeMap<>();
        for (GameBet b : bets.findByUserIdAndGameAndRound(userId, game, round)) sums.merge(b.getOptionIndex(), b.getAmount(), Long::sum);
        return sums.entrySet().stream().map(e -> Map.<String, Object>of("option", e.getKey(), "amount", e.getValue())).toList();
    }

    private Query query(String sql, String userId, String game) {
        return em.createNativeQuery(sql).setParameter("uid", userId).setParameter("game", game);
    }

    private static long num(Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }

    private static Instant instant(Object o) {
        if (o instanceof Instant i) return i;
        if (o instanceof OffsetDateTime d) return d.toInstant();
        if (o instanceof LocalDateTime d) return d.toInstant(ZoneOffset.UTC);
        return o instanceof Timestamp t ? t.toInstant() : null;
    }
}
