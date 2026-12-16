package com.commengine.socket;

import com.commengine.dto.DtoMapper;
import com.commengine.entity.User;
import com.commengine.util.AgoraUidUtil;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * In-memory "mic" state of every live video room.
 *
 * The mic has up to {@link #MAX_GUESTS} guest slots: the host + up to 5 viewers share the screen (1..6 tiles).
 *  - holders  : the viewers currently on the mic, in the order they joined (at most MAX_GUESTS per room)
 *  - requests : viewers who asked the host for the mic, oldest first
 *  - invites  : viewers the host invited and who have not answered yet
 *
 * It is plain memory on purpose (like AudioRoomLiveState): the mic only makes sense while the stream is running.
 */
@Component
public class VideoMicState {

    private final SocketIOServer server;

    /** Host + 5 guests = 6 tiles on screen. */
    public static final int MAX_GUESTS = 5;

    private final Map<String, LinkedHashMap<String, Map<String, Object>>> holders = new HashMap<>();
    private final Map<String, LinkedHashMap<String, Map<String, Object>>> requests = new HashMap<>();
    private final Map<String, Set<String>> invites = new HashMap<>();

    public VideoMicState(SocketIOServer server) {
        this.server = server;
    }

    // ------------------------------------------------------------------ queries

    /** Everyone on the mic right now, oldest first. */
    public synchronized List<Map<String, Object>> holderList(String roomId) {
        LinkedHashMap<String, Map<String, Object>> h = holders.get(roomId);
        return h == null ? new ArrayList<>() : new ArrayList<>(h.values());
    }

    public synchronized int holderCount(String roomId) {
        LinkedHashMap<String, Map<String, Object>> h = holders.get(roomId);
        return h == null ? 0 : h.size();
    }

    public synchronized boolean isFull(String roomId) {
        return holderCount(roomId) >= MAX_GUESTS;
    }

    public synchronized boolean isHolder(String roomId, String userId) {
        LinkedHashMap<String, Map<String, Object>> h = holders.get(roomId);
        return h != null && h.containsKey(userId);
    }

    public synchronized List<Map<String, Object>> requestList(String roomId) {
        LinkedHashMap<String, Map<String, Object>> r = requests.get(roomId);
        return r == null ? new ArrayList<>() : new ArrayList<>(r.values());
    }

    public synchronized boolean hasRequest(String roomId, String userId) {
        LinkedHashMap<String, Map<String, Object>> r = requests.get(roomId);
        return r != null && r.containsKey(userId);
    }

    public synchronized boolean hasInvite(String roomId, String userId) {
        Set<String> s = invites.get(roomId);
        return s != null && s.contains(userId);
    }

    // ------------------------------------------------------------------ mutations (all return whether something changed)

    public synchronized void addRequest(String roomId, User user) {
        requests.computeIfAbsent(roomId, k -> new LinkedHashMap<>()).put(user.getId(), DtoMapper.userBrief(user));
    }

    public synchronized boolean removeRequest(String roomId, String userId) {
        LinkedHashMap<String, Map<String, Object>> r = requests.get(roomId);
        return r != null && r.remove(userId) != null;
    }

    public synchronized void addInvite(String roomId, String userId) {
        invites.computeIfAbsent(roomId, k -> new HashSet<>()).add(userId);
    }

    public synchronized boolean removeInvite(String roomId, String userId) {
        Set<String> s = invites.get(roomId);
        return s != null && s.remove(userId);
    }

    /**
     * Puts {@code user} on the mic if there is a free slot (or they are already on it). Returns false when the mic is
     * full. Only THIS user's pending request / invite is cleared - the other viewers keep waiting for a free slot.
     */
    public synchronized boolean grant(String roomId, User user) {
        LinkedHashMap<String, Map<String, Object>> cur = holders.computeIfAbsent(roomId, k -> new LinkedHashMap<>());
        if (!cur.containsKey(user.getId()) && cur.size() >= MAX_GUESTS) return false;
        Map<String, Object> holder = DtoMapper.userBrief(user);
        holder.put("agoraUid", AgoraUidUtil.deriveAgoraUid(user.getId()));
        cur.put(user.getId(), holder);

        LinkedHashMap<String, Map<String, Object>> r = requests.get(roomId);
        if (r != null) r.remove(user.getId());
        Set<String> inv = invites.get(roomId);
        if (inv != null) inv.remove(user.getId());
        return true;
    }

    /** Frees the slot of {@code userId} if they hold one. */
    public synchronized boolean release(String roomId, String userId) {
        LinkedHashMap<String, Map<String, Object>> h = holders.get(roomId);
        if (h == null || h.remove(userId) == null) return false;
        if (h.isEmpty()) holders.remove(roomId);
        return true;
    }

    public synchronized void clearRoom(String roomId) {
        holders.remove(roomId);
        requests.remove(roomId);
        invites.remove(roomId);
    }

    /** New name / picture for someone on a mic (or waiting for one). */
    public void updateProfile(String userId, String name, String avatarUrl) {
        List<String> changed = new ArrayList<>();
        synchronized (this) {
            for (Map<String, LinkedHashMap<String, Map<String, Object>>> all : List.of(holders, requests)) {
                all.forEach((roomId, people) -> {
                    Map<String, Object> p = people.get(userId);
                    if (p == null) return;
                    Map<String, Object> fresh = new LinkedHashMap<>(p); // never edit a map that may be being sent
                    fresh.put("name", name);
                    fresh.put("avatarUrl", avatarUrl);
                    people.put(userId, fresh);
                    if (all == holders) changed.add(roomId);
                });
            }
        }
        changed.forEach(this::broadcastMic);
    }

    // ------------------------------------------------------------------ broadcasting

    public void broadcastMic(String roomId) {
        server.getRoomOperations("video-room:" + roomId).sendEvent("video:mic-update", micMessage(roomId));
    }

    public Map<String, Object> micMessage(String roomId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("roomId", roomId);
        List<Map<String, Object>> list = holderList(roomId);
        m.put("mics", list);
        m.put("mic", list.isEmpty() ? null : list.get(0)); // legacy single-mic clients
        m.put("max", MAX_GUESTS);
        return m;
    }

    public void sendRequestsToHost(String roomId, String hostId) {
        server.getRoomOperations("user:" + hostId).sendEvent("video:mic-requests", requestsMessage(roomId));
    }

    public Map<String, Object> requestsMessage(String roomId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("roomId", roomId);
        m.put("requests", requestList(roomId));
        return m;
    }

    /** A user left the stream (back button, app closed, network lost): free whatever they held or asked for. */
    public void userLeft(String roomId, String userId, String hostId) {
        boolean wasHolder = release(roomId, userId);
        boolean hadRequest = removeRequest(roomId, userId);
        removeInvite(roomId, userId);
        if (wasHolder) broadcastMic(roomId);
        if (hadRequest) sendRequestsToHost(roomId, hostId);
    }
}
