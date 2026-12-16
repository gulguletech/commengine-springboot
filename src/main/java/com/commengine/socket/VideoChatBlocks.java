package com.commengine.socket;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who the host has stopped from sending messages, per live. Plain memory like VideoMicState: a block lasts for that
 * live only (every new live has a new id). A server restart forgets it.
 */
@Component
public class VideoChatBlocks {

    public static final String MESSAGE = "The host has blocked you from sending messages in this live";

    private final Map<String, Set<String>> blocked = new ConcurrentHashMap<>();

    public void set(String roomId, String userId, boolean block) {
        if (block) {
            blocked.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(userId);
            return;
        }
        Set<String> people = blocked.get(roomId);
        if (people != null) people.remove(userId);
    }

    public boolean isBlocked(String roomId, String userId) {
        return roomId != null && blocked.getOrDefault(roomId, Set.of()).contains(userId);
    }

    public List<String> list(String roomId) {
        return new ArrayList<>(blocked.getOrDefault(roomId, Set.of()));
    }

    public void clearRoom(String roomId) {
        blocked.remove(roomId);
    }
}
