package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.service.RoomOverrideService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** App (logged in): the background currently forced on all audio rooms. */
@RestController
public class RoomOverrideController {

    private final RoomOverrideService service;

    public RoomOverrideController(RoomOverrideService service) {
        this.service = service;
    }

    @GetMapping("/api/room-override")
    public Object current() {
        return ApiResponse.ok(service.current());
    }
}
