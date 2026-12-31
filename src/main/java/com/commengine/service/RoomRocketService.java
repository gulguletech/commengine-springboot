package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.DtoMapper;
import com.commengine.entity.*;
import com.commengine.repository.*;
import com.commengine.socket.AudioRoomLiveState;
import com.corundumstudio.socketio.SocketIOServer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Room rockets. The room's gifts for the day (India time) fill five rockets one after another: each starts from zero once
 * the one before it is full. Each can be launched once a day by anyone in the room, and the top 5 gifters of that room today each get one random prize from that rocket.
 */
@Service
public class RoomRocketService {

    /** Coins each of rockets 1..5 needs on its own, counted from where the previous rocket filled up. */
    private static final long[] NEED = {250_000, 600_000, 1_500_000, 2_500_000, 5_000_000};
    private static final int WINNERS = 5;
    private static final int MAX_PRIZES_PER_ROCKET = 30;
    private static final long MAX_PRIZE_COINS = 1_000_000;
    private static final int MAX_ITEM_DAYS = 365;

    private final RoomRocketPrizeRepository prizes;
    private final RoomRocketLaunchRepository launches;
    private final GiftLogRepository logs;
    private final UserRepository users;
    private final AudioRoomRepository rooms;
    private final AudioRoomLiveState live;
    private final StoreService store;
    private final WalletService wallets;
    private final SocketIOServer server;
    private final ObjectMapper json = new ObjectMapper();

    public RoomRocketService(RoomRocketPrizeRepository prizes, RoomRocketLaunchRepository launches, GiftLogRepository logs,
                             UserRepository users, AudioRoomRepository rooms, AudioRoomLiveState live, StoreService store,
                             WalletService wallets, SocketIOServer server) {
        this.prizes = prizes;
        this.launches = launches;
        this.logs = logs;
        this.users = users;
        this.rooms = rooms;
        this.live = live;
        this.store = store;
        this.wallets = wallets;
        this.server = server;
    }

    private static LocalDate today() {
        return LocalDate.now(DailyRewardService.ZONE);
    }

    private static Instant midnight(LocalDate day) {
        return day.atStartOfDay(DailyRewardService.ZONE).toInstant();
    }

    /** How much of this rocket today's room total has filled: 0 until every earlier rocket is full. */
    private static long progress(long total, int level) {
        for (int i = 0; i < level - 1; i++) total -= NEED[i];
        return Math.max(0, Math.min(total, NEED[level - 1]));
    }

    // ------------------------------------------------------------------ app

    @Transactional(readOnly = true)
    public Map<String, Object> status(String roomId) {
        LocalDate day = today();
        long total = logs.roomTotalSince(roomId, midnight(day));
        Map<Integer, RoomRocketLaunch> done = new HashMap<>();
        for (RoomRocketLaunch l : launches.findByRoomIdAndDay(roomId, day)) done.put(l.getLevel(), l);

        List<Map<String, Object>> levels = new ArrayList<>();
        for (int level = 1; level <= NEED.length; level++) {
            RoomRocketLaunch l = done.get(level);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("level", level);
            m.put("need", NEED[level - 1]);
            m.put("progress", progress(total, level));
            m.put("unlocked", progress(total, level) >= NEED[level - 1]);
            m.put("launched", l != null);
            m.put("winners", l == null ? List.of() : read(l.getWinners()));
            m.put("prizes", prizes.findByLevelOrderByCreatedAtAsc(level).stream().map(this::view).filter(Objects::nonNull).toList());
            levels.add(m);
        }

        List<Map<String, Object>> top = new ArrayList<>();
        for (Winner w : topGifters(roomId, day)) {
            top.add(Map.of("user", DtoMapper.userBrief(w.user()), "coins", w.coins()));
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("total", total);
        res.put("levels", levels);
        res.put("top", top);
        return res;
    }

    @Transactional
    public Map<String, Object> launch(User me, String roomId, int level) {
        if (level < 1 || level > NEED.length) throw ApiException.badRequest("No such rocket");
        AudioRoom room = rooms.findById(roomId).orElse(null);
        if (room == null || room.getStatus() != RoomStatus.ACTIVE) throw ApiException.notFound("Room not found or ended");
        if (!live.getMembers(roomId).contains(me.getId())) throw ApiException.forbidden("Join the room to launch the rocket");

        LocalDate day = today();
        if (progress(logs.roomTotalSince(roomId, midnight(day)), level) < NEED[level - 1]) throw ApiException.badRequest("This rocket is still locked");

        // only prizes that can still be given (an item may have been removed since the admin added it)
        List<RoomRocketPrize> pool = new ArrayList<>(prizes.findByLevelOrderByCreatedAtAsc(level).stream().filter(p -> view(p) != null).toList());
        if (pool.isEmpty()) throw ApiException.badRequest("Prizes for this rocket are not set yet");
        List<Winner> winners = topGifters(roomId, day);
        if (winners.isEmpty()) throw ApiException.badRequest("No gifters in this room today");

        // claim the launch first: two people tapping together must not pay out twice
        RoomRocketLaunch launch = new RoomRocketLaunch();
        launch.setRoomId(roomId);
        launch.setDay(day);
        launch.setLevel(level);
        launch.setLaunchedBy(me.getId());
        try {
            launches.saveAndFlush(launch);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.badRequest("This rocket was already launched today");
        }

        Collections.shuffle(pool);
        List<Map<String, Object>> results = new ArrayList<>();
        int next = 0;
        for (Winner w : winners) {
            if (next == pool.size()) { // fewer prizes than winners: start over
                Collections.shuffle(pool);
                next = 0;
            }
            RoomRocketPrize p = pool.get(next++);
            give(w.user(), p, launch.getId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rank", results.size() + 1);
            m.put("userId", w.user().getId());
            m.put("name", w.user().getName());
            m.put("avatarUrl", w.user().getAvatarUrl());
            m.put("prize", view(p));
            results.add(m);
        }
        try {
            launch.setWinners(json.writeValueAsString(results));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        launches.save(launch);

        Map<String, Object> event = new LinkedHashMap<>();
        event.put("roomId", roomId);
        event.put("level", level);
        event.put("launchedBy", me.getName());
        event.put("winners", results);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                server.getRoomOperations("audio-room:" + roomId).sendEvent("rocket:launched", event);
            }
        });
        return event;
    }

    private record Winner(User user, long coins) {}

    private List<Winner> topGifters(String roomId, LocalDate day) {
        List<Winner> out = new ArrayList<>();
        // a few extra rows so that a banned account does not leave a winner's place empty
        for (Object[] r : logs.roomTopSenders(roomId, midnight(day), PageRequest.of(0, WINNERS + 10))) {
            User u = users.findById((String) r[0]).orElse(null);
            if (u == null || u.isBanned()) continue;
            out.add(new Winner(u, ((Number) r[1]).longValue()));
            if (out.size() == WINNERS) break;
        }
        return out;
    }

    private void give(User user, RoomRocketPrize p, String launchId) {
        if ("COINS".equals(p.getType())) {
            wallets.adjust(user.getId(), WalletService.COINS, p.getCoins(), "ROCKET_PRIZE", "rocket:" + launchId, "Room rocket prize");
        } else {
            store.grantReward(user.getId(), p.getItemId(), p.getItemDays());
        }
    }

    /** What the app / admin panel shows for a prize; null when its item can no longer be given. */
    private Map<String, Object> view(RoomRocketPrize p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", p.getId());
        m.put("type", p.getType());
        if ("COINS".equals(p.getType())) {
            m.put("coins", p.getCoins());
            m.put("name", p.getCoins() + " coins");
            return m;
        }
        Map<String, Object> item = store.describe(p.getItemId());
        if (item == null || !allowed(item)) return null;
        m.put("name", item.get("name"));
        m.put("days", p.getItemDays());
        m.put("imageUrl", item.get("thumbUrl") != null ? item.get("thumbUrl") : item.get("imageUrl"));
        return m;
    }

    private static boolean allowed(Map<String, Object> item) {
        return !Boolean.TRUE.equals(item.get("free")) && !Boolean.TRUE.equals(item.get("vipOnly"))
                && !Boolean.TRUE.equals(item.get("officialOnly"));
    }

    private List<Object> read(String winners) {
        if (winners == null) return List.of();
        try {
            return Arrays.asList(json.readValue(winners, Object[].class));
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    // ------------------------------------------------------------------ admin

    @Transactional(readOnly = true)
    public Map<String, Object> adminList() {
        List<Map<String, Object>> levels = new ArrayList<>();
        for (int level = 1; level <= NEED.length; level++) {
            List<Map<String, Object>> list = new ArrayList<>();
            for (RoomRocketPrize p : prizes.findByLevelOrderByCreatedAtAsc(level)) {
                Map<String, Object> v = view(p);
                // keep broken ones visible so the admin can remove them
                list.add(v != null ? v : Map.of("id", p.getId(), "type", "ITEM", "name", "Unavailable item (remove it)"));
            }
            levels.add(Map.of("level", level, "need", NEED[level - 1], "prizes", list));
        }
        return Map.of("levels", levels);
    }

    @Transactional
    public Map<String, Object> adminAdd(int level, String type, Long coins, String itemId, Integer itemDays) {
        if (level < 1 || level > NEED.length) throw ApiException.unprocessable("Rocket must be 1 to 5");
        if (prizes.findByLevelOrderByCreatedAtAsc(level).size() >= MAX_PRIZES_PER_ROCKET) {
            throw ApiException.unprocessable("A rocket can have at most " + MAX_PRIZES_PER_ROCKET + " prizes");
        }
        RoomRocketPrize p = new RoomRocketPrize();
        p.setLevel(level);
        p.setType(type);
        if ("COINS".equals(type)) {
            if (coins == null || coins < 1 || coins > MAX_PRIZE_COINS) throw ApiException.unprocessable("Coins must be 1 to " + MAX_PRIZE_COINS);
            p.setCoins(coins);
        } else if ("ITEM".equals(type)) {
            Map<String, Object> item = itemId == null ? null : store.describe(itemId);
            if (item == null) throw ApiException.unprocessable("Choose a store item");
            if (!allowed(item)) throw ApiException.unprocessable("Pick a paid item (not free, VIP or officials only)");
            if (itemDays == null || itemDays < 1 || itemDays > MAX_ITEM_DAYS) throw ApiException.unprocessable("Days must be 1 to " + MAX_ITEM_DAYS);
            p.setItemId(itemId);
            p.setItemDays(itemDays);
        } else {
            throw ApiException.unprocessable("Type must be COINS or ITEM");
        }
        prizes.save(p);
        return adminList();
    }

    @Transactional
    public Map<String, Object> adminDelete(String id) {
        prizes.deleteById(id);
        return adminList();
    }
}
