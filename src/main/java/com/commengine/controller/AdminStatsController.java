package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.service.AdminStatsService;
import org.springframework.web.bind.annotation.*;

/** Game coin in/out and 15-day gift collection. Read only; protected like every /api/admin route. */
@RestController
@RequestMapping("/api/admin")
public class AdminStatsController {
    private final AdminStatsService stats;

    public AdminStatsController(AdminStatsService stats) {
        this.stats = stats;
    }

    @GetMapping("/game-stats")
    public Object games(@RequestParam(defaultValue = "30") int days) {
        return ApiResponse.ok(stats.gameStats(days));
    }

    @GetMapping("/game-stats/history")
    public Object history(@RequestParam(defaultValue = "") String game,
                          @RequestParam(defaultValue = "0") int page,
                          @RequestParam(defaultValue = "30") int size,
                          @RequestParam(defaultValue = "") String from,
                          @RequestParam(defaultValue = "") String to) {
        return ApiResponse.ok(stats.betHistory(game, page, size, from, to));
    }

    @GetMapping("/game-stats/rounds")
    public Object rounds(@RequestParam(defaultValue = "") String game,
                         @RequestParam(defaultValue = "0") int page,
                         @RequestParam(defaultValue = "30") int size,
                         @RequestParam(defaultValue = "") String from,
                         @RequestParam(defaultValue = "") String to) {
        return ApiResponse.ok(stats.betRounds(game, page, size, from, to));
    }

    @GetMapping("/game-stats/round-players")
    public Object roundPlayers(@RequestParam String game, @RequestParam long round,
                               @RequestParam(defaultValue = "") String from,
                               @RequestParam(defaultValue = "") String to) {
        return ApiResponse.ok(stats.roundPlayers(game, round, from, to));
    }

    @GetMapping("/game-stats/window")
    public Object window(@RequestParam String game, @RequestParam(defaultValue = "1") int hours) {
        return ApiResponse.ok(stats.gameWindow(game, hours));
    }

    /** back = 0 is the running cycle, 1 the one before, and so on. */
    @GetMapping("/collections")
    public Object collections(@RequestParam(defaultValue = "0") int back) {
        return ApiResponse.ok(stats.collections(back));
    }
}
