package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.DtoMapper;
import com.commengine.entity.RoomStatus;
import com.commengine.entity.User;
import com.commengine.entity.VideoRoom;
import com.commengine.repository.UserRepository;
import com.commengine.repository.VideoRoomRepository;
import com.commengine.repository.VideoRoomViewerRepository;
import com.commengine.socket.VideoMicState;
import com.commengine.util.AgoraUidUtil;
import com.corundumstudio.socketio.SocketIOServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PK battles in LIVE VIDEO rooms (audio rooms have their own PkService).
 *
 * Two modes, both 1v1 with a 2-person screen:
 *  - CROSS : the host of one live challenges the host of ANOTHER live. Red = challenger, Blue = opponent.
 *            Score of a side = coin value of every gift sent inside its live while the battle runs (gifts to yourself
 *            don't count), the same rule as the audio room battle.
 *  - GUEST : the host invites someone watching his own live. The guest goes on the mic and the two fight inside the
 *            same live. Score = coin value of the gifts each of them RECEIVES.
 *
 * Flow: host sends a challenge / invite -> the other side gets a popup (30 s) -> accept starts the battle,
 * `vpk:started` goes to every viewer of the live(s) -> gifts raise the score (`vpk:update`) -> when the time is up
 * (VideoPkSettler, every second) `vpk:ended` carries the result. Ties and 0-0 are a draw. "Turn off" cancels it.
 *
 * All state is in memory on purpose, like VideoMicState: a battle only makes sense while the streams are running, so
 * nothing needs cleaning up after a restart (a restart just ends the battle).
 *
 * Video: in a CROSS battle every viewer of both lives (and both hosts) also joins the OTHER live's Agora channel as a
 * silent audience member (see rtcFor) and shows its host in the right-hand tile. No media relay needed.
 */
@Service
@Transactional(readOnly = true)
public class VideoPkService {

    private static final Logger log = LoggerFactory.getLogger(VideoPkService.class);

    public static final Set<Integer> MINUTES = Set.of(3, 5, 10, 15, 20, 30, 60);
    public static final String CROSS = "CROSS";
    public static final String GUEST = "GUEST";
    private static final long TTL_MS = 30_000;
    private static final int SHOW = 40;

    /** userA/roomA = Red side (the host who started it); userB = the other host (CROSS) or the guest (GUEST). */
    private static final class Battle {
        final String id = UUID.randomUUID().toString();
        final String mode;
        final String roomA;
        final String roomB; // same as roomA for GUEST
        final String userA;
        final String userB;
        final int durationSeconds;
        final long startedAt = System.currentTimeMillis();
        final long endsAt;
        long scoreA = 0;
        long scoreB = 0;

        Battle(String mode, String roomA, String roomB, String userA, String userB, int minutes) {
            this.mode = mode;
            this.roomA = roomA;
            this.roomB = roomB;
            this.userA = userA;
            this.userB = userB;
            this.durationSeconds = minutes * 60;
            this.endsAt = startedAt + durationSeconds * 1000L;
        }
    }

    private record Pending(String id, String mode, String fromRoomId, String toRoomId, String fromUserId, String toUserId,
                           int minutes, long expiresAt) {}

    private final Object lock = new Object();
    private final Map<String, Battle> battles = new ConcurrentHashMap<>();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    private final VideoRoomRepository rooms;
    private final VideoRoomViewerRepository viewers;
    private final UserRepository users;
    private final AgoraService agora;
    private final VideoMicState micState;
    private final SocketIOServer server;

    public VideoPkService(VideoRoomRepository rooms, VideoRoomViewerRepository viewers, UserRepository users,
                          AgoraService agora, VideoMicState micState, SocketIOServer server) {
        this.rooms = rooms;
        this.viewers = viewers;
        this.users = users;
        this.agora = agora;
        this.micState = micState;
        this.server = server;
    }

    // ------------------------------------------------------------------ helpers

    private static String channel(String roomId) {
        return "video-room:" + roomId;
    }

    private void toUser(String userId, String event, Object payload) {
        server.getRoomOperations("user:" + userId).sendEvent(event, payload);
    }

    private boolean online(String userId) {
        return !server.getRoomOperations("user:" + userId).getClients().isEmpty();
    }

    private void purge() {
        long now = System.currentTimeMillis();
        pending.values().removeIf(p -> p.expiresAt() <= now);
    }

    private VideoRoom activeRoom(String roomId) {
        VideoRoom room = rooms.findById(roomId).orElseThrow(() -> ApiException.notFound("Live not found"));
        if (room.getStatus() != RoomStatus.ACTIVE) throw ApiException.notFound("Live not found or ended");
        return room;
    }

    private VideoRoom hostRoom(String roomId, User caller) {
        VideoRoom room = activeRoom(roomId);
        if (!room.getHost().getId().equals(caller.getId())) throw ApiException.forbidden("Only the host can start a PK");
        return room;
    }

    private boolean isInRoom(String roomId, String userId) {
        return viewers.findByRoomIdAndUserId(roomId, userId).filter(v -> v.getLeftAt() == null).isPresent();
    }

    private Battle forRoom(String roomId) {
        for (Battle b : battles.values()) {
            if (b.roomA.equals(roomId) || b.roomB.equals(roomId)) return b;
        }
        return null;
    }

    private static void checkMinutes(Integer minutes) {
        if (minutes == null || !MINUTES.contains(minutes)) throw ApiException.badRequest("Choose 3, 5, 10, 15, 20, 30 or 60 minutes");
    }

    /** True while a PK runs in this live (either side), so it can't start / accept another one and the mic stays closed. */
    public boolean isBusy(String roomId) {
        return forRoom(roomId) != null;
    }

    // ------------------------------------------------------------------ battle -> JSON

    private Map<String, Object> participant(Battle b, boolean red) {
        String userId = red ? b.userA : b.userB;
        String roomId = red ? b.roomA : b.roomB;
        User u = users.findById(userId).orElse(null);
        VideoRoom r = rooms.findById(roomId).orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", userId);
        m.put("name", u == null ? "Player" : u.getName());
        m.put("avatarUrl", u == null ? null : u.getAvatarUrl());
        m.put("frameUrl", u == null ? null : DtoMapper.userBrief(u).get("frameUrl"));
        m.put("score", red ? b.scoreA : b.scoreB);
        m.put("side", red ? "RED" : "BLUE");
        m.put("roomId", roomId);
        m.put("roomTitle", r == null ? "Live" : r.getTitle());
        m.put("agoraUid", AgoraUidUtil.deriveAgoraUid(userId));
        return m;
    }

    private Map<String, Object> dto(Battle b) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", b.id);
        out.put("mode", b.mode);
        out.put("roomId", b.roomA);
        out.put("roomIds", b.roomA.equals(b.roomB) ? List.of(b.roomA) : List.of(b.roomA, b.roomB));
        out.put("durationSeconds", b.durationSeconds);
        out.put("startedAt", b.startedAt);
        out.put("endsAt", b.endsAt);
        out.put("serverNow", System.currentTimeMillis());
        out.put("participants", List.of(participant(b, true), participant(b, false)));
        return out;
    }

    private void emit(Battle b, String event, Object payload) {
        server.getRoomOperations(channel(b.roomA)).sendEvent(event, payload);
        if (!b.roomB.equals(b.roomA)) server.getRoomOperations(channel(b.roomB)).sendEvent(event, payload);
    }

    // ------------------------------------------------------------------ app calls

    /** The battle running in this live right now, or null. */
    public Map<String, Object> current(String roomId) {
        Battle b = forRoom(roomId);
        return b == null ? null : dto(b);
    }

    /** Other lives this host can challenge: not his own, not already in a PK. Busiest first. */
    public List<Map<String, Object>> candidates(String roomId, User caller) {
        hostRoom(roomId, caller);
        List<Map<String, Object>> out = new ArrayList<>();
        for (VideoRoom r : rooms.findByStatusOrderByCreatedAtDesc(RoomStatus.ACTIVE)) {
            if (r.getId().equals(roomId) || r.getHost().getId().equals(caller.getId())) continue;
            if (isBusy(r.getId())) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("title", r.getTitle());
            m.put("coverUrl", r.getCoverUrl());
            m.put("host", users.findById(r.getHost().getId()).map(DtoMapper::userBrief).orElse(null));
            m.put("viewerCount", r.getViewerCount());
            out.add(m);
            if (out.size() >= SHOW) break;
        }
        out.sort((a, b) -> Integer.compare((Integer) b.get("viewerCount"), (Integer) a.get("viewerCount")));
        return out;
    }

    /** Host vs host: sends the challenge to the other live's host. */
    public Map<String, Object> challengeRoom(String roomId, User caller, String targetRoomId, int minutes) {
        purge();
        checkMinutes(minutes);
        VideoRoom from = hostRoom(roomId, caller);
        if (roomId.equals(targetRoomId)) throw ApiException.badRequest("Pick another live to battle");
        VideoRoom to = rooms.findById(targetRoomId).orElseThrow(() -> ApiException.notFound("That live has ended"));
        if (to.getStatus() != RoomStatus.ACTIVE) throw ApiException.notFound("That live has ended");
        if (isBusy(roomId)) throw ApiException.conflict("A PK is already running in your live");
        if (isBusy(targetRoomId)) throw ApiException.conflict("\"" + to.getTitle() + "\" is in a PK right now");
        String targetHostId = to.getHost().getId();
        if (!online(targetHostId)) throw ApiException.conflict("The host of \"" + to.getTitle() + "\" is not available");

        pending.values().removeIf(p -> p.fromRoomId().equals(roomId)); // one open challenge per live
        Pending p = new Pending(UUID.randomUUID().toString(), CROSS, roomId, targetRoomId, caller.getId(), targetHostId,
                minutes, System.currentTimeMillis() + TTL_MS);
        pending.put(p.id(), p);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", p.id());
        payload.put("kind", CROSS);
        payload.put("fromRoomId", from.getId());
        payload.put("fromRoomTitle", from.getTitle());
        payload.put("fromRoomCoverUrl", from.getCoverUrl());
        payload.put("fromHost", DtoMapper.userBrief(users.findById(caller.getId()).orElse(caller)));
        payload.put("toRoomId", to.getId());
        payload.put("minutes", minutes);
        payload.put("expiresAt", p.expiresAt());
        toUser(targetHostId, "vpk:challenge", payload);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", p.id());
        out.put("expiresAt", p.expiresAt());
        out.put("title", to.getTitle());
        return out;
    }

    /** Host vs guest: invites someone watching this live. They go on the mic and the two fight 1v1 inside this live. */
    public Map<String, Object> inviteGuest(String roomId, User caller, String userId, int minutes) {
        purge();
        checkMinutes(minutes);
        VideoRoom room = hostRoom(roomId, caller);
        if (userId.equals(caller.getId())) throw ApiException.badRequest("Pick someone from your viewers");
        if (isBusy(roomId)) throw ApiException.conflict("A PK is already running in your live");
        User guest = users.findById(userId).orElseThrow(() -> ApiException.notFound("User not found"));
        if (!isInRoom(roomId, userId)) throw ApiException.badRequest(guest.getName() + " is no longer watching");

        pending.values().removeIf(p -> p.fromRoomId().equals(roomId));
        Pending p = new Pending(UUID.randomUUID().toString(), GUEST, roomId, roomId, caller.getId(), userId,
                minutes, System.currentTimeMillis() + TTL_MS);
        pending.put(p.id(), p);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", p.id());
        payload.put("kind", GUEST);
        payload.put("roomId", roomId);
        payload.put("roomTitle", room.getTitle());
        payload.put("fromHost", DtoMapper.userBrief(users.findById(caller.getId()).orElse(caller)));
        payload.put("minutes", minutes);
        payload.put("expiresAt", p.expiresAt());
        toUser(userId, "vpk:guest-invite", payload);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", p.id());
        out.put("expiresAt", p.expiresAt());
        out.put("title", guest.getName());
        return out;
    }

    private Pending take(String id, User caller) {
        purge();
        Pending p = pending.get(id);
        if (p == null) throw ApiException.notFound("This invite has expired or was already answered");
        if (!p.toUserId().equals(caller.getId())) throw ApiException.forbidden("This invite is not for you");
        if (!pending.remove(id, p)) throw ApiException.notFound("This invite was already answered");
        return p;
    }

    private void tellDeclined(Pending p, String reason, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("challengeId", p.id());
        m.put("reason", reason);
        m.put("message", message);
        toUser(p.fromUserId(), "vpk:declined", m);
    }

    /** The invited host / guest says yes: the battle starts. */
    public Map<String, Object> accept(String challengeId, User caller) {
        Pending p = take(challengeId, caller);
        try {
            synchronized (lock) {
                return CROSS.equals(p.mode()) ? startCross(p) : startGuest(p);
            }
        } catch (ApiException e) {
            tellDeclined(p, "failed", e.getMessage());
            throw e;
        }
    }

    public void decline(String challengeId, User caller) {
        Pending p = take(challengeId, caller);
        tellDeclined(p, "declined", caller.getName() + " declined the PK");
    }

    /** "Turn off": the host cancels the running PK, nobody wins. (A guest stays on the mic; the host can remove them.) */
    public void stop(String roomId, User caller) {
        hostRoom(roomId, caller);
        Battle b = forRoom(roomId);
        if (b == null) throw ApiException.notFound("No PK is running");
        finish(b, true);
    }

    /** Opponent's channel + a subscriber token for the caller (CROSS only). */
    public Map<String, Object> rtcFor(String roomId, User caller) {
        Battle b = forRoom(roomId);
        if (b == null || !CROSS.equals(b.mode)) throw ApiException.notFound("No PK is running");
        VideoRoom mine = activeRoom(roomId);
        boolean host = mine.getHost().getId().equals(caller.getId());
        if (!host && !isInRoom(roomId, caller.getId())) throw ApiException.forbidden("Join the live first");

        boolean red = b.roomA.equals(roomId);
        String oppRoomId = red ? b.roomB : b.roomA;
        String oppHostId = red ? b.userB : b.userA;
        VideoRoom opp = activeRoom(oppRoomId);

        Map<String, Object> rtc = agora.generateRtcToken(opp.getChannelName(), AgoraUidUtil.deriveAgoraUid(caller.getId()), "subscriber");
        Map<String, Object> out = new LinkedHashMap<>(rtc);
        out.put("battleId", b.id);
        out.put("opponentRoomId", oppRoomId);
        out.put("opponentHostUid", AgoraUidUtil.deriveAgoraUid(oppHostId));
        return out;
    }

    // ------------------------------------------------------------------ starting

    /** Frees every mic guest (and pending mic requests): the PK screen is exactly 2 people. */
    private void clearMic(VideoRoom room, String keepUserId) {
        boolean changed = false;
        for (Map<String, Object> h : micState.holderList(room.getId())) {
            String uid = (String) h.get("id");
            if (uid == null || uid.equals(keepUserId)) continue;
            if (micState.release(room.getId(), uid)) {
                changed = true;
                toUser(uid, "video:mic-removed", Map.of("roomId", room.getId()));
            }
        }
        boolean hadRequests = !micState.requestList(room.getId()).isEmpty();
        for (Map<String, Object> r : micState.requestList(room.getId())) micState.removeRequest(room.getId(), (String) r.get("id"));
        if (changed) micState.broadcastMic(room.getId());
        if (hadRequests) micState.sendRequestsToHost(room.getId(), room.getHost().getId());
    }

    private Map<String, Object> startCross(Pending p) {
        VideoRoom a = activeRoom(p.fromRoomId());
        VideoRoom b = activeRoom(p.toRoomId());
        if (isBusy(a.getId())) throw ApiException.conflict("\"" + a.getTitle() + "\" is already in a PK");
        if (isBusy(b.getId())) throw ApiException.conflict("\"" + b.getTitle() + "\" is already in a PK");
        clearMic(a, null);
        clearMic(b, null);
        Battle battle = new Battle(CROSS, a.getId(), b.getId(), a.getHost().getId(), b.getHost().getId(), p.minutes());
        battles.put(battle.id, battle);
        Map<String, Object> out = dto(battle);
        emit(battle, "vpk:started", out);
        return out;
    }

    private Map<String, Object> startGuest(Pending p) {
        VideoRoom room = activeRoom(p.fromRoomId());
        if (isBusy(room.getId())) throw ApiException.conflict("A PK is already running in this live");
        User guest = users.findById(p.toUserId()).orElseThrow(() -> ApiException.notFound("User not found"));
        if (!isInRoom(room.getId(), guest.getId())) throw ApiException.conflict(guest.getName() + " left the live");

        clearMic(room, guest.getId());
        if (!micState.grant(room.getId(), guest)) throw ApiException.conflict("Could not put " + guest.getName() + " on the mic");
        Map<String, Object> granted = new LinkedHashMap<>();
        granted.put("roomId", room.getId());
        granted.put("rtc", agora.generateRtcToken(room.getChannelName(), AgoraUidUtil.deriveAgoraUid(guest.getId()), "publisher"));
        toUser(guest.getId(), "video:mic-granted", granted);
        micState.broadcastMic(room.getId());

        Battle battle = new Battle(GUEST, room.getId(), room.getId(), room.getHost().getId(), guest.getId(), p.minutes());
        battles.put(battle.id, battle);
        Map<String, Object> out = dto(battle);
        emit(battle, "vpk:started", out);
        return out;
    }

    // ------------------------------------------------------------------ scoring (called from GiftService)

    /** A gift was sent in this live. Never throws and never touches the gift's own transaction. */
    public void addScore(String roomId, String senderId, String receiverId, long coins) {
        try {
            if (coins <= 0 || senderId.equals(receiverId)) return; // gifts to yourself don't count
            synchronized (lock) {
                Battle b = forRoom(roomId);
                if (b == null || System.currentTimeMillis() >= b.endsAt) return;
                boolean red;
                if (CROSS.equals(b.mode)) {
                    red = b.roomA.equals(roomId); // every gift sent in a live counts for that live's side
                } else if (receiverId.equals(b.userA)) {
                    red = true;
                } else if (receiverId.equals(b.userB)) {
                    red = false;
                } else {
                    return; // a gift to a viewer doesn't count in a host-vs-guest PK
                }
                if (red) b.scoreA += coins; else b.scoreB += coins;
                emit(b, "vpk:update", dto(b));
            }
        } catch (Exception e) {
            log.warn("Video PK score update failed in live {}: {}", roomId, e.toString());
        }
    }

    // ------------------------------------------------------------------ ending

    /** The live ended (host left): the PK is over, nobody wins. Call BEFORE the room row is deleted. */
    public void roomClosed(String roomId) {
        Battle b = forRoom(roomId);
        if (b != null) finish(b, true);
    }

    /** Called every second by VideoPkSettler. */
    public void sweep() {
        purge();
        long now = System.currentTimeMillis();
        for (Battle b : new ArrayList<>(battles.values())) {
            if (now >= b.endsAt) {
                finish(b, false);
            } else if (gone(b)) {
                finish(b, true);
            }
        }
    }

    private boolean gone(Battle b) {
        for (String rid : new LinkedHashSet<>(List.of(b.roomA, b.roomB))) {
            VideoRoom r = rooms.findById(rid).orElse(null);
            if (r == null || r.getStatus() != RoomStatus.ACTIVE) return true;
        }
        // host vs guest: the PK needs the guest on the mic
        return GUEST.equals(b.mode) && !micState.isHolder(b.roomA, b.userB);
    }

    private void finish(Battle b, boolean cancelled) {
        synchronized (lock) {
            if (battles.remove(b.id) == null) return; // already finished
            Map<String, Object> ended = dto(b);
            boolean draw = false;
            String winnerSide = null;
            List<String> winnerIds = new ArrayList<>();
            if (!cancelled) {
                if (b.scoreA == b.scoreB) {
                    draw = true; // tie, or nobody got a gift
                } else if (b.scoreA > b.scoreB) {
                    winnerSide = "RED";
                    winnerIds.add(b.userA);
                } else {
                    winnerSide = "BLUE";
                    winnerIds.add(b.userB);
                }
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("cancelled", cancelled);
            result.put("draw", draw);
            result.put("winnerSide", winnerSide);
            result.put("winnerIds", winnerIds);
            ended.put("result", result);
            emit(b, "vpk:ended", ended);
        }
    }
}
