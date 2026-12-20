package com.commengine.service;

import com.commengine.entity.User;
import com.commengine.repository.UserRepository;
import com.commengine.socket.AudioRoomLiveState;
import com.commengine.socket.Seat;
import com.commengine.socket.SocketUserResolver;
import com.commengine.socket.VideoMicState;
import com.corundumstudio.socketio.SocketIOClient;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Pushes a changed name / picture into everything live that holds an old copy: the user cached on each socket,
 * audio room seats, live video mics, and the screens of people in the same rooms ("user:updated").
 * Call it after the change has been committed.
 */
@Service
public class ProfileSyncService {

    private final UserRepository users;
    private final SocketUserResolver socketUsers;
    private final AudioRoomLiveState audioState;
    private final VideoMicState videoMics;
    private final SocketIOServer server;

    public ProfileSyncService(UserRepository users, SocketUserResolver socketUsers, AudioRoomLiveState audioState,
                              VideoMicState videoMics, SocketIOServer server) {
        this.users = users;
        this.socketUsers = socketUsers;
        this.audioState = audioState;
        this.videoMics = videoMics;
        this.server = server;
    }

    public void profileChanged(String userId) {
        User u = users.findById(userId).orElse(null);
        if (u == null) return;
        socketUsers.refreshClients(server, u);

        audioState.allSeats().forEach((roomId, seats) -> {
            boolean changed = false;
            synchronized (audioState) {
                for (Seat seat : seats) {
                    if (seat != null && userId.equals(seat.userId)) {
                        seat.name = u.getName();
                        seat.avatarUrl = u.getAvatarUrl();
                        seat.avatarVideoUrl = u.activeAvatarVideoUrl();
                        changed = true;
                    }
                }
            }
            if (!changed) return;
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("roomId", roomId);
            msg.put("seats", seats);
            msg.put("blockedSeats", audioState.getBlocked(roomId));
            server.getRoomOperations("audio-room:" + roomId).sendEvent("audio:seats-update", msg);
        });

        videoMics.updateProfile(userId, u.getName(), u.getAvatarUrl());

        // tell the rooms this person is connected to right now
        Set<String> rooms = new HashSet<>();
        for (SocketIOClient c : server.getRoomOperations("user:" + userId).getClients()) {
            for (String r : c.getAllRooms()) {
                if (r.startsWith("audio-room:") || r.startsWith("video-room:")) rooms.add(r);
            }
        }
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("userId", userId);
        event.put("name", u.getName());
        event.put("avatarUrl", u.getAvatarUrl());
        rooms.forEach(r -> server.getRoomOperations(r).sendEvent("user:updated", event));
    }
}
