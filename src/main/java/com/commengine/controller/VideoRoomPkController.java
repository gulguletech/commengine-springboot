package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.dto.VideoPkRequests;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.VideoPkService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** PK battles in live video rooms: host vs host (different lives) or host vs a guest from his own live. */
@RestController
@RequestMapping("/api/rooms/video")
public class VideoRoomPkController {

    private final VideoPkService pk;

    public VideoRoomPkController(VideoPkService pk) {
        this.pk = pk;
    }

    /** The PK running in this live, or {pk: null}. */
    @GetMapping("/{roomId}/pk")
    public Object current(@CurrentUser User user, @PathVariable String roomId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("pk", pk.current(roomId));
        return ApiResponse.ok(data);
    }

    /** Host: other lives that can be challenged. */
    @GetMapping("/{roomId}/pk/candidates")
    public Object candidates(@CurrentUser User user, @PathVariable String roomId) {
        return ApiResponse.ok(Map.of("rooms", pk.candidates(roomId, user)));
    }

    /** Host vs host: challenge another live. Its host gets a popup and has 30 seconds. */
    @PostMapping("/{roomId}/pk/challenges")
    public Object challenge(@CurrentUser User user, @PathVariable String roomId, @Valid @RequestBody VideoPkRequests.Challenge body) {
        return ApiResponse.ok(Map.of("challenge", pk.challengeRoom(roomId, user, body.getTargetRoomId(), body.getMinutes())), "Challenge sent");
    }

    /** Host vs guest: invite someone watching this live. */
    @PostMapping("/{roomId}/pk/invites")
    public Object invite(@CurrentUser User user, @PathVariable String roomId, @Valid @RequestBody VideoPkRequests.GuestInvite body) {
        return ApiResponse.ok(Map.of("invite", pk.inviteGuest(roomId, user, body.getUserId(), body.getMinutes())), "Invite sent");
    }

    /** "Turn off": cancels the battle, nobody wins. */
    @DeleteMapping("/{roomId}/pk")
    public Object stop(@CurrentUser User user, @PathVariable String roomId) {
        pk.stop(roomId, user);
        return ApiResponse.ok(Map.of("stopped", true), "PK turned off");
    }

    /** Host-vs-host only: token + uid to watch the OTHER live's host while the PK runs. */
    @GetMapping("/{roomId}/pk/rtc")
    public Object rtc(@CurrentUser User user, @PathVariable String roomId) {
        return ApiResponse.ok(Map.of("rtc", pk.rtcFor(roomId, user)));
    }

    /** The invited host (or guest) accepts. Starts the battle in the live(s). */
    @PostMapping("/pk/challenges/{challengeId}/accept")
    public Object accept(@CurrentUser User user, @PathVariable String challengeId) {
        return ApiResponse.ok(Map.of("pk", pk.accept(challengeId, user)), "PK started");
    }

    @PostMapping("/pk/challenges/{challengeId}/decline")
    public Object decline(@CurrentUser User user, @PathVariable String challengeId) {
        pk.decline(challengeId, user);
        return ApiResponse.ok(Map.of("declined", true));
    }
}
