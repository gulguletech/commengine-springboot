package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.security.AdminAuthInterceptor;
import com.commengine.service.OfficialMessageService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Admin: messages sent to the app inbox as the MachaMachi Team. */
@RestController
@RequestMapping("/api/admin/official-messages")
public class AdminOfficialMessageController {

    private final OfficialMessageService official;

    public AdminOfficialMessageController(OfficialMessageService official) {
        this.official = official;
    }

    /** userId empty = the messages sent to everyone. */
    @GetMapping
    public Object list(@RequestParam(required = false) String userId) {
        return ApiResponse.ok(Map.of("items", official.sent(userId)));
    }

    @GetMapping("/threads")
    public Object threads() {
        return ApiResponse.ok(Map.of("items", official.threads()));
    }

    /** The admin has opened this user's conversation. */
    @PostMapping("/seen/{userId}")
    public Object seen(@PathVariable String userId) {
        official.markSeen(userId);
        return ApiResponse.ok(Map.of("seen", true));
    }

    /** Body: { "userId": "..." (leave out for everyone), "text": "..." } */
    @PostMapping
    public Object send(@RequestBody Map<String, String> body, HttpServletRequest request) {
        return ApiResponse.ok(official.send(body.get("userId"), body.get("text"),
                AdminAuthInterceptor.current(request).getUsername()), "Message sent");
    }

    @DeleteMapping("/{id}")
    public Object delete(@PathVariable String id) {
        official.delete(id);
        return ApiResponse.ok(Map.of("deleted", true), "Message deleted");
    }
}
