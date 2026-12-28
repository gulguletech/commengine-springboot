package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.RoomRocketService;
import org.springframework.web.bind.annotation.*;

/** Room rockets. /api/room-rocket needs a logged-in user; /api/admin/room-rocket is covered by AdminAuthInterceptor. */
@RestController
public class RoomRocketController {

    private final RoomRocketService service;

    public RoomRocketController(RoomRocketService service) {
        this.service = service;
    }

    public record LaunchRequest(String roomId, int level) {}

    public record PrizeRequest(int level, String type, Long coins, String itemId, Integer itemDays) {}

    @GetMapping("/api/room-rocket")
    public Object status(@RequestParam String roomId) {
        return ApiResponse.ok(service.status(roomId));
    }

    @PostMapping("/api/room-rocket/launch")
    public Object launch(@CurrentUser User user, @RequestBody LaunchRequest body) {
        return ApiResponse.ok(service.launch(user, body.roomId(), body.level()), "Rocket launched");
    }

    @GetMapping("/api/admin/room-rocket")
    public Object adminList() {
        return ApiResponse.ok(service.adminList());
    }

    @PostMapping("/api/admin/room-rocket")
    public Object adminAdd(@RequestBody PrizeRequest b) {
        return ApiResponse.ok(service.adminAdd(b.level(), b.type(), b.coins(), b.itemId(), b.itemDays()), "Prize added");
    }

    @DeleteMapping("/api/admin/room-rocket/{id}")
    public Object adminDelete(@PathVariable String id) {
        return ApiResponse.ok(service.adminDelete(id), "Prize removed");
    }
}
