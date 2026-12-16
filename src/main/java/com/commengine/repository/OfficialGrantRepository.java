package com.commengine.repository;

import com.commengine.entity.OfficialGrant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OfficialGrantRepository extends JpaRepository<OfficialGrant, String> {

    /** Newest first; the service drops expired ones. */
    List<OfficialGrant> findTop500ByRevokedAtIsNullOrderByCreatedAtDesc();

    /** Items a position handed out automatically and that are still on the person. */
    List<OfficialGrant> findByUserIdAndGivenByAndSourceRoleAndRevokedAtIsNull(String userId, String givenBy, String sourceRole);

    /** Everything of this kind already given to the user for this target and not taken back (the caller checks expiry). */
    List<OfficialGrant> findByUserIdAndKindAndTargetIdAndRevokedAtIsNull(String userId, String kind, String targetId);
}
