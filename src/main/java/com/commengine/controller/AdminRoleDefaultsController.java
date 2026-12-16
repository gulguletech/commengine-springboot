package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.dto.RoleDefaultRequests;
import com.commengine.service.RoleDefaultsService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Admin panel: free items a position gets automatically (super admin, BD, agency owner, host). */
@RestController
@RequestMapping("/api/admin/role-defaults")
public class AdminRoleDefaultsController {

    private final RoleDefaultsService service;

    public AdminRoleDefaultsController(RoleDefaultsService service) {
        this.service = service;
    }

    @GetMapping
    public Object list() {
        return ApiResponse.ok(Map.of("roles", service.list()));
    }

    /** Items and badges the admin can pick from. */
    @GetMapping("/catalog")
    public Object catalog(@RequestParam(required = false) String q) {
        return ApiResponse.ok(service.catalog(q));
    }

    @PostMapping
    public Object add(@Valid @RequestBody RoleDefaultRequests.Add body) {
        return ApiResponse.ok(service.add(body), "Default item added", HttpStatus.CREATED);
    }

    @PatchMapping("/{id}")
    public Object update(@PathVariable String id, @Valid @RequestBody RoleDefaultRequests.Update body) {
        return ApiResponse.ok(service.update(id, body), "Updated");
    }

    @DeleteMapping("/{id}")
    public Object remove(@PathVariable String id) {
        service.remove(id);
        return ApiResponse.ok(Map.of("deleted", true), "Removed");
    }

    /** Gives the role's defaults to everyone who already holds the role (items they already have are skipped). */
    @PostMapping("/{role}/apply")
    public Object apply(@PathVariable String role) {
        return ApiResponse.ok(service.applyToHolders(role), "Applied");
    }
}
