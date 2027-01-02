package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.entity.Admin;
import com.commengine.security.AdminAuthInterceptor;
import com.commengine.service.AdminPanelService;
import com.commengine.service.GameRoundService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Dashboard, users, rooms and transactions for the admin panel. Every route needs an admin token (see AdminAuthInterceptor). */
@RestController
@RequestMapping("/api/admin")
public class AdminPanelController {

    private final AdminPanelService panel;

    private final GameRoundService gameRounds;

    public AdminPanelController(AdminPanelService panel, GameRoundService gameRounds) {
        this.panel = panel;
        this.gameRounds = gameRounds;
    }

    @GetMapping("/dashboard")
    public Object dashboard() {
        return ApiResponse.ok(panel.dashboard());
    }

    // ---- users ----

    @GetMapping("/users")
    public Object users(@RequestParam(defaultValue = "") String q,
                        @RequestParam(defaultValue = "0") int page,
                        @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(panel.listUsers(q, page, size));
    }

    @GetMapping("/users/{id}")
    public Object user(@PathVariable String id) {
        return ApiResponse.ok(panel.userDetail(id));
    }

    /** One user's game bets and winnings, round by round. game empty = all games. */
    @GetMapping("/users/{id}/game-rounds")
    public Object userGameRounds(@PathVariable String id,
                                 @RequestParam(defaultValue = "") String game,
                                 @RequestParam(defaultValue = "0") int page,
                                 @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(gameRounds.rounds(id, game, page, size));
    }

    /** Body: { "currency": "COINS"|"BEANS", "amount": 500 (negative to take away), "note": "..." } */
    @PostMapping("/users/{id}/wallet")
    public Object adjustWallet(@PathVariable String id, @RequestBody Map<String, Object> body, HttpServletRequest request) {
        Admin admin = AdminAuthInterceptor.current(request);
        Object a = body.get("amount");
        if (!(a instanceof Number)) throw ApiException.badRequest("amount must be a number");
        Object cur = body.get("currency");
        Object note = body.get("note");
        return ApiResponse.ok(panel.adjustWallet(admin, id, cur == null ? null : cur.toString(),
                ((Number) a).longValue(), note == null ? null : note.toString()), "Wallet updated");
    }

    /** Body: { "reason": "optional" } */
    @PostMapping("/users/{id}/ban")
    public Object ban(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        Object reason = body == null ? null : body.get("reason");
        panel.setBanned(id, true, reason == null ? null : reason.toString());
        return ApiResponse.ok(Map.of("banned", true), "User banned");
    }

    @PostMapping("/users/{id}/unban")
    public Object unban(@PathVariable String id) {
        panel.setBanned(id, false, null);
        return ApiResponse.ok(Map.of("banned", false), "User unbanned");
    }

    // ---- rooms ----

    @GetMapping("/rooms")
    public Object rooms() {
        return ApiResponse.ok(panel.listRooms());
    }

    /** Body: { "enabled": true|false }. true = the room can never go offline, even with nobody inside. */
    @PostMapping("/rooms/audio/{id}/always-online")
    public Object audioAlwaysOnline(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Object e = body.get("enabled");
        if (!(e instanceof Boolean)) throw ApiException.badRequest("enabled must be true or false");
        panel.setAudioAlwaysOnline(id, (Boolean) e);
        return ApiResponse.ok(Map.of("alwaysOnline", e), (Boolean) e ? "Room will stay online" : "Room can go offline again");
    }

    /** Body: { "enabled": true|false } turns ghost moderator mode on or off. */
    @PostMapping("/users/{id}/ghost")
    public Object userGhost(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Object e = body.get("enabled");
        if (!(e instanceof Boolean)) throw ApiException.badRequest("enabled must be true or false");
        panel.setGhost(id, (Boolean) e);
        return ApiResponse.ok(Map.of("ghost", e), (Boolean) e ? "Ghost mode on" : "Ghost mode off");
    }

    /** Body: { "label": "Official" } names the room's card; an empty string goes back to the category. */
    @PostMapping("/rooms/audio/{id}/label")
    public Object audioLabel(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Object l = body.get("label");
        if (!(l instanceof String)) throw ApiException.badRequest("label must be text");
        panel.setAudioLabel(id, (String) l);
        return ApiResponse.ok(Map.of("label", l), "Room name saved");
    }

    /** Body: { "sortNumber": 1..9999 } puts the room at that place on Home; { "sortNumber": null } clears it. */
    @PostMapping("/rooms/audio/{id}/sort-number")
    public Object audioSortNumber(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Object v = body.get("sortNumber");
        Integer n;
        if (v == null || (v instanceof String s && s.isBlank())) {
            n = null;
        } else if (v instanceof Number num && num.doubleValue() == Math.rint(num.doubleValue())) {
            n = num.intValue();
        } else {
            throw ApiException.badRequest("sortNumber must be a whole number or empty");
        }
        Integer saved = panel.setAudioSortNumber(id, n);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("sortNumber", saved);
        return ApiResponse.ok(out, saved == null ? "Sort number cleared" : "Room will show at position " + saved);
    }

    @PostMapping("/rooms/audio/{id}/end")
    public Object endAudio(@PathVariable String id) {
        panel.endAudioRoom(id);
        return ApiResponse.ok(Map.of("ended", true), "Room ended");
    }

    @PostMapping("/rooms/live/{id}/end")
    public Object endLive(@PathVariable String id) {
        panel.endLiveRoom(id);
        return ApiResponse.ok(Map.of("ended", true), "Live stream ended");
    }

    // ---- transactions ----

    /** types = comma-separated (RECHARGE,GIFT_SENT,...), empty = all. from/to = yyyy-MM-dd (India time, both included). */
    @GetMapping("/transactions")
    public Object transactions(@RequestParam(required = false) String types,
                               @RequestParam(required = false) String userId,
                               @RequestParam(required = false) String from,
                               @RequestParam(required = false) String to,
                               @RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "30") int size) {
        return ApiResponse.ok(panel.listTransactions(splitTypes(types), userId, from, to, page, size));
    }

    /** Everything that matches the filters in one go (max 50,000 rows) for the Excel download. */
    @GetMapping("/transactions/export")
    public Object exportTransactions(@RequestParam(required = false) String types,
                                     @RequestParam(required = false) String from,
                                     @RequestParam(required = false) String to) {
        return ApiResponse.ok(panel.exportTransactions(splitTypes(types), from, to));
    }

    private static java.util.List<String> splitTypes(String types) {
        if (types == null || types.isBlank()) return java.util.List.of();
        return java.util.Arrays.stream(types.split(",")).map(String::trim).filter(t -> !t.isEmpty()).toList();
    }
}
