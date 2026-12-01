package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.DtoMapper;
import com.commengine.entity.*;
import com.commengine.repository.*;
import com.commengine.socket.AudioRoomLiveState;
import com.commengine.socket.Seat;
import com.corundumstudio.socketio.SocketIOServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * PK battles in audio rooms.
 *
 * - The host or a room admin picks 2 players (1V1) or 3 to 8 (MULTI) from the people in the room and a time.
 * - A player's score is the coin value of the gifts they RECEIVE in this room while the battle runs
 *   (gifts to yourself don't count).
 * - When the time is up (PkSettler checks every second) the battle ends: highest score wins; a tie at the top, or
 *   nobody getting a gift, is a draw. "Turn off" cancels it and nobody wins.
 * - ROOM mode (room battle): the host or an admin of one room challenges ANOTHER live room (see RoomBattleService). Once
 *   the other room's host accepts, the two rooms fight as Red (challenger) vs Blue (opponent). A team's score is the coin
 *   value of every gift sent inside its room while the battle runs (gifts to yourself don't count). The leader of each
 *   team is its room's host.
 * - Socket events to the room channel(s): pk:started, pk:update (scores), pk:ended (with the result). In a ROOM battle
 *   they go to BOTH rooms.
 */
@Service
public class PkService {

    private static final Logger log = LoggerFactory.getLogger(PkService.class);
    static final Set<Integer> MINUTES = Set.of(3, 5, 10, 15, 20, 30, 60);
    /** Seated teammates shown next to each leader in a room battle. */
    private static final int TEAM_SLOTS = 3;

    private final PkBattleRepository battles;
    private final PkParticipantRepository participants;
    private final AudioRoomRepository rooms;
    private final AudioRoomAdminRepository admins;
    private final UserRepository users;
    private final AudioRoomLiveState state;
    private final SocketIOServer server;

    public PkService(PkBattleRepository battles, PkParticipantRepository participants, AudioRoomRepository rooms,
                     AudioRoomAdminRepository admins, UserRepository users, AudioRoomLiveState state, SocketIOServer server) {
        this.battles = battles;
        this.participants = participants;
        this.rooms = rooms;
        this.admins = admins;
        this.users = users;
        this.state = state;
        this.server = server;
    }

    // ------------------------------------------------------------------ helpers

    private boolean isManager(AudioRoom room, String userId) {
        return (room.getHost() != null && room.getHost().getId().equals(userId)) || admins.existsByRoomIdAndUserId(room.getId(), userId);
    }

    private AudioRoom activeRoom(String roomId) {
        AudioRoom room = rooms.findById(roomId).orElseThrow(() -> ApiException.notFound("Room not found"));
        if (room.getStatus() != RoomStatus.ACTIVE) throw ApiException.notFound("Room not found or ended");
        return room;
    }

    private static String channel(String roomId) {
        return "audio-room:" + roomId;
    }

    /** The battle as the app reads it. Ranks: 1 = leading; equal scores share a rank. */
    private Map<String, Object> dto(PkBattle b) {
        List<PkParticipant> parts = participants.findByBattleIdOrderByPositionAsc(b.getId());
        Map<String, User> um = new HashMap<>();
        users.findAllById(parts.stream().map(PkParticipant::getUserId).toList()).forEach(u -> um.put(u.getId(), u));

        boolean roomMode = PkBattle.ROOM.equals(b.getMode());
        Map<String, AudioRoom> roomMap = new HashMap<>();
        if (roomMode) rooms.findAllById(roomIdsOf(b, parts)).forEach(r -> roomMap.put(r.getId(), r));

        List<Map<String, Object>> list = new ArrayList<>();
        for (PkParticipant p : parts) {
            long higher = parts.stream().filter(o -> o.getScore() > p.getScore()).count();
            User u = um.get(p.getUserId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getUserId());
            m.put("name", u == null ? "Player" : u.getName());
            m.put("avatarUrl", u == null ? null : u.getAvatarUrl());
            m.put("frameUrl", u == null ? null : DtoMapper.userBrief(u).get("frameUrl"));
            m.put("score", p.getScore());
            m.put("rank", higher + 1);
            if (roomMode && p.getRoomId() != null) {
                AudioRoom r = roomMap.get(p.getRoomId());
                m.put("roomId", p.getRoomId());
                m.put("roomTitle", r == null ? "Room" : r.getTitle());
                m.put("roomCoverUrl", r == null ? null : r.getCoverUrl());
                m.put("side", p.getPosition() == 0 ? "RED" : "BLUE");
                m.put("members", teamMembers(p.getRoomId(), p.getUserId()));
            }
            list.add(m);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", b.getId());
        out.put("roomId", b.getRoomId());
        out.put("mode", b.getMode());
        out.put("status", b.getStatus());
        out.put("durationSeconds", b.getDurationSeconds());
        out.put("endsAt", b.getEndsAt().toEpochMilli());
        out.put("startedAt", b.getStartedAt().toEpochMilli());
        out.put("serverNow", System.currentTimeMillis());
        out.put("participants", list);
        if (roomMode) out.put("roomIds", roomIdsOf(b, parts));
        return out;
    }

    /** The room(s) this battle is played in: just its own room, or both rooms of a ROOM battle (red first). */
    private List<String> roomIdsOf(PkBattle b, List<PkParticipant> parts) {
        if (!PkBattle.ROOM.equals(b.getMode())) return List.of(b.getRoomId());
        return parts.stream().map(PkParticipant::getRoomId).filter(Objects::nonNull).distinct().toList();
    }

    /** Sends a battle event to every room taking part in it. */
    private void emit(PkBattle b, String event, Object payload) {
        List<PkParticipant> parts = participants.findByBattleIdOrderByPositionAsc(b.getId());
        for (String rid : roomIdsOf(b, parts)) server.getRoomOperations(channel(rid)).sendEvent(event, payload);
    }

    /** People on seats in that room (not the leader), first few: the "teammates" under each leader. */
    private List<Map<String, Object>> teamMembers(String roomId, String leaderId) {
        List<Map<String, Object>> out = new ArrayList<>();
        Seat[] seats = state.allSeats().get(roomId);
        if (seats == null) return out;
        for (Seat s : seats) {
            if (s == null || s.userId == null || s.userId.equals(leaderId)) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.userId);
            m.put("name", s.name);
            m.put("avatarUrl", s.avatarUrl);
            out.add(m);
            if (out.size() >= TEAM_SLOTS) break;
        }
        return out;
    }

    /** True when a room of the battle has closed (a ROOM battle also stops when either room goes offline). */
    private boolean roomGone(PkBattle b) {
        List<PkParticipant> parts = participants.findByBattleIdOrderByPositionAsc(b.getId());
        boolean roomMode = PkBattle.ROOM.equals(b.getMode());
        for (String rid : roomIdsOf(b, parts)) {
            AudioRoom room = rooms.findById(rid).orElse(null);
            if (room == null || room.getStatus() != RoomStatus.ACTIVE) return true;
            if (roomMode && !room.isOnline()) return true;
        }
        return false;
    }

    private Optional<PkBattle> running(String roomId) {
        return battles.findRunningForRoom(roomId).stream().findFirst();
    }

    // ------------------------------------------------------------------ app calls

    /** The battle running in this room right now, or null. */
    @Transactional(readOnly = true)
    public Map<String, Object> current(String roomId) {
        return running(roomId).filter(b -> b.getEndsAt().isAfter(Instant.now())).map(this::dto).orElse(null);
    }

    @Transactional
    public Map<String, Object> start(User caller, String roomId, String modeRaw, List<String> userIds, int minutes) {
        AudioRoom room = activeRoom(roomId);
        if (!isManager(room, caller.getId())) throw ApiException.forbidden("Only the host or a room admin can start a PK");

        String mode = modeRaw == null ? "" : modeRaw.trim().toUpperCase();
        if (!mode.equals("1V1") && !mode.equals("MULTI")) throw ApiException.badRequest("Mode must be 1V1 or MULTI");
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(userIds == null ? List.<String>of() : userIds));
        if (mode.equals("1V1") && ids.size() != 2) throw ApiException.badRequest("Pick exactly 2 players for a 1V1 PK");
        if (mode.equals("MULTI") && (ids.size() < 3 || ids.size() > 8)) throw ApiException.badRequest("Pick 3 to 8 players for a multiplayer PK");
        if (!MINUTES.contains(minutes)) throw ApiException.badRequest("Choose 3, 5, 10, 15, 20, 30 or 60 minutes");

        // a battle that ran out of time but isn't settled yet should not block the next one
        Optional<PkBattle> existing = running(roomId);
        if (existing.isPresent()) {
            if (existing.get().getEndsAt().isAfter(Instant.now())) throw ApiException.conflict("A PK is already running in this room");
            finish(existing.get(), false);
        }

        Set<String> inside = state.peekMembers(roomId);
        String hostId = room.getHost().getId();
        Map<String, User> picked = new LinkedHashMap<>();
        for (String id : ids) {
            User u = users.findById(id).orElseThrow(() -> ApiException.notFound("Player not found"));
            if (!id.equals(hostId) && (inside == null || !inside.contains(id))) throw ApiException.badRequest(u.getName() + " is not in the room");
            if (participants.inRunningBattle(id)) throw ApiException.conflict(u.getName() + " is already in a PK battle");
            picked.put(id, u);
        }

        PkBattle b = new PkBattle();
        b.setRoomId(roomId);
        b.setMode(mode);
        b.setDurationSeconds(minutes * 60);
        b.setStartedAt(Instant.now());
        b.setEndsAt(b.getStartedAt().plusSeconds(b.getDurationSeconds()));
        b.setStartedBy(caller.getId());
        battles.save(b);
        int pos = 0;
        for (String id : picked.keySet()) {
            PkParticipant p = new PkParticipant();
            p.setBattleId(b.getId());
            p.setUserId(id);
            p.setPosition(pos++);
            participants.save(p);
        }

        Map<String, Object> out = dto(b);
        server.getRoomOperations(channel(roomId)).sendEvent("pk:started", out);
        return out;
    }

    /**
     * Room battle: `redRoomId` (the challenger) vs `blueRoomId`. Called once the other room's host has accepted, so it
     * re-checks everything: both rooms still online, neither already in a battle, minutes allowed.
     */
    @Transactional
    public Map<String, Object> startRoomBattle(String startedBy, String redRoomId, String blueRoomId, int minutes) {
        if (redRoomId.equals(blueRoomId)) throw ApiException.badRequest("Pick another room to battle");
        if (!MINUTES.contains(minutes)) throw ApiException.badRequest("Choose 3, 5, 10, 15, 20, 30 or 60 minutes");
        AudioRoom red = activeRoom(redRoomId);
        AudioRoom blue = activeRoom(blueRoomId);
        for (AudioRoom r : List.of(red, blue)) {
            if (!r.isOnline()) throw ApiException.conflict("\"" + r.getTitle() + "\" just went offline");
            Optional<PkBattle> existing = running(r.getId());
            if (existing.isPresent()) {
                if (existing.get().getEndsAt().isAfter(Instant.now())) throw ApiException.conflict("\"" + r.getTitle() + "\" is already in a PK battle");
                finish(existing.get(), false); // ran out of time but not settled yet: don't let it block the next one
            }
            if (r.getHost() != null && participants.inRunningBattle(r.getHost().getId()))
                throw ApiException.conflict(r.getHost().getName() + " is already in a PK battle");
        }

        PkBattle b = new PkBattle();
        b.setRoomId(redRoomId);
        b.setMode(PkBattle.ROOM);
        b.setDurationSeconds(minutes * 60);
        b.setStartedAt(Instant.now());
        b.setEndsAt(b.getStartedAt().plusSeconds(b.getDurationSeconds()));
        b.setStartedBy(startedBy);
        battles.save(b);
        int pos = 0;
        for (AudioRoom r : List.of(red, blue)) {
            PkParticipant p = new PkParticipant();
            p.setBattleId(b.getId());
            p.setUserId(r.getHost().getId()); // the leader of the team = the room's host
            p.setRoomId(r.getId());
            p.setPosition(pos++);
            participants.save(p);
        }

        Map<String, Object> out = dto(b);
        emit(b, "pk:started", out);
        return out;
    }

    /** True while a battle is running in this room (as either side), so it can't be challenged or accept another. */
    @Transactional(readOnly = true)
    public boolean isRoomBusy(String roomId) {
        return running(roomId).filter(b -> b.getEndsAt().isAfter(Instant.now())).isPresent();
    }

    /** Is this user the host or a room admin of that room? */
    @Transactional(readOnly = true)
    public boolean canManage(String roomId, String userId) {
        AudioRoom room = rooms.findById(roomId).orElse(null);
        return room != null && isManager(room, userId);
    }

    /** "Turn off": cancels the running battle, nobody wins. */
    @Transactional
    public void stop(User caller, String roomId) {
        AudioRoom room = rooms.findById(roomId).orElseThrow(() -> ApiException.notFound("Room not found"));
        if (!isManager(room, caller.getId())) throw ApiException.forbidden("Only the host or a room admin can stop a PK");
        PkBattle b = running(roomId).orElseThrow(() -> ApiException.notFound("No PK is running"));
        finish(b, true);
    }

    // ------------------------------------------------------------------ scoring (called from GiftService)

    /**
     * A gift landed on `receiverId` in this audio room. If they are playing in a running battle here, their score goes up
     * and everyone gets pk:update. Never throws and never touches the gift's own transaction.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void addScore(String roomId, String senderId, String receiverId, long coins) {
        try {
            if (coins <= 0 || receiverId.equals(senderId)) return; // gifts to yourself don't count
            PkBattle b = running(roomId).filter(x -> x.getEndsAt().isAfter(Instant.now())).orElse(null);
            if (b == null) return;
            // ROOM battle: any gift sent in the room counts for that room's team; otherwise it counts for the receiver
            int updated = PkBattle.ROOM.equals(b.getMode())
                    ? participants.addRoomScore(b.getId(), roomId, coins)
                    : participants.addScore(b.getId(), receiverId, coins);
            if (updated == 0) return;
            emit(b, "pk:update", dto(b));
        } catch (Exception e) {
            log.warn("PK score update failed in room {}: {}", roomId, e.toString());
        }
    }

    // ------------------------------------------------------------------ ending

    /** Ids of battles whose time is up (or whose room has closed). */
    @Transactional(readOnly = true)
    public List<String> dueIds() {
        Set<String> out = new LinkedHashSet<>();
        battles.findByStatusAndEndsAtLessThanEqual(PkBattle.RUNNING, Instant.now()).forEach(b -> out.add(b.getId()));
        for (PkBattle b : battles.findByStatus(PkBattle.RUNNING)) {
            if (roomGone(b)) out.add(b.getId());
        }
        return new ArrayList<>(out);
    }

    @Transactional
    public void settle(String battleId) {
        PkBattle b = battles.findById(battleId).orElse(null);
        if (b == null || !PkBattle.RUNNING.equals(b.getStatus())) return;
        boolean gone = roomGone(b);
        boolean timeUp = !b.getEndsAt().isAfter(Instant.now());
        if (gone && !timeUp) finish(b, true); // a room closed mid-battle: cancel
        else finish(b, false);
    }

    private void finish(PkBattle b, boolean cancelled) {
        b.setStatus(cancelled ? PkBattle.CANCELLED : PkBattle.ENDED);
        b.setEndedAt(Instant.now());
        battles.save(b);

        Map<String, Object> ended = dto(b);
        @SuppressWarnings("unchecked") List<Map<String, Object>> parts = (List<Map<String, Object>>) ended.get("participants");

        List<String> winnerIds = new ArrayList<>();
        boolean draw = false;
        if (!cancelled && !parts.isEmpty()) {
            long top = parts.stream().mapToLong(p -> (Long) p.get("score")).max().orElse(0);
            winnerIds = parts.stream().filter(p -> (Long) p.get("score") == top).map(p -> (String) p.get("id")).collect(Collectors.toList());
            draw = winnerIds.size() > 1; // tie at the top, or nobody got a gift
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cancelled", cancelled);
        result.put("draw", draw);
        result.put("winnerIds", winnerIds);
        ended.put("result", result);
        emit(b, "pk:ended", ended);
    }
}
