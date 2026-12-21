package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.service.ManagerService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Admin panel: create and manage managers. Protected by the admin JWT (/api/admin/**). */
@RestController
@RequestMapping("/api/admin/managers")
public class AdminManagerController {

    private final ManagerService service;

    public AdminManagerController(ManagerService service) { this.service = service; }

    @GetMapping
    public Object list() { return ApiResponse.ok(Map.of("items", service.list())); }

    /** Body: { name, phone, targetCoins? }. Response includes the generated password - shown only this once. */
    @PostMapping
    public Object create(@RequestBody Map<String, Object> body) {
        return ApiResponse.ok(service.create(str(body.get("name")), str(body.get("phone")), lng(body.get("targetCoins"))), "Manager created");
    }

    @GetMapping("/{id}")
    public Object details(@PathVariable String id) { return ApiResponse.ok(service.details(id)); }

    /** New password, shown only this once. */
    @PostMapping("/{id}/reset-password")
    public Object reset(@PathVariable String id) { return ApiResponse.ok(service.resetPassword(id), "Password reset"); }

    /** Body: any of { name, targetCoins, active }. */
    @PutMapping("/{id}")
    public Object update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Boolean active = body.get("active") instanceof Boolean b ? b : null;
        return ApiResponse.ok(service.update(id, str(body.get("name")), lng(body.get("targetCoins")), active), "Saved");
    }

    static String str(Object o) { return o == null ? null : o.toString(); }

    static Long lng(Object o) {
        if (o == null || o.toString().isBlank()) return null;
        if (o instanceof Number n) return n.longValue();
        throw ApiException.badRequest("Target must be a number");
    }
}
