package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.DragonTigerService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/games/dragon-tiger")
public class DragonTigerController {
    private final DragonTigerService service;

    public DragonTigerController(DragonTigerService service) {
        this.service = service;
    }

    @GetMapping("/state")
    public Object state(@CurrentUser User user) {
        return ApiResponse.ok(service.state(user));
    }

    /** { side: "dragon" | "tiger" | "tie", amount } */
    @PostMapping("/bet")
    public Object bet(@CurrentUser User user, @RequestBody Map<String, Object> body) {
        if (!(body.get("amount") instanceof Number n)) throw ApiException.badRequest("amount is required");
        return ApiResponse.ok(service.bet(user, String.valueOf(body.get("side")), n.longValue()));
    }

    @GetMapping("/history")
    public Object history(@CurrentUser User user) {
        return ApiResponse.ok(service.history(user));
    }
}
