package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.dto.AdminBdRequests;
import com.commengine.service.BdService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Admin panel: who the BDs are, and which super admin each one works under. Covered by AdminAuthInterceptor. */
@RestController
@RequestMapping("/api/admin/bds")
public class AdminBdController {

    private final BdService bd;

    public AdminBdController(BdService bd) {
        this.bd = bd;
    }

    @GetMapping
    public Object list() {
        return ApiResponse.ok(Map.of("items", bd.adminBds()));
    }

    @PostMapping
    public Object create(@Valid @RequestBody AdminBdRequests.Create body) {
        return ApiResponse.ok(bd.adminCreateBd(body), "BD added", HttpStatus.CREATED);
    }

    @PatchMapping("/{userId}")
    public Object update(@PathVariable String userId, @Valid @RequestBody AdminBdRequests.Update body) {
        return ApiResponse.ok(bd.adminUpdateBd(userId, body), "BD updated");
    }

    @DeleteMapping("/{userId}")
    public Object remove(@PathVariable String userId) {
        bd.adminRemoveBd(userId);
        return ApiResponse.ok(Map.of("removed", true), "BD removed");
    }
}
