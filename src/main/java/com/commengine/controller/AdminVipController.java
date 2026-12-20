package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.service.VipService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Admin panel: the VIP levels, who holds them, give / take a level. Covered by AdminAuthInterceptor (/api/admin/**). */
@RestController
@RequestMapping("/api/admin/vip")
public class AdminVipController {

    private final VipService service;

    public AdminVipController(VipService service) {
        this.service = service;
    }

    @GetMapping
    public Object list() {
        return ApiResponse.ok(service.adminList());
    }

    /** body: { rechargeRequired?, durationDays?, imageBgPrice?, videoBgPrice? } (VIP 5-8; price 0 = free, -1 = not available) */
    @PutMapping("/levels/{level}")
    public Object setLevel(@PathVariable int level, @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(service.adminSetLevel(level, num(body, "rechargeRequired"), intOf(body, "durationDays"),
                num(body, "imageBgPrice"), num(body, "videoBgPrice")), "Saved");
    }

    @GetMapping("/members")
    public Object members(@RequestParam(value = "level", defaultValue = "0") int level) {
        return ApiResponse.ok(Map.of("members", service.adminMembers(level)));
    }

    /** body: { user (7-digit ID), level, days } */
    @PostMapping("/give")
    public Object give(@RequestBody Map<String, Object> body) {
        Long level = num(body, "level");
        Long days = num(body, "days");
        if (level == null || days == null) throw ApiException.badRequest("Choose a level and the number of days");
        return ApiResponse.ok(service.adminGive("ADMIN", String.valueOf(body.get("user")), level.intValue(), days.intValue()), "VIP given");
    }

    /** body: { user, level } */
    @PostMapping("/revoke")
    public Object revoke(@RequestBody Map<String, Object> body) {
        Long level = num(body, "level");
        if (level == null) throw ApiException.badRequest("Choose a level");
        service.adminRevoke(String.valueOf(body.get("user")), level.intValue());
        return ApiResponse.ok(Map.of("revoked", true), "VIP taken back");
    }

    private static Long num(Map<String, Object> b, String key) {
        Object v = b.get(key);
        return v == null || String.valueOf(v).isBlank() ? null : ((Number) v).longValue();
    }

    private static Integer intOf(Map<String, Object> b, String key) {
        Long v = num(b, key);
        return v == null ? null : v.intValue();
    }
}
