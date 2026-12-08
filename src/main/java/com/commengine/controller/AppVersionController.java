package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.repository.AppConfigRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * PUBLIC (no login): the mobile app calls this on start-up and when it comes to the foreground.
 * Must be listed in WebConfig's excludePathPatterns for AuthInterceptor so logged-out users can reach it.
 */
@RestController
public class AppVersionController {

    private final AppConfigRepository repo;

    public AppVersionController(AppConfigRepository repo) {
        this.repo = repo;
    }

    @GetMapping("/api/app-version")
    public Object appVersion() {
        int min = repo.findById(1).map(c -> c.getMinAndroidVersionCode()).orElse(1);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("minVersionCode", min);
        m.put("storeUrl", "market://details?id=com.machamachi.mobile");
        return ApiResponse.ok(m);
    }
}
