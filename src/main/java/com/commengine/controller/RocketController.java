package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.RocketService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/games/rocket")
public class RocketController {

    private final RocketService service;

    public RocketController(RocketService service) {
        this.service = service;
    }

    @GetMapping("/state")
    public Object state(@CurrentUser User user) {
        return ApiResponse.ok(service.state(user));
    }

    /** Buy fuel: { amount, autoEscape? }  (autoEscape is a multiplier like 2.04; leave it out for manual escape) */
    @PostMapping("/bet")
    public Object bet(@CurrentUser User user, @RequestBody Map<String, Object> body) {
        Object a = body.get("amount");
        if (!(a instanceof Number)) throw ApiException.badRequest("amount is required");
        Integer auto = null;
        Object x = body.get("autoEscape");
        if (x instanceof Number n && n.doubleValue() > 0) auto = (int) Math.round(n.doubleValue() * 100);
        return ApiResponse.ok(service.placeBet(user, ((Number) a).longValue(), auto));
    }

    /** Escape now (cash out at the current multiplier). */
    @PostMapping("/escape")
    public Object escape(@CurrentUser User user) {
        return ApiResponse.ok(service.escape(user));
    }

    /** The player's own history (shown inside the game only). */
    @GetMapping("/history")
    public Object history(@CurrentUser User user, @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.history(user, limit));
    }

    /** Latest crash points for the "explosion point" screen. */
    @GetMapping("/crashes")
    public Object crashes(@CurrentUser User user, @RequestParam(defaultValue = "100") int count) {
        return ApiResponse.ok(service.crashes(count));
    }
}
