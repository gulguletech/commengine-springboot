package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.DtoMapper;
import com.commengine.entity.AudioRoom;
import com.commengine.entity.RoomStatus;
import com.commengine.entity.User;
import com.commengine.repository.AudioRoomAdminRepository;
import com.commengine.repository.AudioRoomRepository;
import com.commengine.socket.AudioRoomLiveState;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Room battle (room vs room), the part before the fight starts.
 *
 * 1. The host / an admin of room A opens "Room PK", sees the other live rooms and challenges one (+ a time).
 * 2. The host and the admins of room B get `pk:room-challenge` on their own channel (user:{id}), anywhere in the app.
 * 3. Whoever accepts starts the battle (PkService.startRoomBattle): A is the Red team, B is the Blue team, and
 *    both rooms get `pk:started`. Declining (or a failed start) sends `pk:room-challenge-declined` back to the challenger.
 *
 * A challenge lives for 30 seconds, in memory only: nothing to clean up if the server restarts.
 */
@Service
public class RoomBattleService {

    private static final long TTL_MS = 30_000;
    private static final int SHOW = 40;

    private record Challenge(String id, String fromRoomId, String toRoomId, String fromUserId, int minutes, long expiresAt) {}

    private final Map<String, Challenge> pending = new ConcurrentHashMap<>();

    private final AudioRoomRepository rooms;
    private final AudioRoomAdminRepository admins;
    private final AudioRoomLiveState state;
    private final SocketIOServer server;
    private final PkService pk;

    public RoomBattleService(AudioRoomRepository rooms, AudioRoomAdminRepository admins, AudioRoomLiveState state,
                             SocketIOServer server, PkService pk) {
        this.rooms = rooms;
        this.admins = admins;
        this.state = state;
        this.server = server;
        this.pk = pk;
    }

    private void purge() {
        long now = System.currentTimeMillis();
        pending.values().removeIf(c -> c.expiresAt() <= now);
    }

    private AudioRoom managedRoom(String roomId, User caller) {
        AudioRoom room = rooms.findById(roomId).orElseThrow(() -> ApiException.notFound("Room not found"));
        if (room.getStatus() != RoomStatus.ACTIVE) throw ApiException.notFound("Room not found or ended");
        if (!pk.canManage(roomId, caller.getId())) throw ApiException.forbidden("Only the host or a room admin can start a room battle");
        return room;
    }

    private void toUser(String userId, String event, Object payload) {
        server.getRoomOperations("user:" + userId).sendEvent(event, payload);
    }

    private int members(String roomId) {
        Set<String> m = state.peekMembers(roomId);
        return m == null ? 0 : m.size();
    }

    /** Live rooms this room can challenge: online, not this room, not already in a battle. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> candidates(String roomId, User caller) {
        managedRoom(roomId, caller);
        List<Map<String, Object>> out = new ArrayList<>();
        for (AudioRoom r : rooms.findVisibleRooms(RoomStatus.ACTIVE)) {
            if (r.getId().equals(roomId)) continue;
            if (r.getHost() == null || r.getHost().getId().equals(caller.getId())) continue;
            if (pk.isRoomBusy(r.getId())) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("title", r.getTitle());
            m.put("coverUrl", r.getCoverUrl());
            m.put("host", DtoMapper.userBrief(r.getHost()));
            m.put("memberCount", members(r.getId()));
            out.add(m);
            if (out.size() >= SHOW) break;
        }
        out.sort((a, b) -> Integer.compare((Integer) b.get("memberCount"), (Integer) a.get("memberCount"))); // busiest rooms first
        return out;
    }

    /** Sends the challenge to the other room's host and admins. */
    @Transactional(readOnly = true)
    public Map<String, Object> challenge(String roomId, User caller, String targetRoomId, int minutes) {
        purge();
        AudioRoom from = managedRoom(roomId, caller);
        if (!PkService.MINUTES.contains(minutes)) throw ApiException.badRequest("Choose 3, 5, 10, 15, 20, 30 or 60 minutes");
        if (roomId.equals(targetRoomId)) throw ApiException.badRequest("Pick another room to battle");
        AudioRoom to = rooms.findById(targetRoomId).orElseThrow(() -> ApiException.notFound("Room not found"));
        if (to.getStatus() != RoomStatus.ACTIVE || !to.isOnline()) throw ApiException.conflict("\"" + to.getTitle() + "\" is offline");
        if (pk.isRoomBusy(roomId)) throw ApiException.conflict("A PK is already running in this room");
        if (pk.isRoomBusy(targetRoomId)) throw ApiException.conflict("\"" + to.getTitle() + "\" is in a PK battle right now");

        // who can answer: the host and the room's admins
        Set<String> answerers = new LinkedHashSet<>();
        answerers.add(to.getHost().getId());
        admins.findByRoomId(targetRoomId).forEach(a -> answerers.add(a.getUserId()));
        answerers.remove(caller.getId());
        answerers.removeIf(uid -> server.getRoomOperations("user:" + uid).getClients().isEmpty());
        if (answerers.isEmpty()) throw ApiException.conflict("The host of \"" + to.getTitle() + "\" is not available");

        // one open challenge per room: a new one replaces the old
        pending.values().removeIf(c -> c.fromRoomId().equals(roomId));
        Challenge c = new Challenge(UUID.randomUUID().toString(), roomId, targetRoomId, caller.getId(), minutes,
                System.currentTimeMillis() + TTL_MS);
        pending.put(c.id(), c);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", c.id());
        payload.put("fromRoomId", from.getId());
        payload.put("fromRoomTitle", from.getTitle());
        payload.put("fromRoomCoverUrl", from.getCoverUrl());
        payload.put("fromHost", DtoMapper.userBrief(from.getHost()));
        payload.put("toRoomId", to.getId());
        payload.put("minutes", minutes);
        payload.put("sentAt", System.currentTimeMillis());
        payload.put("expiresAt", c.expiresAt());
        answerers.forEach(uid -> toUser(uid, "pk:room-challenge", payload));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", c.id());
        out.put("expiresAt", c.expiresAt());
        out.put("roomTitle", to.getTitle());
        return out;
    }

    private Challenge take(String roomId, User caller, String challengeId) {
        purge();
        Challenge c = pending.get(challengeId);
        if (c == null) throw ApiException.notFound("This challenge has expired or was already answered");
        if (!c.toRoomId().equals(roomId)) throw ApiException.badRequest("This challenge is for another room");
        if (!pk.canManage(roomId, caller.getId())) throw ApiException.forbidden("Only the host or a room admin can answer a challenge");
        if (!pending.remove(challengeId, c)) throw ApiException.notFound("This challenge was already answered");
        return c;
    }

    private void tellDeclined(Challenge c, String reason, String message, String byName) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("challengeId", c.id());
        m.put("roomId", c.toRoomId());
        m.put("reason", reason);
        m.put("message", message);
        m.put("by", byName);
        toUser(c.fromUserId(), "pk:room-challenge-declined", m);
    }

    /** The other room's host accepts: the battle starts in both rooms. */
    public Map<String, Object> accept(String roomId, User caller, String challengeId) {
        Challenge c = take(roomId, caller, challengeId);
        try {
            return pk.startRoomBattle(c.fromUserId(), c.fromRoomId(), c.toRoomId(), c.minutes());
        } catch (ApiException e) {
            tellDeclined(c, "failed", e.getMessage(), caller.getName());
            throw e;
        }
    }

    public void decline(String roomId, User caller, String challengeId) {
        Challenge c = take(roomId, caller, challengeId);
        tellDeclined(c, "declined", caller.getName() + " declined the battle", caller.getName());
    }
}
