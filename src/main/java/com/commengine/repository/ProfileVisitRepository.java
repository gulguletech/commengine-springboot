package com.commengine.repository;

import com.commengine.entity.ProfileVisit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ProfileVisitRepository extends JpaRepository<ProfileVisit, String> {

    Optional<ProfileVisit> findByProfileIdAndVisitorId(String profileId, String visitorId);

    /** Number of different people who have visited this profile. */
    long countByProfileId(String profileId);
}
