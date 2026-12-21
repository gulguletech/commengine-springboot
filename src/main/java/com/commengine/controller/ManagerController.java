package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.entity.Manager;
import com.commengine.security.ManagerAuthInterceptor;
import com.commengine.service.ManagerService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Manager panel API. Login: managerId + password. Everything else needs the manager token. */
@RestController
@RequestMapping("/api/manager")
public class ManagerController {

    private final ManagerService service;

    public ManagerController(ManagerService service) { this.service = service; }

    @PostMapping("/auth/login")
    public Object login(@RequestBody Map<String, String> body, HttpServletRequest req) {
        return ApiResponse.ok(service.login(body.get("managerId"), body.get("password"), clientIp(req)), "Signed in");
    }

    /** Account, team counts and what this manager may give. */
    @GetMapping("/me")
    public Object me(HttpServletRequest req) {
        return ApiResponse.ok(service.me(ManagerAuthInterceptor.current(req)));
    }

    /** The team under the manager and its gift collection. back = how many 15-day cycles ago (0 = running). */
    @GetMapping("/dashboard")
    public Object dashboard(@RequestParam(defaultValue = "0") int back, HttpServletRequest req) {
        return ApiResponse.ok(service.dashboard(ManagerAuthInterceptor.current(req), back));
    }

    /** Body: { kind: SUPER_ADMIN|BD|AGENCY|HOST, user, agencyName?, parentId? }. */
    @PostMapping("/members")
    public Object add(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        Manager m = ManagerAuthInterceptor.current(req);
        return ApiResponse.ok(service.addMember(m, str(body.get("kind")), str(body.get("user")), str(body.get("agencyName")), str(body.get("parentId"))), "Added");
    }

    @GetMapping("/catalog")
    public Object catalog(@RequestParam(defaultValue = "") String q) {
        return ApiResponse.ok(Map.of("items", service.catalog(q)));
    }

    /** Body: { user, itemId, days }. */
    @PostMapping("/give/item")
    public Object giveItem(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        Manager m = ManagerAuthInterceptor.current(req);
        return ApiResponse.ok(service.giveItem(m, str(body.get("user")), str(body.get("itemId")), integer(body.get("days"))), "Given");
    }

    /** Body: { user, level, days }. */
    @PostMapping("/give/vip")
    public Object giveVip(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        Manager m = ManagerAuthInterceptor.current(req);
        Integer level = integer(body.get("level"));
        if (level == null) throw ApiException.badRequest("Pick a VIP level");
        return ApiResponse.ok(service.giveVip(m, str(body.get("user")), level, integer(body.get("days"))), "Given");
    }

    private static String str(Object o) { return o == null ? null : o.toString(); }

    private static Integer integer(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        throw ApiException.badRequest("Enter a number");
    }

    private static String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) return xff.split(",")[0].trim();
        return request.getRemoteAddr();
    }
}
