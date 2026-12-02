package com.commengine.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;

/** Request bodies for /api/admin/bds. */
public final class AdminBdRequests {

    private AdminBdRequests() {}

    /** Admin: make a user a BD under a super admin. `userId` is the user's internal id (picked from the Users list). */
    @Getter
    @Setter
    public static class Create {
        @NotBlank private String userId;
        /** The super admin this BD works for. Optional, can be set later. */
        private String superAdminId;
    }

    /** Admin: change which super admin the BD works under. Empty string clears it. */
    @Getter
    @Setter
    public static class Update {
        private String superAdminId;
    }
}
