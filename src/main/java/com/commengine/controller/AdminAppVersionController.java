package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.entity.AppConfig;
import com.commengine.repository.AppConfigRepository;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Admin panel: read / set the minimum Android version. Covered by AdminAuthInterceptor (/api/admin/**). */
@RestController
@RequestMapping("/api/admin/app-version")
public class AdminAppVersionController {

    private final AppConfigRepository repo;

    public AdminAppVersionController(AppConfigRepository repo) {
        this.repo = repo;
    }

    @GetMapping
    public Object get() {
        return ApiResponse.ok(view(repo.findById(1).orElseGet(AppConfig::new)));
    }

    @PutMapping
    public Object set(@RequestBody Map<String, Object> body) {
        Object raw = body.get("minVersionCode");
        int min;
        try {
            min = Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("minVersionCode must be a whole number");
        }
        if (min < 1 || min > 10_000_000) throw ApiException.badRequest("minVersionCode must be between 1 and 10000000");
        AppConfig cfg = repo.findById(1).orElseGet(AppConfig::new);
        cfg.setMinAndroidVersionCode(min);
        cfg.setUpdatedAt(Instant.now());
        return ApiResponse.ok(view(repo.save(cfg)), "Minimum version saved");
    }

    private Map<String, Object> view(AppConfig c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("minVersionCode", c.getMinAndroidVersionCode());
        m.put("updatedAt", c.getUpdatedAt().toString());
        return m;
    }
}
