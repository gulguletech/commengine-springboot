package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.Admin;
import com.commengine.entity.AudioRoom;
import com.commengine.entity.RoomStatus;
import com.commengine.entity.User;
import com.commengine.entity.VideoRoom;
import com.commengine.entity.Wallet;
import com.commengine.entity.WalletTransaction;
import com.commengine.repository.AudioRoomRepository;
import com.commengine.repository.UserRepository;
import com.commengine.repository.VideoRoomRepository;
import com.commengine.repository.WalletRepository;
import com.commengine.repository.WalletTransactionRepository;
import com.commengine.socket.AudioRoomLiveState;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import jakarta.persistence.criteria.Predicate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Everything the admin panel reads / does. Controllers stay thin and just call this. */
@Service
public class AdminPanelService {

    private static final long MAX_ADJUST = 100_000_000L;

    private final UserRepository users;
    private final WalletRepository wallets;
    private final WalletTransactionRepository txs;
    private final WalletService walletService;
    private final AudioRoomRepository audioRooms;
    private final VideoRoomRepository videoRooms;
    private final AudioRoomService audioRoomService;
    private final AudioRoomLiveState audioState;
    private final RoomPresenceService presence;

    public AdminPanelService(UserRepository users, WalletRepository wallets, WalletTransactionRepository txs,
                             WalletService walletService, AudioRoomRepository audioRooms, VideoRoomRepository videoRooms,
                             AudioRoomService audioRoomService, AudioRoomLiveState audioState, RoomPresenceService presence) {
        this.users = users;
        this.wallets = wallets;
        this.txs = txs;
        this.walletService = walletService;
        this.audioRooms = audioRooms;
        this.videoRooms = videoRooms;
        this.audioRoomService = audioRoomService;
        this.audioState = audioState;
        this.presence = presence;
    }

    // ------------------------------------------------------------------ dashboard

    @Transactional(readOnly = true)
    public Map<String, Object> dashboard() {
        Instant now = Instant.now();
        Instant since24h = now.minus(24, ChronoUnit.HOURS);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("totalUsers", users.count());
        m.put("onlineUsers", users.countOnline());
        m.put("bannedUsers", users.countByBannedTrue());
        m.put("newUsers24h", users.countByCreatedAtBetween(since24h, now));
        m.put("activeAudioRooms", audioRooms.countByStatusAndOnlineTrue(RoomStatus.ACTIVE));
        m.put("activeLiveRooms", videoRooms.countByStatus(RoomStatus.ACTIVE));
        m.put("coinsInCirculation", wallets.sumCoins());
        m.put("beansInCirculation", wallets.sumBeans());
        m.put("gifts24h", txs.countByTypeAndCreatedAtAfter("GIFT_SENT", since24h));
        m.put("giftCoins24h", txs.sumSpentSince("GIFT_SENT", since24h));

        // sign-ups per day for the last 7 days (UTC days), oldest first
        List<Map<String, Object>> signups = new ArrayList<>();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        for (int i = 6; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            Instant from = d.atStartOfDay().toInstant(ZoneOffset.UTC);
            Instant to = d.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).minusMillis(1);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", d.toString());
            row.put("count", users.countByCreatedAtBetween(from, to));
            signups.add(row);
        }
        m.put("signups7d", signups);
        return m;
    }

    // ------------------------------------------------------------------ users

    @Transactional(readOnly = true)
    public Map<String, Object> listUsers(String q, int page, int size) {
        int p = Math.max(0, page);
        int s = Math.min(Math.max(1, size), 50);
        Page<User> result = users.adminSearch(q == null ? "" : q.trim(), PageRequest.of(p, s, Sort.by(Sort.Direction.DESC, "createdAt")));

        Map<String, Wallet> walletByUser = wallets.findAllById(result.getContent().stream().map(User::getId).toList())
                .stream().collect(Collectors.toMap(Wallet::getUserId, Function.identity(), (a, b) -> a));

        List<Map<String, Object>> items = new ArrayList<>();
        for (User u : result.getContent()) {
            Map<String, Object> row = userRow(u);
            Wallet w = walletByUser.get(u.getId());
            row.put("coins", w == null ? 0 : w.getCoins());
            row.put("beans", w == null ? 0 : w.getBeans());
            items.add(row);
        }
        return page(items, result.getTotalElements(), p, s);
    }

    @Transactional // not read-only: getBalance creates the wallet if the user has none
    public Map<String, Object> userDetail(String id) {
        User u = findUser(id);
        Map<String, Object> m = userRow(u);
        m.put("bio", u.getBio());
        m.put("updatedAt", u.getUpdatedAt());
        m.put("bannedAt", u.getBannedAt());
        m.put("ghost", u.isGhost());
        m.put("banReason", u.getBanReason());
        m.put("wallet", walletService.getBalance(id));
        m.put("transactions", walletService.transactions(id, 25));
        return m;
    }

    @Transactional
    public Map<String, Object> adjustWallet(Admin admin, String userId, String currency, long amount, String note) {
        findUser(userId);
        String cur = currency == null ? "" : currency.trim().toUpperCase();
        if (!cur.equals(WalletService.COINS) && !cur.equals(WalletService.BEANS)) {
            throw ApiException.badRequest("currency must be COINS or BEANS");
        }
        if (amount == 0) throw ApiException.badRequest("amount can't be 0");
        if (Math.abs(amount) > MAX_ADJUST) throw ApiException.badRequest("amount is too large");

        String text = "Admin " + admin.getUsername() + (note == null || note.isBlank() ? "" : ": " + note.trim());
        if (text.length() > 190) text = text.substring(0, 190);
        Wallet w = walletService.adjust(userId, cur, amount, "ADMIN_ADJUST", null, text);
        return WalletService.toMap(w);
    }

    @Transactional
    public void setBanned(String userId, boolean banned, String reason) {
        User u = findUser(userId);
        u.setBanned(banned);
        u.setBannedAt(banned ? Instant.now() : null);
        String r = (reason == null || reason.isBlank()) ? null : reason.trim();
        u.setBanReason(banned && r != null ? (r.length() > 190 ? r.substring(0, 190) : r) : null);
        if (banned) u.setOnline(false);
        users.save(u);
        if (banned) presence.kickUser(userId); // out of every room + live connections dropped
    }

    @Transactional
    public void setGhost(String userId, boolean ghost) {
        User u = findUser(userId);
        u.setGhost(ghost);
        users.save(u);
        presence.kickUser(userId); // start clean: leave every room and reconnect
    }

    // ------------------------------------------------------------------ rooms

    @Transactional(readOnly = true)
    public Map<String, Object> listRooms() {
        List<Map<String, Object>> audio = new ArrayList<>();
        for (AudioRoom r : audioRooms.findAllForAdmin(RoomStatus.ACTIVE)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("title", r.getTitle());
            m.put("type", r.getType());
            m.put("online", r.isOnline());
            m.put("alwaysOnline", r.isAlwaysOnline());
            m.put("sortNumber", r.getSortNumber());
            m.put("label", r.getLabel());
            m.put("createdAt", r.getCreatedAt());
            m.put("host", brief(r.getHost()));
            Set<String> members = audioState.peekMembers(r.getId());
            m.put("members", members == null ? 0 : members.size());
            int seated = 0;
            for (var seat : audioState.getSeats(r.getId())) if (seat != null) seated++;
            m.put("seated", seated);
            audio.add(m);
        }
        List<Map<String, Object>> live = new ArrayList<>();
        for (VideoRoom r : videoRooms.findByStatusOrderByCreatedAtDesc(RoomStatus.ACTIVE)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("title", r.getTitle());
            m.put("createdAt", r.getCreatedAt());
            m.put("host", brief(r.getHost()));
            m.put("viewers", r.getViewerCount());
            live.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("audio", audio);
        out.put("live", live);
        return out;
    }

    /** Turns "stay online forever" on/off for a room. Turning it on also brings the room online right away. */
    @Transactional
    public void setAudioAlwaysOnline(String id, boolean enabled) {
        AudioRoom room = audioRooms.findById(id).orElseThrow(() -> ApiException.notFound("Room not found"));
        room.setAlwaysOnline(enabled);
        if (enabled) room.setOnline(true);
        audioRooms.save(room);
    }

    /** Sets the name shown on a room's card; blank clears it. */
    @Transactional
    public void setAudioLabel(String id, String label) {
        AudioRoom room = audioRooms.findById(id).orElseThrow(() -> ApiException.notFound("Room not found"));
        String v = label == null ? "" : label.trim();
        if (v.length() > 30) throw ApiException.badRequest("Name can be at most 30 characters");
        room.setLabel(v.isEmpty() ? null : v);
        audioRooms.save(room);
    }

    /** Highest sort number an admin can give a room. */
    public static final int MAX_SORT_NUMBER = 9999;

    /**
     * Sets where a room sits on Home: 1 = first, 2 = second, ... null clears it (the room is shuffled with the
     * others again). Two rooms may share a number; the newer one is then shown first.
     */
    @Transactional
    public Integer setAudioSortNumber(String id, Integer sortNumber) {
        if (sortNumber != null && (sortNumber < 1 || sortNumber > MAX_SORT_NUMBER)) {
            throw ApiException.badRequest("Sort number must be between 1 and " + MAX_SORT_NUMBER + ", or empty");
        }
        AudioRoom room = audioRooms.findById(id).orElseThrow(() -> ApiException.notFound("Room not found"));
        room.setSortNumber(sortNumber);
        audioRooms.save(room);
        return sortNumber;
    }

    @Transactional
    public void endAudioRoom(String id) {
        audioRoomService.adminEndRoom(id);
    }

    @Transactional
    public void endLiveRoom(String id) {
        VideoRoom room = videoRooms.findById(id).orElseThrow(() -> ApiException.notFound("Live room not found"));
        presence.endVideoRoom(room);
    }

    // ------------------------------------------------------------------ transactions

    /** Hard cap for one Excel export, so a huge date range can't exhaust memory. */
    private static final int EXPORT_MAX_ROWS = 50_000;
    private static final ZoneId ADMIN_ZONE = ZoneId.of("Asia/Kolkata");

    @Transactional(readOnly = true)
    public Map<String, Object> listTransactions(List<String> types, String userId, String from, String to, int page, int size) {
        int p = Math.max(0, page);
        int s = Math.min(Math.max(1, size), 100);
        PageRequest pr = PageRequest.of(p, s, Sort.by(Sort.Direction.DESC, "createdAt"));
        Page<WalletTransaction> result = txs.findAll(txSpec(types, userId, from, to), pr);
        return page(txRows(result.getContent()), result.getTotalElements(), p, s);
    }

    /** Every transaction that matches the filters (up to EXPORT_MAX_ROWS), newest first, for the Excel export. */
    @Transactional(readOnly = true)
    public Map<String, Object> exportTransactions(List<String> types, String from, String to) {
        Specification<WalletTransaction> spec = txSpec(types, null, from, to);
        long total = txs.count(spec);
        PageRequest pr = PageRequest.of(0, EXPORT_MAX_ROWS, Sort.by(Sort.Direction.DESC, "createdAt"));
        List<WalletTransaction> rows = txs.findAll(spec, pr).getContent();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("items", txRows(rows));
        m.put("total", total);
        m.put("truncated", total > rows.size());
        return m;
    }

    /** from/to are yyyy-MM-dd calendar days in India time; "to" is included (the whole day). */
    private Specification<WalletTransaction> txSpec(List<String> types, String userId, String from, String to) {
        Instant fromInstant = parseDay(from, false);
        Instant toExclusive = parseDay(to, true);
        if (fromInstant != null && toExclusive != null && !fromInstant.isBefore(toExclusive)) {
            throw ApiException.badRequest("The 'from' date must be on or before the 'to' date");
        }
        List<String> cleanTypes = types == null ? List.of() : types.stream()
                .filter(t -> t != null && !t.isBlank()).map(t -> t.trim().toUpperCase()).distinct().toList();
        return (root, query, cb) -> {
            List<Predicate> ps = new ArrayList<>();
            if (userId != null && !userId.isBlank()) ps.add(cb.equal(root.get("userId"), userId.trim()));
            if (!cleanTypes.isEmpty()) ps.add(root.get("type").in(cleanTypes));
            if (fromInstant != null) ps.add(cb.greaterThanOrEqualTo(root.get("createdAt"), fromInstant));
            if (toExclusive != null) ps.add(cb.lessThan(root.get("createdAt"), toExclusive));
            return cb.and(ps.toArray(new Predicate[0]));
        };
    }

    private static Instant parseDay(String day, boolean endOfDay) {
        if (day == null || day.isBlank()) return null;
        try {
            LocalDate d = LocalDate.parse(day.trim());
            return (endOfDay ? d.plusDays(1) : d).atStartOfDay(ADMIN_ZONE).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            throw ApiException.badRequest("Dates must look like 2026-11-14");
        }
    }

    private List<Map<String, Object>> txRows(List<WalletTransaction> content) {
        List<String> ids = content.stream().map(WalletTransaction::getUserId).distinct().toList();
        Map<String, User> byId = new HashMap<>();
        for (int i = 0; i < ids.size(); i += 1000) { // chunked: keeps the IN (...) list small
            for (User u : users.findAllById(ids.subList(i, Math.min(ids.size(), i + 1000)))) byId.put(u.getId(), u);
        }
        List<Map<String, Object>> items = new ArrayList<>(content.size());
        for (WalletTransaction t : content) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId());
            m.put("userId", t.getUserId());
            User u = byId.get(t.getUserId());
            m.put("userName", u == null ? "(deleted user)" : u.getName());
            m.put("userPublicId", u == null ? null : u.getPublicId());
            m.put("userPhone", u == null ? null : u.getPhone());
            m.put("currency", t.getCurrency());
            m.put("amount", t.getAmount());
            m.put("balanceAfter", t.getBalanceAfter());
            m.put("type", t.getType());
            m.put("note", t.getNote());
            m.put("createdAt", t.getCreatedAt());
            items.add(m);
        }
        return items;
    }

    // ------------------------------------------------------------------ helpers

    private User findUser(String id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("User not found"));
    }

    private static Map<String, Object> userRow(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.getId());
        m.put("publicId", u.getPublicId());
        m.put("name", u.getName());
        m.put("phone", u.getPhone());
        m.put("age", u.getAge());
        m.put("gender", u.getGender());
        m.put("language", u.languageList().isEmpty() ? null : String.join(", ", u.languageList()));
        m.put("avatarUrl", u.getAvatarUrl());
        m.put("isVerified", u.isVerified());
        m.put("isOnline", u.isOnline());
        m.put("banned", u.isBanned());
        m.put("createdAt", u.getCreatedAt());
        m.put("lastSeen", u.getLastSeen());
        return m;
    }

    private static Map<String, Object> brief(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (u == null) return m;
        m.put("id", u.getId());
        m.put("name", u.getName());
        m.put("avatarUrl", u.getAvatarUrl());
        return m;
    }

    private static Map<String, Object> page(List<Map<String, Object>> items, long total, int page, int size) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("items", items);
        m.put("total", total);
        m.put("page", page);
        m.put("size", size);
        m.put("pages", (int) Math.ceil(total / (double) size));
        return m;
    }
}
