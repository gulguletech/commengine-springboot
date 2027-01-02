package com.commengine.controller;

import com.commengine.common.ApiException;
import com.commengine.common.ApiResponse;
import com.commengine.dto.DtoMapper;
import com.commengine.entity.User;
import com.commengine.entity.UserBlock;
import com.commengine.repository.UserBlockRepository;
import com.commengine.repository.UserRepository;
import com.commengine.security.CurrentUser;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Objects;

@RestController
@RequestMapping("/api/blocks")
public class BlockController {

    private final UserBlockRepository blocks;
    private final UserRepository users;

    public BlockController(UserBlockRepository blocks, UserRepository users) {
        this.blocks = blocks;
        this.users = users;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public Object list(@CurrentUser User user) {
        var blocked = blocks.blockedIds(user.getId()).stream()
                .map(id -> users.findById(id).orElse(null))
                .filter(Objects::nonNull)
                .map(DtoMapper::userBrief)
                .toList();
        return ApiResponse.ok(Map.of("users", blocked));
    }

    @PostMapping("/{userId}")
    @Transactional
    public Object block(@CurrentUser User user, @PathVariable String userId) {
        if (userId.equals(user.getId())) throw ApiException.unprocessable("You cannot block yourself");
        if (!users.existsById(userId)) throw ApiException.notFound("User not found");
        if (!blocks.existsByBlockerIdAndBlockedId(user.getId(), userId)) {
            UserBlock block = new UserBlock();
            block.setBlockerId(user.getId());
            block.setBlockedId(userId);
            blocks.save(block);
        }
        return ApiResponse.ok(Map.of("blocked", true));
    }

    @DeleteMapping("/{userId}")
    @Transactional
    public Object unblock(@CurrentUser User user, @PathVariable String userId) {
        blocks.unblock(user.getId(), userId);
        return ApiResponse.ok(Map.of("blocked", false));
    }
}
