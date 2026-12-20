package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.StoreCategory;
import com.commengine.entity.StoreItem;
import com.commengine.entity.User;
import com.commengine.entity.VipGrant;
import com.commengine.entity.VipLevelConfig;
import com.commengine.repository.AudioRoomRepository;
import com.commengine.repository.PaymentOrderRepository;
import com.commengine.repository.StoreItemRepository;
import com.commengine.repository.UserRepository;
import com.commengine.repository.VipGrantRepository;
import com.commengine.repository.VipLevelConfigRepository;
import com.commengine.repository.WalletTransactionRepository;
import com.commengine.socket.SocketUserResolver;
import com.corundumstudio.socketio.SocketIOServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * VIP levels. There is no buying of VIP any more: a level is earned or given.
 *
 *  - VIP 2: a host who just joined an agency, 30 days (items of level 2).
 *  - VIP 4: given by a super admin (app) or the admin panel, at most 15 days. Can send pictures in chat.
 *  - VIP 5-8: earned by recharging the level's amount in RUPEES inside 15 days; lasts 15 days. The admin panel can give any
 *    level too (VIP 8 up to a year). Recharges made while a level is active count towards the next level; reaching it
 *    restarts the 15 days.
 *
 * A level also opens every item of the lower levels. VIP 5+ can have a short video profile picture and buy an own room
 * background for 7 days (image, and from VIP 6 video); the prices are set per level in the admin panel.
 */
@Service
public class VipService {

    private static final Logger log = LoggerFactory.getLogger(VipService.class);

    /** Every level that exists. */
    public static final int[] LEVELS = {2, 4, 5, 6, 7, 8};
    /** The levels shown in the app's VIP page (2 and 4 are quiet perks). */
    public static final int[] SHOWN = {5, 6, 7, 8};

    public static final int WINDOW_DAYS = 15;          // recharge window
    public static final int AGENCY_DAYS = 30;          // VIP 2 for a new host
    public static final int SUPER_ADMIN_MAX_DAYS = 15; // VIP 4 from a super admin
    public static final int ADMIN_MAX_DAYS = 365;      // from the admin panel
    public static final int BG_DAYS = 7;               // own room background
    public static final int MIN_CHAT_IMAGE_LEVEL = 4;  // send pictures in chat
    public static final int MIN_OWN_BG_LEVEL = 5;
    public static final int MIN_AVATAR_VIDEO_LEVEL = 5;

    private static final long MAX_BG_IMAGE_BYTES = 5_000_000L;
    private static final long MAX_BG_VIDEO_BYTES = 4_000_000L;
    private static final long MAX_AVATAR_VIDEO_BYTES = 3_000_000L;
    private static final long MAX_COINS = 1_000_000_000L;

    /**
     * Online payments count at the rupees really paid. Coins from a coin seller have no price on record, so they count at
     * app.vip.seller-inr-per-coin rupees per coin (default 0.7, the rate of the biggest coin pack).
     */
    private static final List<String> SELLER_TYPES = List.of("COIN_SELLER_CREDIT");
    private static final long MAX_RUPEES = 10_000_000L;

    // defaults until the admin saves a level
    private static final long[] DEF_RECHARGE = {5_000, 15_000, 30_000, 50_000};
    private static final long[] DEF_IMAGE_BG = {60_000, 60_000, 60_000, 0};
    private static final long[] DEF_VIDEO_BG = {-1, 120_000, 120_000, 0};

    private final VipGrantRepository grants;
    private final VipLevelConfigRepository configs;
    private final UserRepository users;
    private final AudioRoomRepository rooms;
    private final StoreItemRepository items;
    private final WalletService wallets;
    private final WalletTransactionRepository walletTx;
    private final StoreService store;
    private final VipAccessService access;
    private final CloudinaryService cloudinary;
    private final ProfileSyncService profileSync;
    private final SocketIOServer server;
    private final SocketUserResolver socketUserResolver;
    private final PaymentOrderRepository paymentOrders;
    private final double sellerInrPerCoin;

    public VipService(VipGrantRepository grants, VipLevelConfigRepository configs, UserRepository users, AudioRoomRepository rooms,
                      StoreItemRepository items, WalletService wallets, WalletTransactionRepository walletTx, StoreService store,
                      VipAccessService access, CloudinaryService cloudinary, ProfileSyncService profileSync,
                      SocketIOServer server, SocketUserResolver socketUserResolver,
                      PaymentOrderRepository paymentOrders,
                      @Value("${app.vip.seller-inr-per-coin:0.7}") double sellerInrPerCoin) {
        this.grants = grants;
        this.configs = configs;
        this.users = users;
        this.rooms = rooms;
        this.items = items;
        this.wallets = wallets;
        this.walletTx = walletTx;
        this.store = store;
        this.access = access;
        this.cloudinary = cloudinary;
        this.profileSync = profileSync;
        this.server = server;
        this.socketUserResolver = socketUserResolver;
        this.paymentOrders = paymentOrders;
        this.sellerInrPerCoin = sellerInrPerCoin;
    }

    /** Rupees recharged since a moment: online payments as paid, plus coin-seller coins at the seller rate. */
    private long rechargedRupees(String userId, Instant since) {
        long paid = paymentOrders.sumPaidInrSince(userId, since);
        long sellerCoins = walletTx.sumRechargeSince(userId, SELLER_TYPES, since);
        return paid + Math.round(sellerCoins * sellerInrPerCoin);
    }

    public static boolean isLevel(int level) {
        for (int l : LEVELS) if (l == level) return true;
        return false;
    }

    private static int shownIndex(int level) {
        for (int i = 0; i < SHOWN.length; i++) if (SHOWN[i] == level) return i;
        return -1;
    }

    // ------------------------------------------------------------------ level settings

    /** The 4 shown levels with what the admin saved, or the defaults. */
    @Transactional(readOnly = true)
    public List<VipLevelConfig> levelConfigs() {
        Map<Integer, VipLevelConfig> saved = new HashMap<>();
        for (VipLevelConfig c : configs.findAll()) saved.put(c.getLevel(), c);
        List<VipLevelConfig> out = new ArrayList<>();
        for (int i = 0; i < SHOWN.length; i++) {
            VipLevelConfig c = saved.get(SHOWN[i]);
            if (c == null) {
                c = new VipLevelConfig();
                c.setLevel(SHOWN[i]);
                c.setRechargeRequired(DEF_RECHARGE[i]);
                c.setDurationDays(WINDOW_DAYS);
                c.setImageBgPrice(DEF_IMAGE_BG[i]);
                c.setVideoBgPrice(DEF_VIDEO_BG[i]);
            }
            out.add(c);
        }
        return out;
    }

    private VipLevelConfig configOf(int level) {
        return levelConfigs().stream().filter(c -> c.getLevel() == level).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ granting

    /** Gives (or renews) one level. The new end replaces an older one of the same level. */
    @Transactional
    public VipGrant grant(String userId, int level, int days, String source, String givenBy, boolean restartCycle) {
        if (!isLevel(level)) throw ApiException.badRequest("Unknown VIP level");
        if (days < 1) throw ApiException.badRequest("Days must be at least 1");
        Instant now = Instant.now();
        VipGrant g = grants.findByUserIdAndLevel(userId, level).orElseGet(() -> {
            VipGrant n = new VipGrant();
            n.setUserId(userId);
            n.setLevel(level);
            return n;
        });
        g.setExpiresAt(now.plus(days, ChronoUnit.DAYS));
        g.setSource(source);
        g.setGivenBy(givenBy);
        if (restartCycle) g.setCycleStartAt(now);
        g.setUpdatedAt(now);
        grants.save(g);
        recompute(userId);
        return g;
    }

    /** Takes one level away. */
    @Transactional
    public void revoke(String userId, int level) {
        grants.findByUserIdAndLevel(userId, level).ifPresent(grants::delete);
        recompute(userId);
    }

    /** Copies the user's highest live level onto their row, refreshes worn VIP items and tells their open apps. */
    @Transactional
    public void recompute(String userId) {
        User me = users.findById(userId).orElse(null);
        if (me == null) return;
        VipGrant best = null;
        for (VipGrant g : grants.findByUserIdAndExpiresAtAfter(userId, Instant.now())) {
            if (best == null || g.getLevel() > best.getLevel()
                    || (g.getLevel() == best.getLevel() && g.getExpiresAt().isAfter(best.getExpiresAt()))) best = g;
        }
        me.setVipTier(best == null ? 0 : best.getLevel());
        me.setVipTierExpiresAt(best == null ? null : best.getExpiresAt());
        users.save(me);
        store.refreshVipWearables(userId);
        socketUserResolver.refreshClients(server, me);
    }

    /** Runs every few minutes: anyone whose copied level ended gets recalculated (they may still hold a lower one). */
    @Transactional
    public int sweepExpired() {
        List<String> ids = users.findVipExpiredIds(Instant.now());
        for (String id : ids) {
            try {
                recompute(id);
            } catch (Exception e) {
                log.warn("Could not refresh VIP of {}", id, e);
            }
        }
        return ids.size();
    }

    // ------------------------------------------------------------------ automatic rules

    /**
     * Coins were just added by a recharge (online payment or coin seller). Counts the recharges inside the window (only the
     * ones after the current level was earned when one is active) and gives the level they reach. Never throws: a problem
     * here must not undo the payment.
     */
    public void onRecharge(String userId) {
        try {
            Instant now = Instant.now();
            Instant windowStart = now.minus(WINDOW_DAYS, ChronoUnit.DAYS);
            // an AUTO level already running: only recharges after it was earned count towards the next one
            Instant since = windowStart;
            for (VipGrant g : grants.findByUserIdAndExpiresAtAfter(userId, now)) {
                if (VipGrant.AUTO.equals(g.getSource()) && g.getCycleStartAt() != null && g.getCycleStartAt().isAfter(since)) {
                    since = g.getCycleStartAt();
                }
            }
            long earned = rechargedRupees(userId, since);
            VipLevelConfig reached = null;
            for (VipLevelConfig c : levelConfigs()) {
                if (c.getRechargeRequired() > 0 && earned >= c.getRechargeRequired()) reached = c; // highest threshold wins
            }
            if (reached == null) return;
            grant(userId, reached.getLevel(), Math.max(1, reached.getDurationDays()), VipGrant.AUTO, null, true);
            log.info("VIP {} earned by {} (Rs {} recharged)", reached.getLevel(), userId, earned);
        } catch (Exception e) {
            log.warn("VIP check after recharge failed for {}", userId, e);
        }
    }

    /** A host joined an agency: VIP 2 for 30 days (again every time they join one). Never throws. */
    public void onAgencyJoin(String userId) {
        try {
            grant(userId, 2, AGENCY_DAYS, VipGrant.AGENCY, null, false);
        } catch (Exception e) {
            log.warn("VIP 2 for new host {} failed", userId, e);
        }
    }

    // ------------------------------------------------------------------ app side

    @Transactional(readOnly = true)
    public Map<String, Object> status(User user) {
        User me = users.findById(user.getId()).orElseThrow(() -> ApiException.notFound("User not found"));
        return buildStatus(me);
    }

    private Map<String, Object> buildStatus(User me) {
        Instant now = Instant.now();
        List<VipGrant> live = access.active(me.getId());
        VipGrant shownGrant = live.stream().filter(g -> g.getLevel() >= 5).findFirst().orElse(null); // 2 and 4 are not shown
        int shownLevel = shownGrant == null ? 0 : shownGrant.getLevel();

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("isVip", shownLevel >= 5);
        m.put("level", shownLevel);
        m.put("expiresAt", shownGrant == null ? null : shownGrant.getExpiresAt().toString());
        m.put("wallet", wallets.getBalance(me.getId()));

        // recharge progress (rupees): recharges since the running AUTO level was earned (or the last 15 days)
        Instant since = now.minus(WINDOW_DAYS, ChronoUnit.DAYS);
        for (VipGrant g : live) {
            if (VipGrant.AUTO.equals(g.getSource()) && g.getCycleStartAt() != null && g.getCycleStartAt().isAfter(since)) since = g.getCycleStartAt();
        }
        long earned = rechargedRupees(me.getId(), since);
        m.put("recharged", earned);
        m.put("windowDays", WINDOW_DAYS);

        List<Map<String, Object>> levels = new ArrayList<>();
        Map<Integer, List<Map<String, Object>>> itemsByLevel = store.vipItemsByLevel();
        for (VipLevelConfig c : levelConfigs()) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("level", c.getLevel());
            l.put("rechargeRequired", c.getRechargeRequired());
            l.put("durationDays", c.getDurationDays());
            l.put("imageBgPrice", c.getImageBgPrice());
            l.put("videoBgPrice", c.getVideoBgPrice());
            l.put("videoAvatar", true);
            l.put("sendPictures", true);
            l.put("items", itemsByLevel.getOrDefault(c.getLevel(), List.of()));
            levels.add(l);
        }
        m.put("levels", levels);
        m.put("unlocked", shownLevel);

        Map<String, Object> bg = null;
        if (me.customBgActive()) {
            bg = new LinkedHashMap<>();
            bg.put("kind", me.getCustomBgKind() == null ? "image" : me.getCustomBgKind());
            bg.put("imageUrl", StoreService.customBgImage(me));
            bg.put("thumbUrl", StoreService.customBgThumb(me));
            bg.put("videoUrl", "video".equals(me.getCustomBgKind()) ? me.getCustomBgUrl() : null);
            bg.put("expiresAt", me.getCustomBgExpiresAt().toString());
        }
        m.put("customBackground", bg);
        m.put("avatarVideoUrl", me.activeAvatarVideoUrl());
        return m;
    }

    /**
     * Own room background for 7 days. kind = "image" or "video". Costs what the user's level says (free at VIP 8); swapping
     * the picture while the 7 days of the same kind are still running costs nothing.
     */
    @Transactional
    public Map<String, Object> uploadBackground(User user, MultipartFile file, String kindParam) {
        String kind = "video".equalsIgnoreCase(kindParam) ? "video" : "image";
        User me = users.lockById(user.getId()).orElseThrow(() -> ApiException.notFound("User not found"));
        int level = access.level(me.getId());
        if (level < MIN_OWN_BG_LEVEL) throw ApiException.forbidden("Your own room background is for VIP 5 and above");
        VipLevelConfig cfg = configOf(level);
        long price = "video".equals(kind) ? cfg.getVideoBgPrice() : cfg.getImageBgPrice();
        if (price < 0) {
            throw ApiException.forbidden("video".equals(kind) ? "Video backgrounds are not available at your VIP level yet" : "Picture backgrounds are not available at your VIP level");
        }
        if (file == null || file.isEmpty()) throw ApiException.unprocessable("Choose a " + kind);

        byte[] head = head(file);
        if ("video".equals(kind)) {
            if (file.getSize() > MAX_BG_VIDEO_BYTES) throw ApiException.unprocessable("Video must be under 4 MB");
            if (!looksLikeVideo(head)) throw ApiException.unprocessable("Use an MP4, MOV or WebM video");
        } else {
            if (file.getSize() > MAX_BG_IMAGE_BYTES) throw ApiException.unprocessable("Picture must be under 5 MB");
            if (!looksLikeImage(head)) throw ApiException.unprocessable("Use a JPG, PNG or WebP picture");
        }

        Instant now = Instant.now();
        boolean swap = me.customBgActive() && kind.equals(me.getCustomBgKind() == null ? "image" : me.getCustomBgKind());
        if (!swap && price > 0) {
            wallets.adjust(me.getId(), WalletService.COINS, -price, "VIP_BG_BUY", UUID.randomUUID().toString(),
                    "Own room " + kind + " background (" + BG_DAYS + " days)");
        }

        CloudinaryService.MediaResult up = cloudinary.uploadMedia(file, "commengine/vip-backgrounds", kind);
        String oldId = me.getCustomBgPublicId();
        String oldKind = "video".equals(me.getCustomBgKind()) ? "video" : "image";
        me.setCustomBgUrl(up.url());
        me.setCustomBgPublicId(up.publicId());
        me.setCustomBgKind(kind);
        me.setCustomBgExpiresAt(swap ? me.getCustomBgExpiresAt() : now.plus(BG_DAYS, ChronoUnit.DAYS));
        users.save(me);
        cloudinary.delete(oldId, oldKind); // the replaced file is not kept

        rooms.refreshCustomBackground(me.getId(), StoreService.customBgImage(me), StoreService.customBgThumb(me),
                "video".equals(kind) ? up.url() : null, me.getCustomBgExpiresAt());
        return buildStatus(me);
    }

    /** Short looping video profile picture (VIP 5+, 3 MB max). The old one is deleted. */
    @Transactional
    public Map<String, Object> uploadAvatarVideo(User user, MultipartFile file) {
        User me = users.lockById(user.getId()).orElseThrow(() -> ApiException.notFound("User not found"));
        if (access.level(me.getId()) < MIN_AVATAR_VIDEO_LEVEL) throw ApiException.forbidden("A video profile picture is for VIP 5 and above");
        if (file == null || file.isEmpty()) throw ApiException.unprocessable("Choose a video");
        if (file.getSize() > MAX_AVATAR_VIDEO_BYTES) throw ApiException.unprocessable("Video must be under 3 MB");
        if (!looksLikeVideo(head(file))) throw ApiException.unprocessable("Use an MP4, MOV or WebM video");

        CloudinaryService.MediaResult up = cloudinary.uploadMedia(file, "commengine/avatar-videos", "video");
        String old = me.getAvatarVideoPublicId();
        me.setAvatarVideoUrl(up.url());
        me.setAvatarVideoPublicId(up.publicId());
        users.save(me);
        cloudinary.delete(old, "video");
        profileSync.profileChanged(me.getId());
        return buildStatus(me);
    }

    @Transactional
    public Map<String, Object> removeAvatarVideo(User user) {
        User me = users.lockById(user.getId()).orElseThrow(() -> ApiException.notFound("User not found"));
        String old = me.getAvatarVideoPublicId();
        me.setAvatarVideoUrl(null);
        me.setAvatarVideoPublicId(null);
        users.save(me);
        cloudinary.delete(old, "video");
        profileSync.profileChanged(me.getId());
        return buildStatus(me);
    }

    private static byte[] head(MultipartFile f) {
        try {
            byte[] all = f.getBytes();
            return Arrays.copyOf(all, Math.min(all.length, 16));
        } catch (IOException e) {
            throw ApiException.unprocessable("Could not read the file");
        }
    }

    static boolean looksLikeImage(byte[] h) {
        if (h.length < 12) return false;
        boolean png = (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G';
        boolean jpg = (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF;
        boolean webp = h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P';
        return png || jpg || webp;
    }

    /** MP4 / MOV ("ftyp" at byte 4) or WebM / Matroska (EBML header). */
    static boolean looksLikeVideo(byte[] h) {
        if (h.length < 12) return false;
        boolean mp4 = h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p';
        boolean webm = (h[0] & 0xFF) == 0x1A && (h[1] & 0xFF) == 0x45 && (h[2] & 0xFF) == 0xDF && (h[3] & 0xFF) == 0xA3;
        return mp4 || webm;
    }

    // ------------------------------------------------------------------ officials

    private User resolveUser(String ref) {
        String r = ref == null ? "" : ref.trim().replaceFirst("^#", "");
        if (r.isEmpty()) throw ApiException.badRequest("Enter the user's ID");
        return users.findByPublicId(r).or(() -> users.findById(r)).orElseThrow(() -> ApiException.notFound("No user with that ID"));
    }

    /** A super admin gives VIP 4 (at most 15 days). */
    @Transactional
    public Map<String, Object> superAdminGive(User caller, String userRef, int days) {
        if (caller == null || !caller.isSuperAdmin()) throw ApiException.forbidden("Only a super admin can give this");
        if (days < 1 || days > SUPER_ADMIN_MAX_DAYS) throw ApiException.badRequest("VIP 4 can be given for 1 to " + SUPER_ADMIN_MAX_DAYS + " days");
        User receiver = resolveUser(userRef);
        if (receiver.isBanned()) throw ApiException.badRequest("This user is banned");
        VipGrant g = grant(receiver.getId(), 4, days, VipGrant.SUPER_ADMIN, caller.getId(), false);
        return grantJson(receiver, g);
    }

    // ------------------------------------------------------------------ admin panel

    private static int maxDaysForAdmin(int level) {
        return level == 2 ? AGENCY_DAYS : level == 4 ? SUPER_ADMIN_MAX_DAYS : ADMIN_MAX_DAYS;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> adminList() {
        Instant now = Instant.now();
        Map<Integer, Long> counts = new HashMap<>();
        for (Object[] row : grants.countActiveByLevel(now)) counts.put(((Number) row[0]).intValue(), ((Number) row[1]).longValue());
        Map<Integer, VipLevelConfig> cfg = new HashMap<>();
        levelConfigs().forEach(c -> cfg.put(c.getLevel(), c));

        List<Map<String, Object>> levels = new ArrayList<>();
        for (int level : LEVELS) {
            Map<String, Object> l = new LinkedHashMap<>();
            l.put("level", level);
            l.put("name", "VIP " + level);
            l.put("hidden", level == 2 || level == 4); // not shown in the app's VIP page / store
            l.put("rule", ruleText(level));
            l.put("activeMembers", counts.getOrDefault(level, 0L));
            l.put("maxGiveDays", maxDaysForAdmin(level));
            VipLevelConfig c = cfg.get(level);
            l.put("configurable", c != null);
            if (c != null) {
                l.put("rechargeRequired", c.getRechargeRequired());
                l.put("durationDays", c.getDurationDays());
                l.put("imageBgPrice", c.getImageBgPrice());
                l.put("videoBgPrice", c.getVideoBgPrice());
            }
            levels.add(l);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("levels", levels);
        return m;
    }

    private static String ruleText(int level) {
        return switch (level) {
            case 2 -> "Given automatically for 1 month when a host joins an agency. Can use VIP 2 items.";
            case 4 -> "Given by a super admin (app) or the admin panel, at most 15 days. Can send pictures in chats.";
            case 5 -> "Earned by recharging the set rupee amount within 15 days; lasts 15 days. Video profile picture, VIP 5 items, own room background.";
            case 6 -> "Earned by recharging the set rupee amount within 15 days; lasts 15 days. Video profile picture, VIP 6 items, own picture and video room background.";
            case 7 -> "Earned by recharging the set rupee amount within 15 days; lasts 15 days. Video profile picture, VIP 7 items, own picture and video room background.";
            default -> "Earned by recharging the set rupee amount within 15 days (or given from the admin panel). Free own picture and video room background.";
        };
    }

    @Transactional
    public Map<String, Object> adminSetLevel(int level, Long rechargeRequired, Integer durationDays, Long imageBgPrice, Long videoBgPrice) {
        if (shownIndex(level) < 0) throw ApiException.badRequest("Only VIP 5, 6, 7 and 8 have settings");
        VipLevelConfig c = configs.findById(level).orElseGet(() -> {
            VipLevelConfig d = configOf(level);
            VipLevelConfig n = new VipLevelConfig();
            n.setLevel(level);
            n.setRechargeRequired(d.getRechargeRequired());
            n.setDurationDays(d.getDurationDays());
            n.setImageBgPrice(d.getImageBgPrice());
            n.setVideoBgPrice(d.getVideoBgPrice());
            return n;
        });
        if (rechargeRequired != null) {
            if (rechargeRequired < 1 || rechargeRequired > MAX_RUPEES) throw ApiException.unprocessable("Recharge amount must be between Rs 1 and Rs " + MAX_RUPEES);
            c.setRechargeRequired(rechargeRequired);
        }
        if (durationDays != null) {
            if (durationDays < 1 || durationDays > 365) throw ApiException.unprocessable("Days must be between 1 and 365");
            c.setDurationDays(durationDays);
        }
        if (imageBgPrice != null) {
            if (imageBgPrice < -1 || imageBgPrice > MAX_COINS) throw ApiException.unprocessable("Price must be 0 (free), -1 (not available) or more");
            c.setImageBgPrice(imageBgPrice);
        }
        if (videoBgPrice != null) {
            if (videoBgPrice < -1 || videoBgPrice > MAX_COINS) throw ApiException.unprocessable("Price must be 0 (free), -1 (not available) or more");
            c.setVideoBgPrice(videoBgPrice);
        }
        c.setUpdatedAt(Instant.now());
        configs.save(c);
        return adminList();
    }

    /** The admin panel gives any level to a user (by 7-digit ID). */
    @Transactional
    public Map<String, Object> adminGive(String adminId, String userRef, int level, int days) {
        if (!isLevel(level)) throw ApiException.badRequest("Pick VIP 2, 4, 5, 6, 7 or 8");
        int max = maxDaysForAdmin(level);
        if (days < 1 || days > max) throw ApiException.badRequest("VIP " + level + " can be given for 1 to " + max + " days");
        User receiver = resolveUser(userRef);
        if (receiver.isBanned()) throw ApiException.badRequest("This user is banned");
        VipGrant g = grant(receiver.getId(), level, days, VipGrant.ADMIN, adminId, false);
        return grantJson(receiver, g);
    }

    @Transactional
    public void adminRevoke(String userRef, int level) {
        User u = resolveUser(userRef);
        revoke(u.getId(), level);
    }

    /** Active VIP holders, newest end first. level 0 = all levels. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> adminMembers(int level) {
        Instant now = Instant.now();
        List<VipGrant> list = level > 0
                ? grants.findByLevelAndExpiresAtAfterOrderByExpiresAtDesc(level, now, PageRequest.of(0, 100))
                : grants.findByExpiresAtAfterOrderByExpiresAtDesc(now, PageRequest.of(0, 100));
        Map<String, User> byId = new HashMap<>();
        users.findAllById(list.stream().map(VipGrant::getUserId).distinct().toList()).forEach(u -> byId.put(u.getId(), u));
        List<Map<String, Object>> out = new ArrayList<>();
        for (VipGrant g : list) out.add(grantJson(byId.get(g.getUserId()), g));
        return out;
    }

    private static Map<String, Object> grantJson(User u, VipGrant g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("userId", g.getUserId());
        m.put("publicId", u == null ? null : u.getPublicId());
        m.put("name", u == null ? null : u.getName());
        m.put("avatarUrl", u == null ? null : u.getAvatarUrl());
        m.put("level", g.getLevel());
        m.put("source", g.getSource());
        m.put("expiresAt", g.getExpiresAt().toString());
        return m;
    }
}
