package com.commengine.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

/** Request bodies for /api/admin/role-defaults. */
public final class RoleDefaultRequests {

    private RoleDefaultRequests() {}

    @Getter
    @Setter
    public static class Add {
        /** SUPER_ADMIN / BD / AGENCY / HOST */
        @NotBlank private String role;
        /** WARE or BADGE */
        @NotBlank private String kind;
        /** StoreItem id or Badge id */
        @NotBlank private String targetId;
        /** Wares: 1..365 (default 30). Badges: empty = permanent. */
        @Min(1) @Max(3650) private Integer days;
    }

    @Getter
    @Setter
    public static class Update {
        @Min(1) @Max(3650) private Integer days;
        /** true = make a badge permanent (days is ignored) */
        private Boolean permanent;
    }
}
