package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.User;
import com.commengine.repository.AgencyRepository;
import com.commengine.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Lets a user delete their own account (Google Play "account deletion" requirement).
 *
 * The users row is KEPT but anonymised: many tables (payments, wallet history, gift logs, game bets) point at it,
 * and payment records must be retained for accounting/tax. All personal data on the row is wiped, the phone number
 * is freed (so the person can sign up again later), and the account is marked banned so every existing check
 * (login, API, sockets, rankings) already rejects it.
 */
@Service
public class AccountDeletionService {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);

    @PersistenceContext
    private EntityManager em;

    private final UserRepository userRepository;
    private final AgencyRepository agencyRepository;
    private final CloudinaryService cloudinaryService;

    public AccountDeletionService(UserRepository userRepository, AgencyRepository agencyRepository,
                                  CloudinaryService cloudinaryService) {
        this.userRepository = userRepository;
        this.agencyRepository = agencyRepository;
        this.cloudinaryService = cloudinaryService;
    }

    @Transactional
    public void deleteAccount(User current) {
        User user = userRepository.findById(current.getId())
                .orElseThrow(() -> ApiException.notFound("User not found"));
        if (user.getDeletedAt() != null) return; // already deleted

        if (agencyRepository.findByOwnerId(user.getId()).isPresent()) {
            throw ApiException.badRequest(
                    "You own an agency. Please contact support to close or transfer it before deleting your account.");
        }

        String id = user.getId();

        // ---- personal content that is not needed for any financial record ----
        em.createQuery("delete from Message m where m.sender.id = :id").setParameter("id", id).executeUpdate();
        em.createQuery("delete from FriendRequest f where f.sender.id = :id or f.receiver.id = :id")
                .setParameter("id", id).executeUpdate();
        em.createQuery("delete from UserBlock b where b.blockerId = :id or b.blockedId = :id")
                .setParameter("id", id).executeUpdate();
        em.createQuery("delete from UserFollow f where f.followerId = :id or f.followingId = :id")
                .setParameter("id", id).executeUpdate();
        em.createQuery("delete from AgencyMember a where a.userId = :id").setParameter("id", id).executeUpdate();
        em.createQuery("delete from OfficialMessage m where m.userId = :id").setParameter("id", id).executeUpdate();
        em.createQuery("delete from OfficialMessageRead r where r.userId = :id").setParameter("id", id).executeUpdate();

        String bgPublicId = user.getCustomBgPublicId();
        String bgKind = "video".equals(user.getCustomBgKind()) ? "video" : "image";
        String oldAvatarUrl = user.getAvatarUrl();
        String avatarVideoPublicId = user.getAvatarVideoPublicId();
        em.createQuery("delete from VipGrant g where g.userId = :id").setParameter("id", id).executeUpdate();

        // ---- anonymise the profile ----
        user.setName("Deleted user");
        user.setPhone("deleted-" + id);          // unique + frees the real number for a future sign-up
        user.setGoogleSub(null);
        user.setEmail(null);
        user.setAge(0);
        user.setGender(null);
        user.setBio(null);
        user.setLanguage(null);
        user.setLanguages(null);
        user.setAvatarUrl(null);
        user.setCustomBgUrl(null);
        user.setCustomBgPublicId(null);
        user.setPublicId(null);
        user.setVipTier(0);
        user.setVipTierExpiresAt(null);
        user.setCustomBgKind(null);
        user.setCustomBgExpiresAt(null);
        user.setAvatarVideoUrl(null);
        user.setAvatarVideoPublicId(null);
        user.setFrameItemId(null);  user.setFrameUrl(null);  user.setFrameExpiresAt(null);
        user.setBubbleItemId(null); user.setBubbleUrl(null); user.setBubbleTextColor(null); user.setBubbleExpiresAt(null);
        user.setEntryItemId(null);  user.setEntryName(null); user.setEntryVideoUrl(null);   user.setEntryExpiresAt(null);
        user.setSuperAdmin(false);
        user.setVerified(false);
        user.setOnline(false);
        user.setLastSeen(Instant.now());

        // marking it banned makes login, the API, sockets and rankings reject the account without further changes
        user.setBanned(true);
        user.setBannedAt(Instant.now());
        user.setBanReason("Account deleted by user");
        user.setDeletedAt(Instant.now());
        userRepository.save(user);

        try {
            cloudinaryService.delete(bgPublicId, bgKind);
            cloudinaryService.delete(avatarVideoPublicId, "video");
            cloudinaryService.deleteOwnedUpload(oldAvatarUrl);
        } catch (Exception e) {
            log.warn("Could not delete background image for deleted user {}", id, e);
        }
        log.info("Account {} deleted by the user", id);
    }
}
