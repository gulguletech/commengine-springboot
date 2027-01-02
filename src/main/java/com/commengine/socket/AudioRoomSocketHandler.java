package com.commengine.socket;

import com.commengine.dto.DtoMapper;
import com.commengine.entity.*;
import com.commengine.repository.AudioRoomBlockRepository;
import com.commengine.repository.AudioRoomMemberRepository;
import com.commengine.repository.AudioRoomRepository;
import com.commengine.repository.UserRepository;
import com.commengine.service.EntryEffectService;
import com.commengine.service.RoomPresenceService;
import com.commengine.socket.payload.*;
import com.corundumstudio.socketio.AckRequest;
import com.corundumstudio.socketio.SocketIOClient;
import com.corundumstudio.socketio.SocketIOServer;
import com.corundumstudio.socketio.listener.ConnectListener;
import com.corundumstudio.socketio.listener.DataListener;
import com.corundumstudio.socketio.listener.DisconnectListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Ported 1:1 from sockets/audioRoomSocket.js. */
@Component
public class AudioRoomSocketHandler {

    private final com.commengine.service.UserFlairService flair;

    private static final Logger log = LoggerFactory.getLogger(AudioRoomSocketHandler.class);
    private static final String CURRENT_ROOM_KEY = "commengine_current_audio_room";

    private final SocketUserResolver userResolver;
    private final AudioRoomRepository audioRoomRepository;
    private final AudioRoomMemberRepository memberRepository;
    private final AudioRoomLiveState state;
    private final RoomPresenceService presence;
    private final EntryEffectService entryEffects;
    private final UserRepository userRepository;
    private final com.commengine.service.RoomPermissions perms;
    private final AudioRoomBlockRepository blockRepository;
    private SocketIOServer server;

    public AudioRoomSocketHandler(SocketUserResolver userResolver, AudioRoomRepository audioRoomRepository,
                                  AudioRoomMemberRepository memberRepository, AudioRoomLiveState state,
                                  RoomPresenceService presence, EntryEffectService entryEffects,
                                  UserRepository userRepository, com.commengine.service.UserFlairService flair,
                                  com.commengine.service.RoomPermissions perms,
                                  AudioRoomBlockRepository blockRepository) {
        this.perms = perms;
        this.blockRepository = blockRepository;
        this.flair = flair;
        this.entryEffects = entryEffects;
        this.userRepository = userRepository;
        this.userResolver = userResolver;
        this.audioRoomRepository = audioRoomRepository;
        this.memberRepository = memberRepository;
        this.state = state;
        this.presence = presence;
    }

    public void register(SocketIOServer server) {
        this.server = server;
        server.addEventListener("audio:join-room-channel", RoomIdPayload.class, onJoinRoomChannel());
        server.addEventListener("audio:leave-room-channel", RoomIdPayload.class, onLeaveRoomChannel());
        server.addEventListener("audio:get-seats", RoomIdPayload.class, onGetSeats());
        server.addEventListener("audio:take-seat", TakeSeatPayload.class, onTakeSeat());
        server.addEventListener("audio:invite-to-seat", InviteToSeatPayload.class, onInviteToSeat());
        server.addEventListener("audio:block-seat", BlockSeatPayload.class, onBlockSeat());
        server.addEventListener("audio:leave-seat", RoomIdPayload.class, onLeaveSeat());
        server.addEventListener("audio:remove-from-seat", RemoveFromSeatPayload.class, onRemoveFromSeat());
        server.addEventListener("audio:kick-member", RemoveFromSeatPayload.class, onKickMember(false));
        server.addEventListener("audio:block-member", RemoveFromSeatPayload.class, onKickMember(true));
        server.addEventListener("audio:toggle-mute", ToggleMutePayload.class, onToggleMute());
        server.addEventListener("audio:speaking", SpeakingPayload.class, onSpeaking());
        server.addEventListener("audio:send-chat", TextPayload.class, onSendChat());
        server.addEventListener("audio:send-emoji", EmojiPayload.class, onSendEmoji());
        server.addEventListener("audio:music", MusicPayload.class, onMusic());
        server.addEventListener("audio:clear-chat", RoomIdPayload.class, onClearChat());

        server.addDisconnectListener(disconnectCleanup());
    }

    private void broadcastMemberCount(SocketIOServer server, String roomId) {
        int count = state.getMembers(roomId).size();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("roomId", roomId);
        data.put("count", count);
        server.getRoomOperations("audio-room:" + roomId).sendEvent("audio:member-count", data);
    }

    /** Read from the database: the user cached on the socket may be out of date. */
    private boolean isGhost(User user) {
        return userRepository.findById(user.getId()).map(User::isGhost).orElse(false);
    }

    private DataListener<RoomIdPayload> onJoinRoomChannel() {
        return (client, payload, ack) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null || payload.getRoomId() == null) return;
                AudioRoom room = audioRoomRepository.findById(payload.getRoomId()).orElse(null);
                if (room == null) return;

                if (!room.getHost().getId().equals(user.getId()) && isGhost(user)) {
                    // listen in on the room's events without being counted, announced or listed
                    state.ensureSeatCount(room.getId(), room.getSeatCount());
                    client.joinRoom("audio-room:" + room.getId());
                    client.set(CURRENT_ROOM_KEY, room.getId());
                    Map<String, Object> ghostSeats = new LinkedHashMap<>();
                    ghostSeats.put("roomId", room.getId());
                    ghostSeats.put("seats", state.getSeats(room.getId()));
                    ghostSeats.put("blockedSeats", state.getBlocked(room.getId()));
                    client.sendEvent("audio:seats-update", ghostSeats);
                    return;
                }

                if (!room.getHost().getId().equals(user.getId()) && perms.isBlocked(room.getId(), user.getId())) {
                    // blacklisted: never let them into the room's channel; tell their client to leave
                    Map<String, Object> blockedMsg = new LinkedHashMap<>();
                    blockedMsg.put("roomId", payload.getRoomId());
                    blockedMsg.put("blocked", true);
                    client.sendEvent("audio:kicked", blockedMsg);
                    return;
                }

                state.ensureSeatCount(payload.getRoomId(), room.getSeatCount()); // seats live in memory: size them from the room
                if (!room.isOnline()) presence.setAudioOnline(room.getId(), true); // someone is inside: the room is live
                client.joinRoom("audio-room:" + payload.getRoomId());
                if (room.getHost().getId().equals(user.getId())) {
                    client.joinRoom("audio-room:" + payload.getRoomId() + ":host");
                    presence.hostStarted(user.getId(), "AUDIO", room.getId()); // agency working time
                } else if (perms.isAdmin(room.getId(), user.getId())) {
                    // room admins get the host's private channel too (e.g. join requests)
                    client.joinRoom("audio-room:" + payload.getRoomId() + ":host");
                }
                client.set(CURRENT_ROOM_KEY, payload.getRoomId());
                boolean newlyJoined = state.getMembers(payload.getRoomId()).add(user.getId());
                if (room.getType() == RoomType.PUBLIC) {
                    memberRepository.findByRoomIdAndUserId(payload.getRoomId(), user.getId())
                            .filter(m -> m.getLeftAt() != null)
                            .ifPresent(m -> { m.setLeftAt(null); memberRepository.save(m); });
                }

                Map<String, Object> joined = new LinkedHashMap<>();
                joined.put("roomId", payload.getRoomId());
                joined.put("user", DtoMapper.userBrief(user));
                server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:member-joined", joined);
                broadcastMemberCount(server, payload.getRoomId());

                Map<String, Object> seatsMsg = new LinkedHashMap<>();
                seatsMsg.put("roomId", payload.getRoomId());
                seatsMsg.put("seats", state.getSeats(payload.getRoomId()));
                seatsMsg.put("blockedSeats", state.getBlocked(payload.getRoomId()));
                client.sendEvent("audio:seats-update", seatsMsg);

                // someone is already playing music: show it to the newcomer too
                MusicPlayer music = musicByRoom.get(payload.getRoomId());
                if (music != null && server.getClient(music.sessionId()) != null
                        && state.getMembers(payload.getRoomId()).contains(music.userId())) {
                    client.sendEvent("audio:music", musicMessage(payload.getRoomId(), music.userId()));
                }

                // a reconnect re-sends "join": only a genuinely new member triggers their entry effect
                if (newlyJoined) {
                    entryEffects.announce("audio-room:" + payload.getRoomId(), "audio", payload.getRoomId(), user.getId());
                }
            } catch (Exception e) {
                log.error("audio:join-room-channel error", e);
            }
        };
    }

    private DataListener<RoomIdPayload> onLeaveRoomChannel() {
        return (client, payload, ack) -> {
            User user = userResolver.currentUser(client);
            if (user == null || payload.getRoomId() == null) return;
            presence.leaveAudioRoom(user.getId(), payload.getRoomId());
        };
    }

    private DataListener<RoomIdPayload> onGetSeats() {
        return (client, payload, ack) -> {
            if (payload.getRoomId() == null) return;
            audioRoomRepository.findById(payload.getRoomId()).ifPresent(r -> state.ensureSeatCount(r.getId(), r.getSeatCount()));
            Map<String, Object> seatsMsg = new LinkedHashMap<>();
            seatsMsg.put("roomId", payload.getRoomId());
            seatsMsg.put("seats", state.getSeats(payload.getRoomId()));
            seatsMsg.put("blockedSeats", state.getBlocked(payload.getRoomId()));
            client.sendEvent("audio:seats-update", seatsMsg);
        };
    }

    private DataListener<TakeSeatPayload> onTakeSeat() {
        return (client, payload, ackRequest) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) { ackFail(ackRequest, "Not authenticated"); return; }
                Integer seatIndex = payload.getSeatIndex();
                if (seatIndex == null || seatIndex < 0 || seatIndex >= state.seatCount(payload.getRoomId())) {
                    ackFail(ackRequest, "Invalid seat index");
                    return;
                }
                AudioRoom room = audioRoomRepository.findById(payload.getRoomId()).orElse(null);
                if (room == null || room.getStatus() != RoomStatus.ACTIVE) {
                    ackFail(ackRequest, "Room not found or ended");
                    return;
                }

                if (!room.getHost().getId().equals(user.getId()) && isGhost(user)) {
                    ackFail(ackRequest, "Ghost mode is listen only");
                    return;
                }

                // re-read the user: the copy cached on the socket may predate a frame purchase
                User seated = userRepository.findById(user.getId()).orElse(user);
                Seat[] seats = state.getSeats(payload.getRoomId());
                synchronized (state) {
                    if (state.getBlocked(payload.getRoomId())[seatIndex]) {
                        ackFail(ackRequest, "This seat is locked by the host");
                        return;
                    }
                    Seat occupant = seats[seatIndex];
                    if (occupant != null && !occupant.userId.equals(user.getId())) {
                        ackFail(ackRequest, "Seat is already taken");
                        return;
                    }
                    // occupant == null -> free seat; occupant.userId == user.getId() -> the
                    // caller already holds this seat (e.g. a retried/duplicate emit after a
                    // reconnect) — treat both as success instead of failing on your own seat.
                    state.clearUserFromRoom(payload.getRoomId(), user.getId());
                    seats[seatIndex] = new Seat(user.getId(), seated.getName(), seated.getAvatarUrl(), false, seated.activeFrameUrl());
                    seats[seatIndex].avatarVideoUrl = seated.activeAvatarVideoUrl();
                    seats[seatIndex].giftCount = state.giftCount(payload.getRoomId(), user.getId());
                    seats[seatIndex].giftBeans = state.giftBeans(payload.getRoomId(), user.getId());
                }

                upsertMember(room, user, room.getHost().getId().equals(user.getId()) ? MemberRole.HOST : MemberRole.SPEAKER, true);

                Map<String, Object> seatsMsg = new LinkedHashMap<>();
                seatsMsg.put("roomId", payload.getRoomId());
                seatsMsg.put("seats", seats);
                seatsMsg.put("blockedSeats", state.getBlocked(payload.getRoomId()));
                server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:seats-update", seatsMsg);

                if (ackRequest.isAckRequested()) {
                    Map<String, Object> res = new LinkedHashMap<>();
                    res.put("success", true);
                    res.put("seats", seats);
                    ackRequest.sendAckData(res);
                }
            } catch (Exception e) {
                log.error("audio:take-seat error", e);
                ackFail(ackRequest, "Failed to take seat");
            }
        };
    }

    private DataListener<InviteToSeatPayload> onInviteToSeat() {
        return (client, payload, ackRequest) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) { ackFail(ackRequest, "Not authenticated"); return; }
                AudioRoom room = audioRoomRepository.findById(payload.getRoomId()).orElse(null);
                if (room == null) { ackFail(ackRequest, "Room not found"); return; }
                if (!perms.isManager(room, user.getId())) {
                    ackFail(ackRequest, "Only the host or an admin can invite someone to a seat");
                    return;
                }
                Integer seatIndex = payload.getSeatIndex();
                if (seatIndex == null || seatIndex < 0 || seatIndex >= state.seatCount(payload.getRoomId())) {
                    ackFail(ackRequest, "Invalid seat index");
                    return;
                }
                Seat[] seats = state.getSeats(payload.getRoomId());
                if (state.getBlocked(payload.getRoomId())[seatIndex]) {
                    ackFail(ackRequest, "That seat is locked - unlock it first");
                    return;
                }
                if (seats[seatIndex] != null) {
                    ackFail(ackRequest, "That seat is already taken");
                    return;
                }
                if (payload.getUserId() == null || payload.getUserId().equals(user.getId())) {
                    ackFail(ackRequest, "Pick someone from the room to invite");
                    return;
                }
                if (!state.getMembers(payload.getRoomId()).contains(payload.getUserId())) {
                    ackFail(ackRequest, "That person is no longer in the room");
                    return;
                }
                if (state.findSeatIndexByUser(payload.getRoomId(), payload.getUserId()) != -1) {
                    ackFail(ackRequest, "That person is already on a seat");
                    return;
                }

                Map<String, Object> invite = new LinkedHashMap<>();
                invite.put("roomId", payload.getRoomId());
                invite.put("seatIndex", seatIndex);
                invite.put("host", DtoMapper.userBrief(user));
                invite.put("roomTitle", room.getTitle());
                server.getRoomOperations("user:" + payload.getUserId()).sendEvent("audio:seat-invite", invite);

                ackOk(ackRequest);
            } catch (Exception e) {
                log.error("audio:invite-to-seat error", e);
                ackFail(ackRequest, "Failed to send invite");
            }
        };
    }

    /** Host or admin: lock / unlock a seat. Locking an occupied seat sends the person back to the audience. */
    private DataListener<BlockSeatPayload> onBlockSeat() {
        return (client, payload, ackRequest) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) { ackFail(ackRequest, "Not authenticated"); return; }
                AudioRoom room = audioRoomRepository.findById(payload.getRoomId()).orElse(null);
                if (room == null) { ackFail(ackRequest, "Room not found"); return; }
                if (!perms.isManager(room, user.getId())) {
                    ackFail(ackRequest, "Only the host or an admin can lock seats");
                    return;
                }
                Integer idx = payload.getSeatIndex();
                if (idx == null || idx < 0 || idx >= state.seatCount(payload.getRoomId())) {
                    ackFail(ackRequest, "Invalid seat index");
                    return;
                }
                boolean block = Boolean.TRUE.equals(payload.getBlocked());
                // locking an occupied seat kicks the person off it: an admin can't do that to the host or another admin
                Seat occupant = block ? state.getSeats(payload.getRoomId())[idx] : null;
                if (occupant != null && !occupant.userId.equals(user.getId())
                        && !perms.canRemove(room, user.getId(), occupant.userId)) {
                    ackFail(ackRequest, "You can't remove the host or another admin from a seat");
                    return;
                }
                String roomId = payload.getRoomId();
                Seat kickedSeat = null;
                synchronized (state) {
                    state.getBlocked(roomId)[idx] = block;
                    Seat[] seats = state.getSeats(roomId);
                    if (block && seats[idx] != null) {
                        kickedSeat = seats[idx];
                        seats[idx] = null;
                    }
                }
                if (kickedSeat != null) {
                    final String kickedId = kickedSeat.userId;
                    memberRepository.findByRoomIdAndUserId(roomId, kickedId)
                            .filter(m -> m.getLeftAt() == null)
                            .ifPresent(m -> { m.setRole(MemberRole.LISTENER); m.setMuted(true); memberRepository.save(m); });
                    Map<String, Object> removed = new LinkedHashMap<>();
                    removed.put("roomId", roomId);
                    server.getRoomOperations("user:" + kickedId).sendEvent("audio:removed-from-seat", removed);
                }
                Map<String, Object> seatsMsg = new LinkedHashMap<>();
                seatsMsg.put("roomId", roomId);
                seatsMsg.put("seats", state.getSeats(roomId));
                seatsMsg.put("blockedSeats", state.getBlocked(roomId));
                server.getRoomOperations("audio-room:" + roomId).sendEvent("audio:seats-update", seatsMsg);
                ackOk(ackRequest);
            } catch (Exception e) {
                log.error("audio:block-seat error", e);
                ackFail(ackRequest, "Failed to update the seat");
            }
        };
    }

    private DataListener<RoomIdPayload> onLeaveSeat() {
        return (client, payload, ackRequest) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) { ackFail(ackRequest, "Not authenticated"); return; }
                int idx = state.clearUserFromRoom(payload.getRoomId(), user.getId());
                if (idx == -1) {
                    if (ackRequest.isAckRequested()) {
                        Map<String, Object> res = new LinkedHashMap<>();
                        res.put("success", true);
                        res.put("seats", state.getSeats(payload.getRoomId()));
                        ackRequest.sendAckData(res);
                    }
                    return;
                }
                memberRepository.findByRoomIdAndUserId(payload.getRoomId(), user.getId())
                        .filter(m -> m.getLeftAt() == null)
                        .ifPresent(m -> { m.setRole(MemberRole.LISTENER); memberRepository.save(m); });

                Seat[] seats = state.getSeats(payload.getRoomId());
                Map<String, Object> seatsMsg = new LinkedHashMap<>();
                seatsMsg.put("roomId", payload.getRoomId());
                seatsMsg.put("seats", seats);
                seatsMsg.put("blockedSeats", state.getBlocked(payload.getRoomId()));
                server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:seats-update", seatsMsg);

                if (ackRequest.isAckRequested()) {
                    Map<String, Object> res = new LinkedHashMap<>();
                    res.put("success", true);
                    res.put("seats", seats);
                    ackRequest.sendAckData(res);
                }
            } catch (Exception e) {
                log.error("audio:leave-seat error", e);
                ackFail(ackRequest, "Failed to leave seat");
            }
        };
    }

    private DataListener<RemoveFromSeatPayload> onRemoveFromSeat() {
        return (client, payload, ackRequest) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) { ackFail(ackRequest, "Not authenticated"); return; }
                AudioRoom room = audioRoomRepository.findById(payload.getRoomId()).orElse(null);
                if (room == null) { ackFail(ackRequest, "Room not found"); return; }
                if (!perms.isManager(room, user.getId())) {
                    ackFail(ackRequest, "Only the host or an admin can remove someone from a seat");
                    return;
                }
                if (!user.getId().equals(payload.getUserId()) && !perms.canRemove(room, user.getId(), payload.getUserId())) {
                    ackFail(ackRequest, "You can't remove the host or another admin from a seat");
                    return;
                }

                int idx = state.clearUserFromRoom(payload.getRoomId(), payload.getUserId());
                if (idx == -1) {
                    if (ackRequest.isAckRequested()) {
                        Map<String, Object> res = new LinkedHashMap<>();
                        res.put("success", true);
                        res.put("seats", state.getSeats(payload.getRoomId()));
                        ackRequest.sendAckData(res);
                    }
                    return;
                }
                memberRepository.findByRoomIdAndUserId(payload.getRoomId(), payload.getUserId())
                        .filter(m -> m.getLeftAt() == null)
                        .ifPresent(m -> { m.setRole(MemberRole.LISTENER); m.setMuted(true); memberRepository.save(m); });

                Seat[] seats = state.getSeats(payload.getRoomId());
                Map<String, Object> seatsMsg = new LinkedHashMap<>();
                seatsMsg.put("roomId", payload.getRoomId());
                seatsMsg.put("seats", seats);
                seatsMsg.put("blockedSeats", state.getBlocked(payload.getRoomId()));
                server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:seats-update", seatsMsg);

                Map<String, Object> removed = new LinkedHashMap<>();
                removed.put("roomId", payload.getRoomId());
                server.getRoomOperations("user:" + payload.getUserId()).sendEvent("audio:removed-from-seat", removed);

                if (ackRequest.isAckRequested()) {
                    Map<String, Object> res = new LinkedHashMap<>();
                    res.put("success", true);
                    res.put("seats", seats);
                    ackRequest.sendAckData(res);
                }
            } catch (Exception e) {
                log.error("audio:remove-from-seat error", e);
                ackFail(ackRequest, "Failed to remove from seat");
            }
        };
    }

    /**
     * Host or admin (an admin can't remove the host or another admin): fully removes someone from the room (not just their seat) — they stop
     * being an active member entirely, unlike audio:remove-from-seat which only demotes
     * them back to LISTENER. They CAN rejoin afterwards (this isn't a ban), matching the
     * simple "kick" behavior described for this app rather than a permanent block.
     */
    private DataListener<RemoveFromSeatPayload> onKickMember(boolean block) {
        return (client, payload, ackRequest) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) { ackFail(ackRequest, "Not authenticated"); return; }
                AudioRoom room = audioRoomRepository.findById(payload.getRoomId()).orElse(null);
                if (room == null) { ackFail(ackRequest, "Room not found"); return; }
                if (!perms.isManager(room, user.getId())) {
                    ackFail(ackRequest, "Only the host or an admin can remove someone from the room");
                    return;
                }
                if (room.getHost().getId().equals(payload.getUserId())) {
                    ackFail(ackRequest, "The host can't be removed");
                    return;
                }
                if (!perms.canRemove(room, user.getId(), payload.getUserId())) {
                    ackFail(ackRequest, "Only the host can remove another admin");
                    return;
                }

                if (block && !blockRepository.existsByRoomIdAndUserId(payload.getRoomId(), payload.getUserId())) {
                    // blacklist first: from now on they can't rejoin this room
                    com.commengine.entity.AudioRoomBlock b = new com.commengine.entity.AudioRoomBlock();
                    b.setRoomId(payload.getRoomId());
                    b.setUserId(payload.getUserId());
                    b.setBlockedBy(user.getId());
                    blockRepository.save(b);
                }

                int seatIdx = state.clearUserFromRoom(payload.getRoomId(), payload.getUserId());
                state.getMembers(payload.getRoomId()).remove(payload.getUserId());
                state.resetGifts(payload.getRoomId(), payload.getUserId());

                memberRepository.findByRoomIdAndUserId(payload.getRoomId(), payload.getUserId())
                        .filter(m -> m.getLeftAt() == null)
                        .ifPresent(m -> { m.setLeftAt(Instant.now()); memberRepository.save(m); });

                if (seatIdx != -1) {
                    Map<String, Object> seatsMsg = new LinkedHashMap<>();
                    seatsMsg.put("roomId", payload.getRoomId());
                    seatsMsg.put("seats", state.getSeats(payload.getRoomId()));
                    seatsMsg.put("blockedSeats", state.getBlocked(payload.getRoomId()));
                    server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:seats-update", seatsMsg);
                }

                Map<String, Object> leftMsg = new LinkedHashMap<>();
                leftMsg.put("roomId", payload.getRoomId());
                leftMsg.put("userId", payload.getUserId());
                server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:member-left", leftMsg);
                broadcastMemberCount(server, payload.getRoomId());

                // Personal notification so the kicked user's own client can show an
                // alert and navigate out of the room screen (they stay connected to
                // the socket server overall — only removed from this specific room).
                Map<String, Object> kicked = new LinkedHashMap<>();
                kicked.put("roomId", payload.getRoomId());
                kicked.put("blocked", block);
                server.getRoomOperations("user:" + payload.getUserId()).sendEvent("audio:kicked", kicked);

                ackOk(ackRequest);
            } catch (Exception e) {
                log.error("audio:kick/block-member error", e);
                ackFail(ackRequest, block ? "Failed to block from room" : "Failed to remove from room");
            }
        };
    }

    private DataListener<ToggleMutePayload> onToggleMute() {
        return (client, payload, ack) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) return;
                boolean isMuted = Boolean.TRUE.equals(payload.getIsMuted());

                memberRepository.findByRoomIdAndUserId(payload.getRoomId(), user.getId())
                        .filter(m -> m.getLeftAt() == null)
                        .ifPresent(m -> { m.setMuted(isMuted); memberRepository.save(m); });

                Seat[] seats = state.getSeats(payload.getRoomId());
                int idx = state.findSeatIndexByUser(payload.getRoomId(), user.getId());
                if (idx != -1) seats[idx].isMuted = isMuted;

                Map<String, Object> changed = new LinkedHashMap<>();
                changed.put("roomId", payload.getRoomId());
                changed.put("userId", user.getId());
                changed.put("isMuted", isMuted);
                server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:member-mute-changed", changed);

                if (idx != -1) {
                    Map<String, Object> seatsMsg = new LinkedHashMap<>();
                    seatsMsg.put("roomId", payload.getRoomId());
                    seatsMsg.put("seats", seats);
                    seatsMsg.put("blockedSeats", state.getBlocked(payload.getRoomId()));
                    server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:seats-update", seatsMsg);
                }
            } catch (Exception e) {
                log.error("audio:toggle-mute error", e);
            }
        };
    }

    private DataListener<SpeakingPayload> onSpeaking() {
        return (client, payload, ack) -> {
            User user = userResolver.currentUser(client);
            if (user == null) return;
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("roomId", payload.getRoomId());
            data.put("userId", user.getId());
            data.put("isSpeaking", Boolean.TRUE.equals(payload.getIsSpeaking()));
            server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:speaking", client, data);
        };
    }

    private record MusicPlayer(String userId, java.util.UUID sessionId) {}

    /** Who is playing room music right now (live only). */
    private final Map<String, MusicPlayer> musicByRoom = new java.util.concurrent.ConcurrentHashMap<>();

    private static Map<String, Object> musicMessage(String roomId, String userId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("roomId", roomId);
        data.put("userId", userId); // null = the music stopped
        return data;
    }

    /** Host / admin started or stopped music: everyone shows a note on that person's seat. */
    private DataListener<MusicPayload> onMusic() {
        return (client, payload, ack) -> {
            User user = userResolver.currentUser(client);
            if (user == null || payload.getRoomId() == null) return;
            String roomId = payload.getRoomId();
            if (Boolean.TRUE.equals(payload.getPlaying())) {
                AudioRoom room = audioRoomRepository.findById(roomId).orElse(null);
                if (room == null || !perms.isManager(room, user.getId())) return;
                musicByRoom.put(roomId, new MusicPlayer(user.getId(), client.getSessionId()));
                server.getRoomOperations("audio-room:" + roomId).sendEvent("audio:music", musicMessage(roomId, user.getId()));
            } else {
                MusicPlayer current = musicByRoom.get(roomId);
                if (current == null || !current.userId().equals(user.getId())) return;
                musicByRoom.remove(roomId);
                server.getRoomOperations("audio-room:" + roomId).sendEvent("audio:music", musicMessage(roomId, null));
            }
        };
    }

    private final Map<String, Long> lastEmojiAt = new java.util.concurrent.ConcurrentHashMap<>();

    /** A moving emoji on the sender's seat. Seated users only, at most one a second. */
    private DataListener<EmojiPayload> onSendEmoji() {
        return (client, payload, ack) -> {
            User user = userResolver.currentUser(client);
            if (user == null || payload.getRoomId() == null || payload.getEmojiId() == null) return;
            if (!payload.getEmojiId().matches("[0-9a-f]{4,6}(_[0-9a-f]{4,6}){0,6}")) return;
            if (state.findSeatIndexByUser(payload.getRoomId(), user.getId()) == -1) return;
            long now = System.currentTimeMillis();
            Long last = lastEmojiAt.put(user.getId(), now);
            if (last != null && now - last < 1000) return;

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("roomId", payload.getRoomId());
            data.put("userId", user.getId());
            data.put("emojiId", payload.getEmojiId());
            server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:emoji", data);
        };
    }

    private DataListener<TextPayload> onSendChat() {
        return (client, payload, ackRequest) -> {
            User user = userResolver.currentUser(client);
            if (user == null) { ackFail(ackRequest, "Not authenticated"); return; }
            if (isGhost(user)) {
                ackFail(ackRequest, "Ghost mode is listen only");
                return;
            }
            if (payload.getText() == null || payload.getText().isBlank()) {
                ackFail(ackRequest, "text is required");
                return;
            }
            String text = payload.getText().trim();
            if (text.length() > 300) text = text.substring(0, 300);

            Map<String, Object> chatMessage = new LinkedHashMap<>();
            chatMessage.put("id", System.currentTimeMillis() + "-" + user.getId());
            chatMessage.put("roomId", payload.getRoomId());
            chatMessage.put("text", text);
            chatMessage.put("user", flair.brief(user)); // brief + level + badges
            chatMessage.put("createdAt", Instant.now().toString());

            server.getRoomOperations("audio-room:" + payload.getRoomId()).sendEvent("audio:new-chat", chatMessage);

            if (ackRequest.isAckRequested()) {
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("success", true);
                res.put("chatMessage", chatMessage);
                ackRequest.sendAckData(res);
            }
        };
    }

    /** Host / room admin wipes the room chat on everyone's screen. Chat is never stored, so there is nothing to delete. */
    private DataListener<RoomIdPayload> onClearChat() {
        return (client, payload, ackRequest) -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) { ackFail(ackRequest, "Not authenticated"); return; }
                AudioRoom room = payload.getRoomId() == null ? null : audioRoomRepository.findById(payload.getRoomId()).orElse(null);
                if (room == null) { ackFail(ackRequest, "Room not found"); return; }
                if (!perms.isManager(room, user.getId())) {
                    ackFail(ackRequest, "Only the host or an admin can clear the chat");
                    return;
                }

                Map<String, Object> cleared = new LinkedHashMap<>();
                cleared.put("roomId", room.getId());
                server.getRoomOperations("audio-room:" + room.getId()).sendEvent("audio:chat-cleared", cleared);

                if (ackRequest.isAckRequested()) {
                    Map<String, Object> res = new LinkedHashMap<>();
                    res.put("success", true);
                    ackRequest.sendAckData(res);
                }
            } catch (Exception e) {
                log.error("audio:clear-chat error", e);
                ackFail(ackRequest, "Couldn't clear the chat");
            }
        };
    }

    private DisconnectListener disconnectCleanup() {
        return client -> {
            try {
                User user = userResolver.currentUser(client);
                if (user == null) return;
                presence.handleDisconnect(user.getId(), client.getSessionId());
            } catch (Exception e) {
                log.error("disconnect cleanup error", e);
            }
        };
    }

    @Transactional
    void upsertMember(AudioRoom room, User user, MemberRole role, boolean muted) {
        AudioRoomMember member = memberRepository.findByRoomIdAndUserId(room.getId(), user.getId()).orElse(null);
        if (member == null) {
            member = new AudioRoomMember();
            member.setRoom(room);
            member.setUser(user);
            member.setMuted(muted);
        }
        member.setLeftAt(null);
        member.setRole(role);
        memberRepository.save(member);
    }

    private static void ackFail(AckRequest ackRequest, String message) {
        if (ackRequest.isAckRequested()) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("success", false);
            res.put("message", message);
            ackRequest.sendAckData(res);
        }
    }

    private static void ackOk(AckRequest ackRequest) {
        if (ackRequest.isAckRequested()) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("success", true);
            ackRequest.sendAckData(res);
        }
    }
}