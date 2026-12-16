package com.commengine.controller;

import com.commengine.common.ApiResponse;
import com.commengine.dto.UpdateMeRequest;
import com.commengine.entity.User;
import com.commengine.security.CurrentUser;
import com.commengine.service.AccountDeletionService;
import com.commengine.service.ProfileSyncService;
import com.commengine.service.UserDetailsService;
import com.commengine.service.UserService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;
    private final UserDetailsService detailsService;
    private final AccountDeletionService accountDeletionService;
    private final ProfileSyncService profileSync;

    public UserController(UserService userService, UserDetailsService detailsService,
                          AccountDeletionService accountDeletionService,
                          ProfileSyncService profileSync) {
        this.profileSync = profileSync;
        this.userService = userService;
        this.detailsService = detailsService;
        this.accountDeletionService = accountDeletionService;
    }

    // GET /api/users?search=xyz
    @GetMapping
    public Object searchUsers(@CurrentUser User user, @RequestParam(required = false) String search) {
        return ApiResponse.ok(userService.searchUsers(user, search));
    }

    // PATCH /api/users/me
    @PatchMapping("/me")
    public Object updateMe(@CurrentUser User user, @Valid @RequestBody UpdateMeRequest body) {
        var result = userService.updateMe(user, body);
        profileSync.profileChanged(user.getId()); // saved by now
        return ApiResponse.ok(result, "Profile updated");
    }

    // POST /api/users/me/avatar  (multipart, field: avatar)
    @PostMapping("/me/avatar")
    public Object updateAvatar(@CurrentUser User user, @RequestParam("avatar") MultipartFile avatar) {
        var result = userService.updateAvatar(user, avatar);
        profileSync.profileChanged(user.getId()); // saved by now
        return ApiResponse.ok(result, "Avatar updated");
    }

    // DELETE /api/users/me   body: {"confirmation":"DELETE"}
    @DeleteMapping("/me")
    public Object deleteMe(@CurrentUser User user, @RequestBody(required = false) java.util.Map<String, String> body) {
        if (body == null || !"DELETE".equals(body.get("confirmation"))) {
            throw com.commengine.common.ApiException.badRequest("Type DELETE to confirm");
        }
        accountDeletionService.deleteAccount(user);
        return ApiResponse.ok(java.util.Map.of("deleted", true), "Account deleted");
    }

    // GET /api/users/:id/details  (the full profile card: level, stats, live now)
    @GetMapping("/{id}/details")
    public Object getUserDetails(@CurrentUser User viewer, @PathVariable String id) {
        // opening someone else's profile counts as a visit (it shows up as their "Visitors")
        try {
            detailsService.recordVisit(viewer == null ? null : viewer.getId(), id);
        } catch (Exception ignored) {
            // a failed visit count must never stop the profile from opening
        }
        return ApiResponse.ok(detailsService.details(id));
    }

    // GET /api/users/:id
    @GetMapping("/{id}")
    public Object getUserById(@PathVariable String id) {
        return ApiResponse.ok(userService.getUserById(id));
    }
}
