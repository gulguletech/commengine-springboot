package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.dto.TeamRequests;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.CloudinaryService;
import com.commengine.service.OfficialMessageService;
import com.commengine.service.TeamService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/** App: the invitation inbox (everyone) + roles + image upload for the Invite Agency form (super admins and BDs). */
@RestController
@RequestMapping("/api/team")
public class TeamController {

    private static final long MAX_BYTES = 5L * 1024 * 1024;

    private final TeamService team;
    private final CloudinaryService cloudinary;

    private final OfficialMessageService official;

    public TeamController(TeamService team, CloudinaryService cloudinary, OfficialMessageService official) {
        this.official = official;
        this.team = team;
        this.cloudinary = cloudinary;
    }

    /** { isSuperAdmin, isBd, pendingInvitations }: what this person can open. */
    @GetMapping("/roles")
    public Object roles(@CurrentUser User user) {
        return ApiResponse.ok(team.roles(user));
    }

    @GetMapping("/inbox")
    public Object inbox(@CurrentUser User user) {
        return ApiResponse.ok(Map.of("invitations", team.inbox(user), "messages", official.inbox(user)));
    }

    /** Body: { "text": "..." } - a message from the user to the MachaMachi Team. */
    @PostMapping("/inbox/messages")
    public Object writeToTeam(@CurrentUser User user, @RequestBody Map<String, String> body) {
        return ApiResponse.ok(official.receive(user, body.get("text")), "Message sent");
    }

    /** The app calls this once the inbox is on screen. */
    @PostMapping("/inbox/read")
    public Object markRead(@CurrentUser User user) {
        official.markRead(user);
        return ApiResponse.ok(Map.of("read", true));
    }

    /** { pending, latestText, latestAt } for the Messages tab row. */
    @GetMapping("/inbox/summary")
    public Object summary(@CurrentUser User user, @RequestParam(defaultValue = "false") boolean messages) {
        // older app builds can't open messages, so they must not get a badge they can never clear
        if (!messages) return ApiResponse.ok(team.inboxSummary(user));
        Map<String, Object> m = new java.util.LinkedHashMap<>(team.inboxSummary(user));
        var latest = official.inbox(user).stream().findFirst().orElse(null);
        m.put("pending", ((Number) m.get("pending")).longValue() + official.unread(user));
        if (latest != null && (m.get("latestAt") == null
                || ((java.time.Instant) latest.get("createdAt")).isAfter((java.time.Instant) m.get("latestAt")))) {
            m.put("latestText", latest.get("text"));
            m.put("latestAt", latest.get("createdAt"));
        }
        return ApiResponse.ok(m);
    }

    @PostMapping("/inbox/{source}/{id}/respond")
    public Object respond(@CurrentUser User user, @PathVariable String source, @PathVariable String id, @RequestBody TeamRequests.Respond body) {
        Map<String, Object> res = team.respond(user, source, id, body.isAccept());
        return ApiResponse.ok(res, Boolean.TRUE.equals(res.get("joined")) ? "Accepted" : "Declined");
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object upload(@CurrentUser User user, @RequestParam("file") MultipartFile file) {
        if (!team.canInvite(user)) throw ApiException.forbidden("Not allowed");
        String type = file.getContentType() == null ? "" : file.getContentType();
        if (!(type.equals("image/png") || type.equals("image/jpeg") || type.equals("image/webp"))) throw ApiException.unprocessable("Use a PNG, JPG or WebP image");
        if (file.isEmpty() || file.getSize() > MAX_BYTES) throw ApiException.unprocessable("The image must be under 5 MB");
        CloudinaryService.MediaResult up = cloudinary.uploadMedia(file, "commengine/team", "image");
        return ApiResponse.ok(Map.of("url", up.url()));
    }
}
