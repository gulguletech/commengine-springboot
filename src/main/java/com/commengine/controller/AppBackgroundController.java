package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.entity.AppConfig;
import com.commengine.repository.AppConfigRepository;
import com.commengine.service.CloudinaryService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The app-wide background picture. GET /api/app-background is public (the login screens use it too);
 * /api/admin/app-background is covered by AdminAuthInterceptor.
 */
@RestController
public class AppBackgroundController {

    private static final long MAX_BYTES = 3_000_000;
    private static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp");

    private final AppConfigRepository repo;
    private final CloudinaryService cloudinary;

    public AppBackgroundController(AppConfigRepository repo, CloudinaryService cloudinary) {
        this.repo = repo;
        this.cloudinary = cloudinary;
    }

    @GetMapping({"/api/app-background", "/api/admin/app-background"})
    public Object get() {
        return ApiResponse.ok(view(repo.findById(1).orElseGet(AppConfig::new)));
    }

    @PostMapping(value = "/api/admin/app-background", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Object upload(@RequestParam("image") MultipartFile image) {
        if (image.getContentType() == null || !TYPES.contains(image.getContentType())) {
            throw ApiException.unprocessable("Upload a JPG, PNG or WebP picture");
        }
        if (image.getSize() > MAX_BYTES) throw ApiException.unprocessable("The picture can be at most 3 MB");
        CloudinaryService.MediaResult up = cloudinary.uploadMedia(image, "commengine/app-background", "image");
        return ApiResponse.ok(replace(up.url(), up.publicId()), "Background updated");
    }

    @DeleteMapping("/api/admin/app-background")
    public Object remove() {
        return ApiResponse.ok(replace(null, null), "Background removed");
    }

    /** Saves the new picture, then deletes the old one from the cloud. */
    private Map<String, Object> replace(String url, String publicId) {
        AppConfig cfg = repo.findById(1).orElseGet(AppConfig::new);
        String old = cfg.getAppBackgroundPublicId();
        cfg.setAppBackgroundUrl(url);
        cfg.setAppBackgroundPublicId(publicId);
        AppConfig saved = repo.save(cfg);
        cloudinary.delete(old, "image");
        return view(saved);
    }

    private Map<String, Object> view(AppConfig c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("imageUrl", c.getAppBackgroundUrl());
        return m;
    }
}
