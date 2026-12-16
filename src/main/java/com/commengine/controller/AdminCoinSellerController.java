package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.entity.Admin;
import com.commengine.security.AdminAuthInterceptor;
import com.commengine.service.CoinSellerService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Admin panel: manage coin sellers. Protected by the admin JWT (/api/admin/**). */
@RestController
@RequestMapping("/api/admin/coin-sellers")
public class AdminCoinSellerController {

    private final CoinSellerService service;

    public AdminCoinSellerController(CoinSellerService service) { this.service = service; }

    @GetMapping
    public Object list() { return ApiResponse.ok(Map.of("items", service.list())); }

    /** Body: { name, phone }. Response includes the generated password - shown only this once. */
    @PostMapping
    public Object create(@RequestBody Map<String, Object> body) {
        return ApiResponse.ok(service.create(str(body.get("name")), str(body.get("phone"))), "Coin seller created");
    }

    @GetMapping("/{id}")
    public Object details(@PathVariable String id) { return ApiResponse.ok(service.details(id)); }

    @GetMapping("/{id}/transactions")
    public Object history(@PathVariable String id, @RequestParam(defaultValue = "50") int limit) {
        return ApiResponse.ok(Map.of("items", service.history(id, limit)));
    }

    /** New password, shown only this once. */
    @PostMapping("/{id}/reset-password")
    public Object reset(@PathVariable String id) { return ApiResponse.ok(service.resetPassword(id), "Password reset"); }

    /** Step 1. Body: { mode: "ADD" | "SET", amount }. Returns confirmToken + before/after balance. */
    @PostMapping("/{id}/coins/prepare")
    public Object prepare(@PathVariable String id, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        Admin admin = AdminAuthInterceptor.current(req);
        return ApiResponse.ok(service.prepareCoins(admin.getId(), id, str(body.get("mode")), num(body.get("amount"))));
    }

    /** Step 2. Body: { confirmToken }. */
    @PostMapping("/{id}/coins/confirm")
    public Object confirm(@PathVariable String id, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        Admin admin = AdminAuthInterceptor.current(req);
        return ApiResponse.ok(service.confirmCoins(admin.getId(), id, str(body.get("confirmToken")), admin.getUsername()), "Coins updated");
    }

    static String str(Object o) { return o == null ? null : o.toString(); }

    static long num(Object o) {
        if (o instanceof Number n) return n.longValue();
        throw ApiException.badRequest("amount must be a number");
    }
}
