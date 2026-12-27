package com.commengine.service;

import com.commengine.entity.User;
import com.commengine.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Phone notifications through Expo's push service (no Firebase code on the server). The app registers its Expo push
 * token once after login; every send here is fire-and-forget on a small background pool, so a problem here can never
 * break a message, a follow or a room start.
 */
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);
    private static final String EXPO_URL = "https://exp.host/--/api/v2/push/send";
    private static final int BATCH = 100;               // Expo accepts up to 100 messages per request
    private static final long ROOM_COOLDOWN_MS = 30 * 60 * 1000L; // everyone is told, so one host can only alert once per 30 minutes

    private final UserRepository users;
    private final RestClient http = RestClient.create();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "push-sender");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Long> lastRoomPush = new ConcurrentHashMap<>();

    public PushService(UserRepository users) {
        this.users = users;
    }

    // ------------------------------------------------------------------ token

    public void register(String userId, String token) {
        if (token == null) return;
        token = token.trim();
        boolean expo = token.startsWith("ExponentPushToken[") || token.startsWith("ExpoPushToken[");
        if (!expo || token.length() > 200) return;
        users.clearPushToken(token);          // a phone belongs to one account at a time
        users.setPushToken(userId, token);
    }

    public void unregister(String userId) {
        users.clearPushTokenOf(userId);
    }

    // ------------------------------------------------------------------ sending

    /** One person. Never throws. */
    public void toUser(String userId, String title, String body, Map<String, Object> data) {
        if (userId == null) return;
        toUsers(List.of(userId), title, body, data);
    }

    /** Many people. Never throws. */
    public void toUsers(Collection<String> userIds, String title, String body, Map<String, Object> data) {
        if (userIds == null || userIds.isEmpty()) return;
        List<String> ids = new ArrayList<>(userIds);
        try {
            pool.execute(() -> {
                try {
                    send(ids, title, body, data);
                } catch (Exception e) {
                    log.warn("Push failed: {}", e.toString());
                }
            });
        } catch (Exception e) {
            log.warn("Push could not be queued: {}", e.toString());
        }
    }

    /** A public room just came online: tell everyone except the host. */
    public void roomOnline(User host, String kind, String roomId, String roomTitle) {
        try {
            long now = System.currentTimeMillis();
            Long last = lastRoomPush.get(host.getId());
            if (last != null && now - last < ROOM_COOLDOWN_MS) return;
            lastRoomPush.put(host.getId(), now);
            if (lastRoomPush.size() > 5000) lastRoomPush.values().removeIf(t -> now - t > ROOM_COOLDOWN_MS);

            List<String> everyone = new ArrayList<>(users.idsWithPushToken());
            everyone.remove(host.getId());
            boolean video = "video".equals(kind);
            String title = host.getName() + (video ? " is live now" : " is online");
            String body = roomTitle == null || roomTitle.isBlank() ? "Tap to join" : roomTitle;
            Map<String, Object> data = Map.of("type", "room", "kind", kind, "roomId", roomId);
            for (int i = 0; i < everyone.size(); i += 1000) {
                toUsers(everyone.subList(i, Math.min(everyone.size(), i + 1000)), title, body, data);
            }
        } catch (Exception e) {
            log.warn("Room push failed: {}", e.toString());
        }
    }

    private void send(List<String> ids, String title, String body, Map<String, Object> data) {
        List<Object[]> rows = users.pushTokensOf(ids);
        for (int i = 0; i < rows.size(); i += BATCH) {
            List<Object[]> part = rows.subList(i, Math.min(rows.size(), i + BATCH));
            List<Map<String, Object>> msgs = new ArrayList<>();
            for (Object[] r : part) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("to", r[1]);
                m.put("title", title);
                m.put("body", body);
                m.put("data", data);
                m.put("sound", "default");
                m.put("priority", "high");
                m.put("channelId", "default");
                msgs.add(m);
            }
            JsonNode res = http.post().uri(EXPO_URL)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(msgs)
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode tickets = res == null ? null : res.path("data");
            if (tickets == null || !tickets.isArray()) continue;
            for (int k = 0; k < tickets.size() && k < part.size(); k++) {
                JsonNode t = tickets.get(k);
                if ("error".equals(t.path("status").asText())) log.warn("Expo rejected a push: {}", t);
                if ("error".equals(t.path("status").asText()) && "DeviceNotRegistered".equals(t.path("details").path("error").asText())) {
                    users.clearPushToken((String) part.get(k)[1]); // app was uninstalled: stop sending to it
                }
            }
        }
    }
}
