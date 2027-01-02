package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.User;
import com.commengine.repository.AgencyMemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Who may start an audio room or go live: people who have joined an agency (hosts and the owner). */
@Component
public class HostEligibility {

    private final AgencyMemberRepository members;

    public HostEligibility(AgencyMemberRepository members) {
        this.members = members;
    }

    public void requireAgencyMember(User user) {
        if (members.existsByUserId(user.getId())) return;
        throw new ApiException("Join an agency to start an audio room or go live", HttpStatus.FORBIDDEN,
                Map.of("code", "AGENCY_REQUIRED"));
    }
}
