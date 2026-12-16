package com.commengine.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

public final class VideoPkRequests {

    private VideoPkRequests() {}

    /** Host vs host: challenge another live. */
    @Getter
    @Setter
    public static class Challenge {
        @NotBlank private String targetRoomId;
        @NotNull @Min(1) @Max(60) private Integer minutes;
    }

    /** Host vs guest: invite someone who is watching MY live to a 1v1 PK on the mic. */
    @Getter
    @Setter
    public static class GuestInvite {
        @NotBlank private String userId;
        @NotNull @Min(1) @Max(60) private Integer minutes;
    }
}
