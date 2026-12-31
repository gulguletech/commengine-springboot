package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.dto.BattleInviteRequest;
import com.commengine.dto.PkRequests;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.PkService;
import com.commengine.service.RoomAdminService;
import com.commengine.service.RoomBattleService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** PK battles and room admins for one audio room. */
@RestController
@RequestMapping("/api/rooms/audio/{roomId}")
public class AudioRoomPkController {

    private final PkService pk;
    private final RoomAdminService roomAdmins;
    private final RoomBattleService roomBattles;

    public AudioRoomPkController(PkService pk, RoomAdminService roomAdmins, RoomBattleService roomBattles) {
        this.pk = pk;
        this.roomAdmins = roomAdmins;
        this.roomBattles = roomBattles;
    }

    // ---------------------------------------------------------------- PK
    @GetMapping("/pk")
    public Object current(@CurrentUser User user, @PathVariable String roomId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("pk", pk.current(roomId)); // null when nothing is running
        return ApiResponse.ok(data);
    }

    @PostMapping("/pk")
    public Object start(@CurrentUser User user, @PathVariable String roomId, @Valid @RequestBody PkRequests.Start body) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("pk", pk.start(user, roomId, body.getMode(), body.getUserIds(), body.getMinutes()));
        return ApiResponse.ok(data, "PK started");
    }

    @DeleteMapping("/pk")
    public Object stop(@CurrentUser User user, @PathVariable String roomId) {
        pk.stop(user, roomId);
        return ApiResponse.ok(Map.of("stopped", true), "PK turned off");
    }

    // ---------------------------------------------------------------- room battle (room vs room)
    /** Live rooms this room can challenge. */
    @GetMapping("/pk/room-candidates")
    public Object roomCandidates(@CurrentUser User user, @PathVariable String roomId) {
        return ApiResponse.ok(Map.of("rooms", roomBattles.candidates(roomId, user)));
    }

    /** Challenge another room. Its host gets a popup and answers within 30 seconds. */
    @PostMapping("/pk/room-challenges")
    public Object challengeRoom(@CurrentUser User user, @PathVariable String roomId, @Valid @RequestBody PkRequests.RoomChallenge body) {
        return ApiResponse.ok(Map.of("challenge", roomBattles.challenge(roomId, user, body.getTargetRoomId(), body.getMinutes())), "Challenge sent");
    }

    /** `roomId` here is the room that was challenged (the one answering). */
    @PostMapping("/pk/room-challenges/{challengeId}/accept")
    public Object acceptChallenge(@CurrentUser User user, @PathVariable String roomId, @PathVariable String challengeId) {
        return ApiResponse.ok(Map.of("pk", roomBattles.accept(roomId, user, challengeId)), "Room battle started");
    }

    @PostMapping("/pk/room-challenges/{challengeId}/decline")
    public Object declineChallenge(@CurrentUser User user, @PathVariable String roomId, @PathVariable String challengeId) {
        roomBattles.decline(roomId, user, challengeId);
        return ApiResponse.ok(Map.of("declined", true));
    }

    // ---------------------------------------------------------------- room admins
    @GetMapping("/admins")
    public Object admins(@CurrentUser User user, @PathVariable String roomId) {
        return ApiResponse.ok(Map.of("adminIds", roomAdmins.list(roomId), "admins", roomAdmins.profiles(roomId)));
    }

    @PostMapping("/admins")
    public Object addAdmin(@CurrentUser User user, @PathVariable String roomId, @Valid @RequestBody BattleInviteRequest body) {
        return ApiResponse.ok(Map.of("adminIds", roomAdmins.add(user, roomId, body.getUserId())));
    }

    @DeleteMapping("/admins/{userId}")
    public Object removeAdmin(@CurrentUser User user, @PathVariable String roomId, @PathVariable String userId) {
        return ApiResponse.ok(Map.of("adminIds", roomAdmins.remove(user, roomId, userId)));
    }
}
