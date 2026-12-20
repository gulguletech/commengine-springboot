package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.VipService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** VIP as the app sees it. VIP is earned or given - it cannot be bought. Needs a logged-in user. */
@RestController
@RequestMapping("/api/vip")
public class VipController {

    private final VipService service;

    public VipController(VipService service) {
        this.service = service;
    }

    /** My level, recharge progress, every shown level with its perks / items / prices, my own background. */
    @GetMapping
    public Object status(@CurrentUser User user) {
        return ApiResponse.ok(service.status(user));
    }

    /** multipart: file, kind (image | video). VIP 5+; costs coins at levels 5-7, free at 8. Valid for 7 days. */
    @PostMapping(value = "/background", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object background(@CurrentUser User user, @RequestParam("file") MultipartFile file,
                             @RequestParam(value = "kind", defaultValue = "image") String kind) {
        return ApiResponse.ok(service.uploadBackground(user, file, kind), "Background saved");
    }

    /** multipart: video (3 MB max). VIP 5+. */
    @PostMapping(value = "/avatar-video", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object avatarVideo(@CurrentUser User user, @RequestParam("video") MultipartFile video) {
        return ApiResponse.ok(service.uploadAvatarVideo(user, video), "Video profile picture saved");
    }

    @DeleteMapping("/avatar-video")
    public Object removeAvatarVideo(@CurrentUser User user) {
        return ApiResponse.ok(service.removeAvatarVideo(user), "Video profile picture removed");
    }
}
