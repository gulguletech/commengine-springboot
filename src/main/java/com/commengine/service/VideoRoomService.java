package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.CreateVideoRoomRequest;
import com.commengine.dto.DtoMapper;
import com.commengine.entity.RoomStatus;
import com.commengine.entity.User;
import com.commengine.entity.VideoRoom;
import com.commengine.entity.VideoRoomComment;
import com.commengine.entity.VideoRoomViewer;
import com.commengine.repository.VideoRoomCommentRepository;
import com.commengine.repository.VideoRoomRepository;
import com.commengine.repository.VideoRoomViewerRepository;
import com.commengine.socket.VideoMicState;
import com.commengine.util.AgoraUidUtil;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
// See AudioRoomService for why this class-level readOnly transaction is required
// (open-in-view=false + lazy relations mapped by DtoMapper after the repository call).
@Transactional(readOnly = true)
public class VideoRoomService {

    private final VideoRoomRepository roomRepository;
    private final VideoRoomViewerRepository viewerRepository;
    private final VideoRoomCommentRepository commentRepository;
    private final AgoraService agoraService;
    private final SocketIOServer socketIOServer;
    private final RoomPresenceService presence;
    private final VideoMicState micState;
    private final UserFlairService flair;
    private final VideoPkService videoPk;
    private final com.commengine.socket.VideoChatBlocks chatBlocks;
    @org.springframework.beans.factory.annotation.Autowired
    private PushService push;
    @org.springframework.beans.factory.annotation.Autowired
    private HostEligibility hostEligibility;

    public VideoRoomService(VideoRoomRepository roomRepository, VideoRoomViewerRepository viewerRepository,
                            VideoRoomCommentRepository commentRepository, AgoraService agoraService,
                            SocketIOServer socketIOServer, RoomPresenceService presence,
                            VideoMicState micState, UserFlairService flair, VideoPkService videoPk,
                            com.commengine.socket.VideoChatBlocks chatBlocks) {
        this.chatBlocks = chatBlocks;
        this.videoPk = videoPk;
        this.flair = flair;
        this.micState = micState;
        this.roomRepository = roomRepository;
        this.viewerRepository = viewerRepository;
        this.commentRepository = commentRepository;
        this.agoraService = agoraService;
        this.socketIOServer = socketIOServer;
        this.presence = presence;
    }

    @Transactional
    public Map<String, Object> goLive(User host, CreateVideoRoomRequest req) {
        hostEligibility.requireAgencyMember(host);
        VideoRoom room = new VideoRoom();
        room.setTitle(req.getTitle());
        room.setCoverUrl(req.getCoverUrl());
        room.setCategory(com.commengine.util.Catalog.category(req.getCategory()));
        room.setLanguage(host.getLanguage());
        room.setLanguages(com.commengine.util.Catalog.joinLanguages(host.languageList()));
        room.setChannelName("video-" + UUID.randomUUID());
        room.setHost(host);
        roomRepository.save(room);
        push.roomOnline(host, "video", room.getId(), room.getTitle());

        long uidNum = AgoraUidUtil.deriveAgoraUid(host.getId());
        Map<String, Object> rtc = agoraService.generateRtcToken(room.getChannelName(), uidNum, "publisher");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("room", DtoMapper.videoRoom(room));
        data.put("rtc", rtc);
        data.put("hostUid", uidNum);
        presence.leaveOthers(host.getId(), "video", room.getId());
        presence.hostStarted(host.getId(), "VIDEO", room.getId()); // agency working time
        return data;
    }

    public Map<String, Object> listLive() {
        List<VideoRoom> rooms = roomRepository.findByStatusOrderByCreatedAtDesc(RoomStatus.ACTIVE);
        return Map.of("rooms", rooms.stream().map(DtoMapper::videoRoom).collect(Collectors.toList()));
    }

    public Map<String, Object> getRoom(String id) {
        VideoRoom room = findRoomOrThrow(id);
        return Map.of("room", DtoMapper.videoRoom(room));
    }

    @Transactional
    public Map<String, Object> joinRoom(User user, String id) {
        VideoRoom room = roomRepository.findById(id).orElse(null);
        if (room == null || room.getStatus() != RoomStatus.ACTIVE) {
            throw ApiException.notFound("Live room not found or ended");
        }

        boolean isHost = room.getHost().getId().equals(user.getId());
        String role = isHost ? "publisher" : "subscriber";
        long uidNum = AgoraUidUtil.deriveAgoraUid(user.getId());
        Map<String, Object> rtc = agoraService.generateRtcToken(room.getChannelName(), uidNum, role);

        // one room at a time (must run before we register this user as a viewer here)
        presence.leaveOthers(user.getId(), "video", id);
        if (isHost) presence.hostStarted(user.getId(), "VIDEO", id); // agency working time

        if (!isHost) {
            VideoRoomViewer viewer = viewerRepository.findByRoomIdAndUserId(id, user.getId()).orElse(null);
            if (viewer == null) {
                viewer = new VideoRoomViewer();
                viewer.setRoom(room);
                viewer.setUser(user);
                viewerRepository.save(viewer);
            } else if (viewer.getLeftAt() != null) {
                viewer.setLeftAt(null);
                viewerRepository.save(viewer);
            }
            long count = viewerRepository.countByRoomIdAndLeftAtIsNull(id);
            room.setViewerCount((int) count);
            roomRepository.save(room);
            presence.broadcastViewerCount(id, count);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("room", DtoMapper.videoRoom(room));
        data.put("rtc", rtc);
        // viewers need the host's Agora uid to tell the host's picture from the mic guest's
        data.put("hostUid", AgoraUidUtil.deriveAgoraUid(room.getHost().getId()));
        return data;
    }

    /** Who is watching right now: the "invite to mic" picker (host) and the gift recipient list (everyone in the live). */
    public Map<String, Object> getViewers(User caller, String id) {
        VideoRoom room = findRoomOrThrow(id);
        boolean isHost = room.getHost().getId().equals(caller.getId());
        boolean isWatching = viewerRepository.findByRoomIdAndUserId(id, caller.getId()).filter(v -> v.getLeftAt() == null).isPresent();
        if (!isHost && !isWatching) {
            throw ApiException.forbidden("Join the live to see who is watching");
        }
        List<Map<String, Object>> viewers = viewerRepository.findActiveWithUser(id).stream()
                .map(v -> DtoMapper.userBrief(v.getUser()))
                .collect(Collectors.toList());
        return Map.of("viewers", viewers);
    }

    @Transactional
    public void leaveRoom(User user, String id) {
        presence.leaveVideoRoom(user.getId(), id);
    }

    @Transactional
    public void endLive(User host, String id) {
        VideoRoom room = findRoomOrThrow(id);
        if (!room.getHost().getId().equals(host.getId())) {
            throw ApiException.forbidden("Only the host can end the stream");
        }

        videoPk.roomClosed(room.getId()); // a PK running in this live is over

        // Notify everyone still connected BEFORE the data disappears underneath them.
        socketIOServer.getRoomOperations("video-room:" + room.getId()).sendEvent("video:room-ended", Map.of("roomId", room.getId()));

        // A stream that has ended has no further use — hard-delete it and everything
        // tied to it (viewers, comments) instead of soft-marking it ENDED and leaving
        // the rows around forever with nothing in the app ever reading them again.
        micState.clearRoom(id);
        chatBlocks.clearRoom(id);
        commentRepository.deleteAllByRoomId(id);
        viewerRepository.deleteAllByRoomId(id);
        roomRepository.delete(room);
    }

    public Map<String, Object> getComments(String id, Integer limitParam) {
        int limit = Math.min(limitParam == null ? 50 : limitParam, 200);
        List<VideoRoomComment> comments = commentRepository.findByRoomIdOrderByCreatedAtDesc(id, PageRequest.of(0, limit));
        Map<String, Map<String, Object>> cache = UserFlairService.newCache();
        List<Map<String, Object>> shaped = comments.stream()
                .map(c -> DtoMapper.videoRoomComment(c, flair.brief(c.getUser(), cache)))
                .collect(Collectors.toList());
        Collections.reverse(shaped);
        return Map.of("comments", shaped);
    }

    @Transactional
    public Map<String, Object> postComment(User user, String id, String text) {
        VideoRoom room = roomRepository.findById(id).orElse(null);
        if (room == null || room.getStatus() != RoomStatus.ACTIVE) {
            throw ApiException.notFound("Live room not found or ended");
        }
        if (chatBlocks.isBlocked(id, user.getId())) {
            throw ApiException.forbidden(com.commengine.socket.VideoChatBlocks.MESSAGE);
        }
        VideoRoomComment comment = new VideoRoomComment();
        comment.setRoom(room);
        comment.setUser(user);
        comment.setText(text);
        commentRepository.save(comment);

        Map<String, Object> commentJson = DtoMapper.videoRoomComment(comment, flair.brief(user));
        socketIOServer.getRoomOperations("video-room:" + room.getId()).sendEvent("video:new-comment", commentJson);

        return Map.of("comment", commentJson);
    }

    private VideoRoom findRoomOrThrow(String id) {
        return roomRepository.findById(id).orElseThrow(() -> ApiException.notFound("Room not found"));
    }
}