package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.OfficialMessage;
import com.commengine.entity.OfficialMessageRead;
import com.commengine.entity.User;
import com.commengine.repository.OfficialMessageReadRepository;
import com.commengine.repository.OfficialMessageRepository;
import com.commengine.repository.UserRepository;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Service
public class OfficialMessageService {

    public static final String SENDER = "MachaMachi Team";
    private static final int MAX_LENGTH = 1000;

    private final OfficialMessageRepository messages;
    private final OfficialMessageReadRepository reads;
    private final UserRepository users;
    private final PushService push;
    private final SocketIOServer server;

    public OfficialMessageService(OfficialMessageRepository messages, OfficialMessageReadRepository reads,
                                  UserRepository users, PushService push, SocketIOServer server) {
        this.messages = messages;
        this.reads = reads;
        this.users = users;
        this.push = push;
        this.server = server;
    }

    /** userId null or blank = everyone. Not transactional on purpose: the row is saved before anyone is told. */
    public Map<String, Object> send(String userId, String text, String adminName) {
        String body = text == null ? "" : text.trim();
        if (body.isEmpty()) throw ApiException.badRequest("Write a message");
        if (body.length() > MAX_LENGTH) throw ApiException.badRequest("Keep it under " + MAX_LENGTH + " characters");
        String to = userId == null || userId.isBlank() ? null : userId.trim();
        if (to != null && !users.existsById(to)) throw ApiException.notFound("User not found");

        OfficialMessage m = new OfficialMessage();
        m.setUserId(to);
        m.setText(body);
        m.setSentBy(adminName);
        messages.save(m);

        Map<String, Object> event = Map.of("id", m.getId(), "text", body);
        String preview = body.length() > 120 ? body.substring(0, 120) + "\u2026" : body;
        try {
            if (to == null) server.getBroadcastOperations().sendEvent("official:message", event);
            else server.getRoomOperations("user:" + to).sendEvent("official:message", event);
        } catch (Exception ignored) {
            // saved: the inbox shows it either way
        }
        List<String> ids = to == null ? users.idsWithPushToken() : List.of(to);
        for (int i = 0; i < ids.size(); i += 1000) {
            push.toUsers(ids.subList(i, Math.min(ids.size(), i + 1000)), SENDER, preview, Map.of("type", "official"));
        }
        return json(m);
    }

    /** A user writes to the team. */
    @Transactional
    public Map<String, Object> receive(User user, String text) {
        String body = text == null ? "" : text.trim();
        if (body.isEmpty()) throw ApiException.badRequest("Write a message");
        if (body.length() > MAX_LENGTH) throw ApiException.badRequest("Keep it under " + MAX_LENGTH + " characters");
        Instant hourAgo = Instant.now().minusSeconds(3600);
        if (messages.countByUserIdAndFromUserTrueAndCreatedAtAfter(user.getId(), hourAgo) >= 20) {
            throw ApiException.unprocessable("Too many messages. Please try again later");
        }
        OfficialMessage m = new OfficialMessage();
        m.setUserId(user.getId());
        m.setText(body);
        m.setFromUser(true);
        messages.save(m);
        return json(m);
    }

    /** Admin: users who have written in, newest first. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> threads() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : messages.threads(PageRequest.of(0, 100))) {
            users.findById((String) r[0]).ifPresent(u -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("userId", u.getId());
                m.put("name", u.getName());
                m.put("publicId", u.getPublicId());
                m.put("avatarUrl", u.getAvatarUrl());
                m.put("lastAt", r[1]);
                m.put("unread", r[2]);
                out.add(m);
            });
        }
        return out;
    }

    @Transactional
    public void markSeen(String userId) {
        messages.markSeen(userId);
    }

    /** Admin list: one user's personal messages, or (userId blank) the ones sent to everyone. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> sent(String userId) {
        PageRequest page = PageRequest.of(0, 50);
        List<OfficialMessage> list = userId == null || userId.isBlank()
                ? messages.findByUserIdIsNullOrderByCreatedAtDesc(page)
                : messages.findByUserIdOrderByCreatedAtDesc(userId, page);
        return list.stream().map(OfficialMessageService::json).toList();
    }

    @Transactional
    public void delete(String id) {
        messages.deleteById(id);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> inbox(User user) {
        return messages.forUser(user.getId(), user.getCreatedAt(), PageRequest.of(0, 50))
                .stream().map(OfficialMessageService::json).toList();
    }

    @Transactional(readOnly = true)
    public long unread(User user) {
        Instant after = reads.findById(user.getId()).map(OfficialMessageRead::getReadAt).orElse(Instant.EPOCH);
        return messages.countNewer(user.getId(), user.getCreatedAt(), after);
    }

    @Transactional
    public void markRead(User user) {
        OfficialMessageRead r = reads.findById(user.getId()).orElseGet(OfficialMessageRead::new);
        r.setUserId(user.getId());
        r.setReadAt(Instant.now());
        reads.save(r);
    }

    private static Map<String, Object> json(OfficialMessage m) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", m.getId());
        out.put("text", m.getText());
        out.put("createdAt", m.getCreatedAt());
        out.put("fromUser", m.isFromUser());
        return out;
    }
}
