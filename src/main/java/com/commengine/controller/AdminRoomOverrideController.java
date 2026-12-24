package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.service.RoomOverrideService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Admin panel: force a picture / video background on all audio rooms. Covered by AdminAuthInterceptor. */
@RestController
@RequestMapping("/api/admin/room-override")
public class AdminRoomOverrideController {

    private final RoomOverrideService service;

    public AdminRoomOverrideController(RoomOverrideService service) {
        this.service = service;
    }

    @GetMapping
    public Object get() {
        return ApiResponse.ok(service.current());
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object start(@RequestParam("file") MultipartFile file, @RequestParam("hours") int hours) {
        return ApiResponse.ok(service.start(file, hours), "Set for all rooms");
    }

    @DeleteMapping
    public Object stop() {
        return ApiResponse.ok(service.stop(), "Stopped");
    }
}
