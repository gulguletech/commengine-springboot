package com.commengine.service;

import com.commengine.dto.DtoMapper;
import com.commengine.entity.User;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The small user card sent with room chat messages and live comments: the usual brief (id, name, avatar, frame,
 * bubble) plus the sender's level and every active badge, so the app can show them next to the name.
 */
@Service
public class UserFlairService {

    private final LevelService levelService;
    private final BadgeService badgeService;

    public UserFlairService(LevelService levelService, BadgeService badgeService) {
        this.levelService = levelService;
        this.badgeService = badgeService;
    }

    public Map<String, Object> brief(User u) {
        if (u == null) return null;
        Map<String, Object> m = new LinkedHashMap<>(DtoMapper.userBrief(u));
        m.put("level", levelService.levelOf(u.getId()));
        m.put("badges", badgeService.activeOf(u.getId()));
        return m;
    }

    /** Same as brief(u) but looks each person up once per call (a chat history repeats the same senders). */
    public Map<String, Object> brief(User u, Map<String, Map<String, Object>> cache) {
        if (u == null) return null;
        return cache.computeIfAbsent(u.getId(), id -> brief(u));
    }

    public static Map<String, Map<String, Object>> newCache() {
        return new HashMap<>();
    }
}
