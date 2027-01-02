package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.DtoMapper;
import com.commengine.dto.SendGiftRequest;
import com.commengine.entity.AudioRoom;
import com.commengine.entity.Gift;
import com.commengine.entity.GiftCategory;
import com.commengine.entity.RoomStatus;
import com.commengine.entity.User;
import com.commengine.entity.VideoRoom;
import com.commengine.repository.AudioRoomRepository;
import com.commengine.repository.GiftCategoryRepository;
import com.commengine.repository.GiftRepository;
import com.commengine.repository.UserRepository;
import com.commengine.repository.VideoRoomRepository;
import com.commengine.repository.VideoRoomViewerRepository;
import com.commengine.socket.AudioRoomLiveState;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Gifts: sender pays COINS, receiver earns BEANS (100% of the price, 1 coin = 1 bean), everyone in the room sees it. */
@Service
public class GiftService {

    private static final int BEAN_PERCENT = 100;
    /** Lucky gifts: the receiver gets only this share of the coin value as beans. */
    private static final long LUCKY_BEAN_PERCENT = 40;

    /** Limits for what the admin can upload. */
    private static final long MAX_IMAGE_BYTES = 5L * 1024 * 1024;
    private static final long MAX_VIDEO_BYTES = 20L * 1024 * 1024;
    private static final double MAX_VIDEO_SECONDS = 10.5; // "10 seconds" with a little slack for container rounding
    private static final long MAX_PRICE = 1_000_000;

    private final WalletService walletService;
    private final UserRepository userRepository;
    private final AudioRoomRepository audioRoomRepository;
    private final VideoRoomRepository videoRoomRepository;
    private final VideoRoomViewerRepository videoViewerRepository;
    private final AudioRoomLiveState audioState;
    private final SocketIOServer server;
    private final GiftRepository giftRepository;
    private final GiftCategoryRepository categoryRepository;
    private final CloudinaryService cloudinaryService;
    private final LevelService levelService;
    private final RankingService rankingService;
    private final PkService pkService;
    private final VideoPkService videoPkService;

    public GiftService(WalletService walletService, UserRepository userRepository,
                       AudioRoomRepository audioRoomRepository, VideoRoomRepository videoRoomRepository,
                       AudioRoomLiveState audioState, SocketIOServer server,
                       GiftRepository giftRepository, GiftCategoryRepository categoryRepository, CloudinaryService cloudinaryService,
                       LevelService levelService, RankingService rankingService,
                       VideoRoomViewerRepository videoViewerRepository, PkService pkService, VideoPkService videoPkService) {
        this.pkService = pkService;
        this.videoPkService = videoPkService;
        this.videoViewerRepository = videoViewerRepository;
        this.walletService = walletService;
        this.userRepository = userRepository;
        this.audioRoomRepository = audioRoomRepository;
        this.videoRoomRepository = videoRoomRepository;
        this.audioState = audioState;
        this.server = server;
        this.giftRepository = giftRepository;
        this.categoryRepository = categoryRepository;
        this.cloudinaryService = cloudinaryService;
        this.levelService = levelService;
        this.rankingService = rankingService;
    }

    // ------------------------------------------------------------------ app side

    /** The gift shelf the app shows: active gifts only. */
    public List<Map<String, Object>> catalog(User user) {
        return giftRepository.findByActiveTrueOrderBySortOrderAscPriceAscCreatedAtAsc().stream()
                .filter(g -> g.visibleTo(user.getId()))
                .map(this::toJson).toList();
    }

    /** Tabs for the app's gift sheet, in admin order. Empty categories are left out so the app never shows a blank tab. */
    public List<Map<String, Object>> catalogCategories(User user) {
        java.util.Set<String> used = giftRepository.findByActiveTrueOrderBySortOrderAscPriceAscCreatedAtAsc().stream()
                .filter(g -> g.visibleTo(user.getId())).map(Gift::getCategoryId).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        return categoryRepository.findAllByOrderBySortOrderAscCreatedAtAsc().stream()
                .filter(c -> c.isLucky() || used.contains(c.getId())) // Lucky Gift is always shown
                .map(c -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", c.getId());
                    m.put("name", c.getName());
                    return m;
                }).toList();
    }

    /** Shape sent to the app (shelf) and inside the gift:received socket event. */
    private Map<String, Object> toJson(Gift g) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", g.getId());
        m.put("name", g.getName());
        m.put("emoji", cleanText(g.getEmoji()));
        m.put("imageUrl", imageDelivery(cleanUrl(g.getImageUrl())));
        m.put("videoUrl", cleanUrl(g.getVideoUrl()));
        m.put("videoDisplay", "FULLSCREEN".equals(g.getVideoDisplay()) ? "FULLSCREEN" : "MINI"); // null (old rows) = MINI
        m.put("price", g.getPrice());
        m.put("categoryId", g.getCategoryId());
        m.put("lucky", isLucky(g));
        return m;
    }

    /** Rows saved with a literal "undefined"/"null" (a classic form-data slip) must not reach the app as real values. */
    private static String cleanText(String v) {
        if (v == null) return null;
        String t = v.trim();
        return (t.isEmpty() || t.equalsIgnoreCase("undefined") || t.equalsIgnoreCase("null")) ? null : t;
    }

    /**
     * Serve gift pictures as a small standard PNG (max 256px) instead of the original upload. Admin uploads can be
     * up to 5 MB, in odd formats (CMYK JPEG, animated WebP...) that load slowly or not at all on phones; with 8-12
     * gifts on screen that shows up as blank gift cards. Cloudinary converts on the fly and caches the result.
     */
    private static String imageDelivery(String url) {
        if (url == null) return null;
        String marker = "/image/upload/";
        int i = url.indexOf(marker);
        if (i < 0 || !url.contains("res.cloudinary.com")) return url;
        return url.substring(0, i + marker.length()) + "c_limit,w_256,h_256,f_png,q_auto/" + url.substring(i + marker.length());
    }

    private static String cleanUrl(String v) {
        String t = cleanText(v);
        return (t != null && t.regionMatches(true, 0, "http", 0, 4)) ? t : null;
    }

    // ------------------------------------------------------------------ admin side

    public List<Map<String, Object>> adminList() {
        return giftRepository.findAllByOrderBySortOrderAscPriceAscCreatedAtAsc().stream().map(g -> {
            Map<String, Object> m = toJson(g);
            m.put("active", g.isActive());
            m.put("sortOrder", g.getSortOrder());
            m.put("createdAt", g.getCreatedAt());
            return m;
        }).toList();
    }

    @Transactional
    public Map<String, Object> adminCreate(String name, long price, Integer sortOrder, MultipartFile image, MultipartFile video, String videoDisplay, String categoryId) {
        String cleanName = cleanName(name);
        checkPrice(price);
        if (image == null || image.isEmpty()) throw ApiException.unprocessable("Gift image is required");

        Gift g = new Gift();
        g.setName(cleanName);
        g.setPrice(price);
        g.setSortOrder(sortOrder == null ? 0 : sortOrder);
        g.setCategoryId(resolveCategory(categoryId));
        if (videoDisplay != null && !videoDisplay.isBlank()) g.setVideoDisplay(cleanVideoDisplay(videoDisplay));
        attachImage(g, image);
        try {
            if (video != null && !video.isEmpty()) attachVideo(g, video);
        } catch (RuntimeException e) {
            cloudinaryService.delete(g.getImagePublicId(), "image"); // don't leave the image orphaned
            throw e;
        }
        giftRepository.save(g);
        return adminRow(g);
    }

    @Transactional
    public Map<String, Object> adminUpdate(String id, String name, Long price, Integer sortOrder, Boolean active,
                                           MultipartFile image, MultipartFile video, boolean removeVideo, String videoDisplay, String categoryId) {
        Gift g = giftRepository.findById(id).orElseThrow(() -> ApiException.notFound("Gift not found"));
        if (name != null) g.setName(cleanName(name));
        if (price != null) { checkPrice(price); g.setPrice(price); }
        if (sortOrder != null) g.setSortOrder(sortOrder);
        if (active != null) g.setActive(active);
        if (categoryId != null) g.setCategoryId(resolveCategory(categoryId)); // "" clears it
        if (videoDisplay != null && !videoDisplay.isBlank()) g.setVideoDisplay(cleanVideoDisplay(videoDisplay));

        if (image != null && !image.isEmpty()) {
            String oldId = g.getImagePublicId();
            attachImage(g, image);
            cloudinaryService.delete(oldId, "image");
        }
        if (video != null && !video.isEmpty()) {
            String oldId = g.getVideoPublicId();
            attachVideo(g, video);
            cloudinaryService.delete(oldId, "video");
        } else if (removeVideo && g.getVideoUrl() != null) {
            cloudinaryService.delete(g.getVideoPublicId(), "video");
            g.setVideoUrl(null);
            g.setVideoPublicId(null);
        }
        g.setUpdatedAt(Instant.now());
        giftRepository.save(g);
        return adminRow(g);
    }

    @Transactional
    public void adminDelete(String id) {
        Gift g = giftRepository.findById(id).orElseThrow(() -> ApiException.notFound("Gift not found"));
        giftRepository.delete(g);
        cloudinaryService.delete(g.getImagePublicId(), "image");
        cloudinaryService.delete(g.getVideoPublicId(), "video");
    }

    // ---- categories (admin)

    public List<Map<String, Object>> adminCategories() {
        return categoryRepository.findAllByOrderBySortOrderAscCreatedAtAsc().stream().map(this::categoryRow).toList();
    }

    @Transactional
    public Map<String, Object> adminCreateCategory(String name, Integer sortOrder) {
        String n = cleanCategoryName(name);
        if (categoryRepository.existsByNameIgnoreCase(n)) throw ApiException.conflict("A category named \"" + n + "\" already exists");
        GiftCategory c = new GiftCategory();
        c.setName(n);
        c.setSortOrder(sortOrder != null ? sortOrder : (int) categoryRepository.count());
        categoryRepository.save(c);
        return categoryRow(c);
    }

    @Transactional
    public Map<String, Object> adminUpdateCategory(String id, String name, Integer sortOrder) {
        GiftCategory c = categoryRepository.findById(id).orElseThrow(() -> ApiException.notFound("Category not found"));
        if (name != null) {
            String n = cleanCategoryName(name);
            if (categoryRepository.existsByNameIgnoreCaseAndIdNot(n, id)) throw ApiException.conflict("A category named \"" + n + "\" already exists");
            c.setName(n);
        }
        if (sortOrder != null) c.setSortOrder(sortOrder);
        categoryRepository.save(c);
        return categoryRow(c);
    }

    /** Gifts are kept; they just lose the category (and show under "Gifts"). */
    @Transactional
    public void adminDeleteCategory(String id) {
        GiftCategory c = categoryRepository.findById(id).orElseThrow(() -> ApiException.notFound("Category not found"));
        if (c.isLucky()) throw ApiException.badRequest("The Lucky Gift category is built in and can't be deleted");
        giftRepository.clearCategory(id);
        categoryRepository.delete(c);
    }

    private Map<String, Object> categoryRow(GiftCategory c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getId());
        m.put("name", c.getName());
        m.put("sortOrder", c.getSortOrder());
        m.put("giftCount", giftRepository.countByCategoryId(c.getId()));
        return m;
    }

    private static String cleanCategoryName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 30) throw ApiException.unprocessable("Category name must be 1-30 characters");
        return n;
    }

    /** blank = no category; otherwise it must exist. */
    private String resolveCategory(String categoryId) {
        if (categoryId == null || categoryId.isBlank() || categoryId.equalsIgnoreCase("null") || categoryId.equalsIgnoreCase("undefined")) return null;
        if (!categoryRepository.existsById(categoryId)) throw ApiException.unprocessable("That category no longer exists");
        return categoryId;
    }

    private Map<String, Object> adminRow(Gift g) {
        Map<String, Object> m = toJson(g);
        m.put("active", g.isActive());
        m.put("sortOrder", g.getSortOrder());
        m.put("createdAt", g.getCreatedAt());
        return m;
    }

    /** "MINI" or "FULLSCREEN" (any case); anything else is rejected. */
    private static String cleanVideoDisplay(String v) {
        String t = v.trim().toUpperCase();
        if (!t.equals("MINI") && !t.equals("FULLSCREEN")) throw ApiException.unprocessable("Video display must be MINI or FULLSCREEN");
        return t;
    }

    private static String cleanName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 60) throw ApiException.unprocessable("Gift name must be 1-60 characters");
        return n;
    }

    private static void checkPrice(long price) {
        if (price < 1 || price > MAX_PRICE) throw ApiException.unprocessable("Price must be between 1 and " + MAX_PRICE + " coins");
    }

    private void attachImage(Gift g, MultipartFile image) {
        String type = image.getContentType() == null ? "" : image.getContentType();
        if (!(type.equals("image/png") || type.equals("image/jpeg") || type.equals("image/webp"))) {
            throw ApiException.unprocessable("Gift image must be PNG, JPG or WebP");
        }
        if (image.getSize() > MAX_IMAGE_BYTES) throw ApiException.unprocessable("Gift image must be under 5 MB");
        CloudinaryService.MediaResult up = cloudinaryService.uploadMedia(image, "commengine/gifts", "image");
        g.setImageUrl(up.url());
        g.setImagePublicId(up.publicId());
    }

    private void attachVideo(Gift g, MultipartFile video) {
        // MP4 only: every phone plays it, so the clip never silently fails in someone's room.
        if (!"video/mp4".equals(video.getContentType())) throw ApiException.unprocessable("Gift video must be an MP4 file");
        if (video.getSize() > MAX_VIDEO_BYTES) throw ApiException.unprocessable("Gift video must be under 20 MB");
        CloudinaryService.MediaResult up = cloudinaryService.uploadMedia(video, "commengine/gifts", "video");
        // Server-side length check (the admin page also checks in the browser, but never trust the client).
        if (up.duration() != null && up.duration() > MAX_VIDEO_SECONDS) {
            cloudinaryService.delete(up.publicId(), "video");
            throw ApiException.unprocessable("Gift video can be at most 10 seconds long");
        }
        g.setVideoUrl(up.url());
        g.setVideoPublicId(up.publicId());
    }

    /** A send worth MORE than this many coins (all receivers together) is announced to everyone. */
    private static final long BANNER_MIN_COINS = 25_000;
    /** From this many coins the announcement uses the purple "mega" banner. */
    private static final long BANNER_MEGA_COINS = 100_000;

    /** Announces a banner to every connected user, only after the coins are really saved. */
    private void announce(String kind, User sender, List<User> receivers, Gift gift, long coins) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("id", UUID.randomUUID().toString());
        event.put("kind", kind); // loot | gift | mega
        event.put("sender", DtoMapper.userBrief(sender));
        event.put("receiverName", receivers.get(0).getName());
        event.put("receiverCount", receivers.size());
        event.put("giftName", gift.getName());
        event.put("coins", coins);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                server.getBroadcastOperations().sendEvent("global:banner", event);
            }
        });
    }

    /** Updates the gift number under each receiver's seat, only after the gift is really saved. */
    private void countSeatGifts(String roomId, List<User> receivers, int count, long beans) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                boolean changed = false;
                for (User receiver : receivers) changed |= audioState.addGifts(roomId, receiver.getId(), count, beans);
                if (!changed) return;
                Map<String, Object> seatsMsg = new LinkedHashMap<>();
                seatsMsg.put("roomId", roomId);
                seatsMsg.put("seats", audioState.getSeats(roomId));
                seatsMsg.put("blockedSeats", audioState.getBlocked(roomId));
                server.getRoomOperations("audio-room:" + roomId).sendEvent("audio:seats-update", seatsMsg);
            }
        });
    }

    private boolean isLucky(Gift g) {
        return g.getCategoryId() != null && categoryRepository.existsByIdAndLuckyTrue(g.getCategoryId());
    }

    private boolean isWatching(String roomId, String userId) {
        return videoViewerRepository.findByRoomIdAndUserId(roomId, userId).filter(v -> v.getLeftAt() == null).isPresent();
    }

    @Transactional
    public Map<String, Object> send(User sender, SendGiftRequest req) {
        if (sender.isGhost()) throw ApiException.badRequest("Turn off ghost mode to send gifts");
        Gift gift = giftRepository.findById(req.getGiftId()).filter(Gift::isActive).filter(g -> g.visibleTo(sender.getId()))
                .orElseThrow(() -> ApiException.badRequest("This gift is no longer available"));

        // one receiver (old clients) or several (multi-select / gift all); duplicates dropped, order kept
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        if (req.getReceiverIds() != null) req.getReceiverIds().stream().filter(i -> i != null && !i.isBlank()).forEach(ids::add);
        if (ids.isEmpty() && req.getReceiverId() != null && !req.getReceiverId().isBlank()) ids.add(req.getReceiverId());
        if (ids.isEmpty()) throw ApiException.badRequest("Choose who to send the gift to");
        if (ids.size() > 100) throw ApiException.badRequest("You can gift at most 100 people at once");

        List<User> receivers = new java.util.ArrayList<>();
        for (String rid : ids) {
            receivers.add(userRepository.findById(rid).orElseThrow(() -> ApiException.notFound("Receiver not found")));
        }

        String channel;
        boolean audio = "audio".equals(req.getRoomKind());
        if (audio) {
            AudioRoom room = audioRoomRepository.findById(req.getRoomId()).orElse(null);
            if (room == null || room.getStatus() != RoomStatus.ACTIVE) throw ApiException.notFound("Room not found or ended");
            if (!audioState.getMembers(room.getId()).contains(sender.getId())) {
                throw ApiException.forbidden("Join the room to send gifts");
            }
            // Anyone in the room can gift anyone in the room (seated or not, themselves included).
            for (User receiver : receivers) {
                boolean receiverIsHost = room.getHost().getId().equals(receiver.getId());
                boolean receiverInRoom = audioState.getMembers(room.getId()).contains(receiver.getId());
                if (!receiverIsHost && !receiverInRoom) throw ApiException.badRequest(receiver.getName() + " is no longer in the room");
            }
            channel = "audio-room:" + room.getId();
        } else if ("video".equals(req.getRoomKind())) {
            VideoRoom room = videoRoomRepository.findById(req.getRoomId()).orElse(null);
            if (room == null || room.getStatus() != RoomStatus.ACTIVE) throw ApiException.notFound("Live room not found or ended");
            // Same rule as an audio room: anyone in the stream can gift anyone in the stream (host, the mic guest,
            // other viewers, themselves included).
            String hostId = room.getHost().getId();
            if (!hostId.equals(sender.getId()) && !isWatching(room.getId(), sender.getId())) {
                throw ApiException.forbidden("Join the live to send gifts");
            }
            for (User receiver : receivers) {
                if (!hostId.equals(receiver.getId()) && !isWatching(room.getId(), receiver.getId())) {
                    throw ApiException.badRequest(receiver.getName() + " is no longer in the live");
                }
            }
            channel = "video-room:" + room.getId();
        } else {
            throw ApiException.badRequest("roomKind must be 'audio' or 'video'");
        }

        int count = req.getCount();
        boolean lucky = isLucky(gift);
        int multiplier = 1;
        if (lucky) {
            Integer m = req.getMultiplier();
            if (m == null || m < 1 || m > 999) throw ApiException.badRequest("Pick 1X to 999X");
            multiplier = m;
        }
        long total = gift.getPrice() * count * multiplier; // price for EACH receiver
        long lootBase = 0; // lucky cashback is worked out on everything actually paid, self-gifts included
        long beans = Math.max(1, total * (lucky ? LUCKY_BEAN_PERCENT : BEAN_PERCENT) / 100);
        Map<String, Object> giftJson = toJson(gift);

        // Developer gifts are free and give the receiver nothing of value (no beans, ranking or PK score),
        // otherwise a developer account could create unlimited beans.
        boolean free = sender.isDeveloper();

        // Everything below is one transaction: if the sender runs out of coins part-way, nobody gets a gift and nothing is charged.
        for (User receiver : receivers) {
            String ref = UUID.randomUUID().toString();

            if (!free) {
                walletService.adjust(sender.getId(), WalletService.COINS, -total, "GIFT_SENT", ref,
                        "Sent " + count + "x " + gift.getName() + " to " + receiver.getName());
                // Self-gifts get their own type so they never count as host earnings (agency diamonds / salary targets).
                boolean self = sender.getId().equals(receiver.getId());
                walletService.adjust(receiver.getId(), WalletService.BEANS, beans, self ? "SELF_GIFT_RECEIVED" : "GIFT_RECEIVED", ref,
                        "Got " + count + "x " + gift.getName() + " from " + sender.getName());

                // A gift to yourself counts in rankings, levels and PK scores, but not towards host earnings.
                lootBase += total;
                levelService.addReceived(receiver.getId(), total);
                rankingService.record(sender.getId(), receiver.getId(), total, req.getRoomId()); // feeds Star list / Contribution list (self-gifts too) + sender level
                if (audio) pkService.addScore(req.getRoomId(), sender.getId(), receiver.getId(), total); // PK battle score
                else videoPkService.addScore(req.getRoomId(), sender.getId(), receiver.getId(), total); // live video PK score
            }

            Map<String, Object> event = new LinkedHashMap<>();
            event.put("id", ref);
            event.put("roomKind", req.getRoomKind());
            event.put("roomId", req.getRoomId());
            event.put("gift", giftJson);
            event.put("count", count * multiplier);
            event.put("sender", DtoMapper.userBrief(sender));
            event.put("receiver", DtoMapper.userBrief(receiver));
            server.getRoomOperations(channel).sendEvent("gift:received", event);
        }
        // "count", not count * multiplier: the Lucky Gift multiplier is private to the sender
        if (audio) countSeatGifts(req.getRoomId(), receivers, count, free ? 0 : beans); // developer gifts earn nothing

        Map<String, Object> res = new LinkedHashMap<>();
        long cashback = 0;
        if (lucky && multiplier >= 10 && lootBase > 0) { // below 10X: no loot
            int percent = java.util.concurrent.ThreadLocalRandom.current().nextInt(10, 51); // 10..50
            cashback = lootBase * percent / 100;
            if (cashback > 0) {
                walletService.adjust(sender.getId(), WalletService.COINS, cashback, "LUCKY_CASHBACK",
                        UUID.randomUUID().toString(), "Lucky Gift loot from " + gift.getName());
            }
        }
        // lootBase = everything actually paid (0 for free developer gifts)
        if (lootBase > BANNER_MIN_COINS) {
            announce(lootBase >= BANNER_MEGA_COINS ? "mega" : "gift", sender, receivers, gift, lootBase);
        }
        if (cashback > 0) announce("loot", sender, receivers, gift, cashback);
        res.put("cashback", cashback);
        res.put("wallet", walletService.getBalance(sender.getId()));
        return res;
    }
}