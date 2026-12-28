package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.dto.SendGiftRequest;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.GiftService;
import com.commengine.service.RankingService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/gifts")
public class GiftController {

    private final GiftService giftService;

    private final RankingService rankingService;

    public GiftController(GiftService giftService, RankingService rankingService) {
        this.giftService = giftService;
        this.rankingService = rankingService;
    }

    /** Coins gifted in one room today, for the cup badge. */
    @GetMapping("/room-today")
    public Object roomToday(@RequestParam String roomId) {
        return ApiResponse.ok(Map.of("coins", rankingService.roomToday(roomId)));
    }

    /** The gift shelf: gifts [{ id, name, emoji, price, categoryId }] + categories [{ id, name }] (only ones that have a live gift). */
    @GetMapping
    public Object catalog(@CurrentUser User user) {
        return ApiResponse.ok(Map.of("gifts", giftService.catalog(user), "categories", giftService.catalogCategories(user), "free", user.isDeveloper()));
    }

    /** Spend coins on a gift for someone in a room. Returns the sender's new wallet. */
    @PostMapping("/send")
    public Object send(@CurrentUser User user, @Valid @RequestBody SendGiftRequest body) {
        return ApiResponse.ok(giftService.send(user, body), "Gift sent");
    }
}
