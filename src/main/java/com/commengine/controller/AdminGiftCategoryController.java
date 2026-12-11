package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.service.GiftService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Admin panel: create / rename / delete the gift-sheet categories. Covered by AdminAuthInterceptor (/api/admin/**). */
@RestController
@RequestMapping("/api/admin/gift-categories")
public class AdminGiftCategoryController {

    private final GiftService giftService;

    public AdminGiftCategoryController(GiftService giftService) {
        this.giftService = giftService;
    }

    @GetMapping
    public Object list() {
        return ApiResponse.ok(Map.of("items", giftService.adminCategories()));
    }

    /** JSON: { name, sortOrder? } */
    @PostMapping
    public Object create(@RequestBody Map<String, Object> body) {
        return ApiResponse.ok(giftService.adminCreateCategory(str(body.get("name")), intOrNull(body.get("sortOrder"))), "Category added");
    }

    /** JSON: { name?, sortOrder? } */
    @PutMapping("/{id}")
    public Object update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(giftService.adminUpdateCategory(id, body.containsKey("name") ? str(body.get("name")) : null, intOrNull(body.get("sortOrder"))), "Category updated");
    }

    /** Gifts in the category are kept and become uncategorized. */
    @DeleteMapping("/{id}")
    public Object delete(@PathVariable String id) {
        giftService.adminDeleteCategory(id);
        return ApiResponse.ok(Map.of("deleted", true), "Category deleted");
    }

    private static String str(Object o) { return o == null ? null : o.toString(); }

    private static Integer intOrNull(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.intValue();
        try { return Integer.parseInt(o.toString().trim()); } catch (NumberFormatException e) { return null; }
    }
}
