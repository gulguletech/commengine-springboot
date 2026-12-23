package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.DtoMapper;
import com.commengine.entity.*;
import com.commengine.repository.AgencyRepository;
import com.commengine.repository.AudioRoomRepository;
import com.commengine.repository.BdProfileRepository;
import com.commengine.repository.DailyRewardDayRepository;
import com.commengine.repository.LevelConfigRepository;
import com.commengine.repository.StoreItemRepository;
import com.commengine.repository.UserItemRepository;
import com.commengine.repository.UserRepository;
import com.commengine.socket.SocketUserResolver;
import com.commengine.util.StoreMediaValidator;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The store. Four kinds of item (see StoreCategory), priced per day in coins, rented for a number of days.
 *
 * - Free items are usable by everyone. Paid items need a UserItem row that has not expired.
 * - FRAME / BUBBLE / ENTRY_EFFECT are "worn": one per category per user, copied onto the User row so every payload
 *   that carries a user (DtoMapper) shows it with no extra queries.
 * - BACKGROUND is not worn: the host picks one per audio room (copied onto the AudioRoom row).
 */
@Service
public class StoreService {

    /** Id a room's background carries when it is the host's own uploaded picture (VIP only). */
    public static final String CUSTOM_BG_ID = "custom";

    /** Rental lengths the app offers. */
    public static final List<Integer> DURATIONS = List.of(1, 3, 7, 15, 30);
    private static final long MAX_PRICE_PER_DAY = 1_000_000;
    private static final long MAX_HOLD_DAYS = 365;
    private static final Pattern HEX_COLOR = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    private final StoreItemRepository itemRepository;
    private final UserItemRepository userItemRepository;
    private final UserRepository userRepository;
    private final AudioRoomRepository roomRepository;
    private final WalletService walletService;
    private final CloudinaryService cloudinaryService;
    private final SocketIOServer server;
    private final SocketUserResolver socketUserResolver;
    private final DailyRewardDayRepository dailyRewardDays;
    private final LevelConfigRepository levelConfigs;
    private final BdProfileRepository bdProfiles;
    private final AgencyRepository agencyRepository;
    private final VipAccessService vipAccess;

    public StoreService(StoreItemRepository itemRepository, UserItemRepository userItemRepository,
                        UserRepository userRepository, AudioRoomRepository roomRepository,
                        WalletService walletService, CloudinaryService cloudinaryService,
                        SocketIOServer server, SocketUserResolver socketUserResolver,
                        DailyRewardDayRepository dailyRewardDays, LevelConfigRepository levelConfigs,
                        BdProfileRepository bdProfiles, AgencyRepository agencyRepository, VipAccessService vipAccess) {
        this.vipAccess = vipAccess;
        this.bdProfiles = bdProfiles;
        this.agencyRepository = agencyRepository;
        this.dailyRewardDays = dailyRewardDays;
        this.levelConfigs = levelConfigs;
        this.itemRepository = itemRepository;
        this.userItemRepository = userItemRepository;
        this.userRepository = userRepository;
        this.roomRepository = roomRepository;
        this.walletService = walletService;
        this.cloudinaryService = cloudinaryService;
        this.server = server;
        this.socketUserResolver = socketUserResolver;
    }

    // ================================================================== app side

    /** The shelf for one category, with this user's state on every item. (Not read-only: it may create the wallet row.) */
    @Transactional
    public Map<String, Object> catalog(User user, StoreCategory category) {
        User me = freshUser(user.getId());
        Map<String, UserItem> owned = ownedByItem(me.getId());
        int tier = me.vipLevel();
        boolean official = isOfficial(me) || me.isDeveloper();
        List<Map<String, Object>> items = itemRepository
                .findByCategoryAndActiveTrueOrderBySortOrderAscCreatedAtAsc(category).stream()
                .filter(i -> !i.isOfficialOnly() || official)
                .filter(i -> vipVisible(i, tier) && i.visibleTo(me.getId()))
                .map(i -> appJson(i, me, owned.get(i.getId()), tier)).toList();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("category", category);
        res.put("items", items);
        res.put("durations", DURATIONS);
        res.put("wallet", walletService.getBalance(me.getId()));
        res.put("isVip", tier >= 5);
        res.put("vipLevel", tier);
        res.put("isOfficial", official);
        return res;
    }

    /** Backpack: everything the user owns right now (paid, not expired), plus what is currently worn. */
    @Transactional(readOnly = true)
    public Map<String, Object> backpack(User user) {
        User me = freshUser(user.getId());
        List<UserItem> mine = userItemRepository.findByUserIdAndExpiresAtAfterOrderByExpiresAtAsc(me.getId(), Instant.now());
        Map<String, StoreItem> items = new HashMap<>();
        itemRepository.findAllById(mine.stream().map(UserItem::getItemId).toList()).forEach(i -> items.put(i.getId(), i));
        List<Map<String, Object>> list = new ArrayList<>();
        if (me.isDeveloper()) { // owns everything
            for (StoreItem i : itemRepository.findAll()) {
                if (i.isActive() && i.visibleTo(me.getId())) list.add(appJson(i, me, null, me.vipLevel()));
            }
            Map<String, Object> all = new LinkedHashMap<>();
            all.put("items", list);
            all.put("equipped", equippedJson(me));
            return all;
        }
        boolean official = isOfficial(me);
        for (UserItem ui : mine) {
            StoreItem item = items.get(ui.getItemId());
            if (item != null && ((item.isOfficialOnly() && !official) || !item.visibleTo(me.getId()))) continue;
            if (item != null && !item.isVipOnly()) list.add(appJson(item, me, ui, me.vipLevel()));
        }
        // the items of the user's VIP level (and the levels below) are in their backpack by default
        int tier = me.vipLevel();
        if (tier > 0) {
            for (StoreItem i : itemRepository.findByVipOnlyTrue()) {
                if (i.isActive() && i.visibleTo(me.getId()) && i.requiredVipLevel() <= tier && (!i.isOfficialOnly() || official)) list.add(appJson(i, me, null, tier));
            }
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("items", list);
        res.put("equipped", equippedJson(me));
        return res;
    }

    /**
     * Backgrounds this user may put in a room: their own uploaded picture (VIP), every free one, the paid ones they still
     * own, and every VIP one (usable for VIP members; shown locked for everyone else so they can find the VIP page).
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> usableBackgrounds(User user) {
        User me = freshUser(user.getId());
        int tier = me.vipLevel();
        boolean official = isOfficial(me) || me.isDeveloper();
        Map<String, UserItem> owned = ownedByItem(me.getId());
        List<Map<String, Object>> out = new ArrayList<>();

        // the user's own bought background (7 days). The old VIP picture has no end date and can no longer be picked.
        if (me.customBgActive()) out.add(customJson(me));

        for (StoreItem i : itemRepository.findByCategoryAndActiveTrueOrderBySortOrderAscCreatedAtAsc(StoreCategory.BACKGROUND)) {
            if (i.isOfficialOnly() && !official) continue;
            if (!vipVisible(i, tier) || !i.visibleTo(me.getId())) continue;
            UserItem ui = owned.get(i.getId());
            if (i.isVipOnly() || i.isFree() || (ui != null && ui.isActive()) || me.isDeveloper()) out.add(unlockIf(me.isDeveloper(), appJson(i, null, ui, tier)));
        }
        // paid backgrounds the admin has since switched off stay usable until the rental ends
        for (UserItem ui : owned.values()) {
            if (!ui.isActive()) continue;
            if (out.stream().anyMatch(m -> ui.getItemId().equals(m.get("id")))) continue;
            itemRepository.findById(ui.getItemId())
                    .filter(i -> i.getCategory() == StoreCategory.BACKGROUND && !i.isFree() && !i.isVipOnly() && (!i.isOfficialOnly() || official))
                    .filter(i -> i.visibleTo(me.getId())).ifPresent(i -> out.add(appJson(i, null, ui, tier)));
        }
        return out;
    }

    /** The user's own bought background (picture or video), shaped like a store background so the picker can treat it the same. */
    private static Map<String, Object> customJson(User me) {
        boolean video = "video".equals(me.getCustomBgKind());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", CUSTOM_BG_ID);
        m.put("category", StoreCategory.BACKGROUND);
        m.put("name", video ? "My video background" : "My background");
        m.put("free", false);
        m.put("vipOnly", false);
        m.put("pricePerDay", 0);
        m.put("imageUrl", customBgImage(me));
        m.put("thumbUrl", customBgThumb(me));
        m.put("videoUrl", video ? me.getCustomBgUrl() : null);
        m.put("textColor", null);
        m.put("scrim", 0.35);
        m.put("usable", true);
        m.put("expiresAt", me.getCustomBgExpiresAt() == null ? null : me.getCustomBgExpiresAt().toString());
        m.put("equipped", false);
        return m;
    }

    /** Still picture of the user's own background (for a video: its first frame). */
    public static String customBgImage(User me) {
        return "video".equals(me.getCustomBgKind()) ? videoStill(me.getCustomBgUrl(), "c_fill,w_1080,h_1920,so_0,f_jpg,q_auto") : bgFull(me.getCustomBgUrl());
    }

    public static String customBgThumb(User me) {
        return "video".equals(me.getCustomBgKind()) ? videoStill(me.getCustomBgUrl(), "c_fill,w_270,h_480,so_0,f_jpg,q_auto") : bgThumb(me.getCustomBgUrl());
    }

    /** First frame of a Cloudinary video as a picture. */
    private static String videoStill(String url, String transformation) {
        if (url == null) return null;
        String marker = "/video/upload/";
        int at = url.indexOf(marker);
        if (at < 0 || !url.contains("res.cloudinary.com")) return url;
        String rest = url.substring(at + marker.length());
        int dot = rest.lastIndexOf('.');
        if (dot > rest.lastIndexOf('/')) rest = rest.substring(0, dot);
        return url.substring(0, at + marker.length()) + transformation + "/" + rest + ".jpg";
    }

    /** Full-size / thumbnail versions of an uploaded background (Cloudinary resizes on the fly). */
    public static String bgFull(String url) { return transform(url, "c_fill,w_1080,h_1920,f_jpg,q_auto"); }
    public static String bgThumb(String url) { return transform(url, "c_fill,w_270,h_480,f_jpg,q_auto"); }

    /**
     * A user's VIP level changed (earned, given, renewed or ended): the VIP frame / bubble / entry effect they wear and the
     * VIP backgrounds in their rooms last exactly as long as their level allows (a level that is gone ends them now).
     */
    @Transactional
    public void refreshVipWearables(String userId) {
        User me = freshUser(userId);
        Instant now = Instant.now();
        boolean changed = false;
        StoreItem it;
        if (me.getFrameItemId() != null && (it = vipItem(me.getFrameItemId())) != null) {
            me.setFrameExpiresAt(orNow(vipAccess.accessUntil(userId, it.requiredVipLevel()), now)); changed = true;
        }
        if (me.getBubbleItemId() != null && (it = vipItem(me.getBubbleItemId())) != null) {
            me.setBubbleExpiresAt(orNow(vipAccess.accessUntil(userId, it.requiredVipLevel()), now)); changed = true;
        }
        if (me.getEntryItemId() != null && (it = vipItem(me.getEntryItemId())) != null) {
            me.setEntryExpiresAt(orNow(vipAccess.accessUntil(userId, it.requiredVipLevel()), now)); changed = true;
        }
        if (changed) userRepository.save(me);

        for (StoreItem i : itemRepository.findByVipOnlyTrue()) {
            if (i.getCategory() == StoreCategory.BACKGROUND) {
                roomRepository.extendBackground(userId, i.getId(), orNow(vipAccess.accessUntil(userId, i.requiredVipLevel()), now));
            }
        }
    }

    private static Instant orNow(Instant until, Instant now) {
        return until != null ? until : now;
    }

    /** The item when it is a VIP item, else null. */
    private StoreItem vipItem(String itemId) {
        return itemRepository.findById(itemId).filter(StoreItem::isVipOnly).orElse(null);
    }

    /** VIP items of levels 2 and 4 are hidden from users below that level; 5-8 are shown to everyone (locked below). */
    private static boolean vipVisible(StoreItem i, int tier) {
        if (!i.isVipOnly()) return true;
        int need = i.requiredVipLevel();
        return need >= 5 || tier >= need;
    }

    /** For the app's VIP page: the shown levels' items (picture, name, category), by level. */
    @Transactional(readOnly = true)
    public Map<Integer, List<Map<String, Object>>> vipItemsByLevel() {
        Map<Integer, List<Map<String, Object>>> out = new HashMap<>();
        for (StoreItem i : itemRepository.findByVipOnlyTrue()) {
            if (!i.isActive() || i.isOfficialOnly() || i.getExclusiveUserId() != null) continue;
            int level = i.requiredVipLevel();
            if (level < 5) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", i.getId());
            m.put("category", i.getCategory());
            m.put("name", i.getName());
            m.put("thumbUrl", thumbUrl(i));
            m.put("imageUrl", withFit(i.getImageUrl(), i));
            out.computeIfAbsent(level, k -> new ArrayList<>()).add(m);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> buy(User user, String itemId, int days) {
        StoreItem item = purchasable(itemId, days, user.getId());
        Instant newExpiry = projectedExpiry(user.getId(), item, days);
        long total = item.getPricePerDay() * days;
        String ref = UUID.randomUUID().toString();
        if (!freshUser(user.getId()).isDeveloper()) {
            walletService.adjust(user.getId(), WalletService.COINS, -total, "STORE_BUY", ref,
                    "Bought " + item.getName() + " for " + days + (days == 1 ? " day" : " days"));
        }
        grant(user.getId(), item, newExpiry);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("itemId", item.getId());
        res.put("expiresAt", newExpiry.toString());
        res.put("wallet", walletService.getBalance(user.getId()));
        return res;
    }

    /** Buy an item as a present: the sender pays, the receiver gets the days. */
    @Transactional
    public Map<String, Object> send(User sender, String itemId, int days, String receiverId) {
        if (receiverId == null || receiverId.isBlank()) throw ApiException.badRequest("Pick who to send it to");
        if (receiverId.equals(sender.getId())) throw ApiException.badRequest("Use Buy to get an item for yourself");
        User receiver = userRepository.findById(receiverId).orElseThrow(() -> ApiException.notFound("That user was not found"));
        StoreItem item = purchasable(itemId, days, receiverId);
        if (!item.visibleTo(sender.getId())) throw ApiException.badRequest("This item is no longer available");
        Instant newExpiry = projectedExpiry(receiver.getId(), item, days);
        long total = item.getPricePerDay() * days;
        String ref = UUID.randomUUID().toString();
        walletService.adjust(sender.getId(), WalletService.COINS, -total, "STORE_SEND", ref,
                "Sent " + item.getName() + " (" + days + "d) to " + receiver.getName());
        grant(receiver.getId(), item, newExpiry);

        Map<String, Object> note = new LinkedHashMap<>();
        note.put("item", publicJson(item));
        note.put("days", days);
        note.put("from", DtoMapper.userBrief(sender));
        server.getRoomOperations("user:" + receiver.getId()).sendEvent("store:item-received", note);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("wallet", walletService.getBalance(sender.getId()));
        return res;
    }

    /**
     * Gives a user `days` of a paid item as a reward (no coins charged). The days are added on top of any days
     * they still have, exactly like buying again. Returns the item's public JSON, or null if the item no longer
     * exists or is free (free items are already usable by everyone, so there is nothing to give).
     */
    @Transactional
    public Map<String, Object> grantReward(String userId, String itemId, int days) {
        StoreItem item = itemRepository.findById(itemId).orElse(null);
        // Official-only items are never a reward: only a super admin can hand them out (see giveOfficial).
        if (item == null || item.isFree() || item.isVipOnly() || item.isOfficialOnly() || !item.visibleTo(userId) || days < 1) return null;
        return grantDays(userId, item, days);
    }

    private Map<String, Object> grantDays(String userId, StoreItem item, int days) {
        Instant now = Instant.now();
        Instant base = userItemRepository.findByUserIdAndItemId(userId, item.getId())
                .map(UserItem::getExpiresAt).filter(e -> e.isAfter(now)).orElse(now);
        Instant end = base.plus(days, ChronoUnit.DAYS);
        Instant cap = now.plus(MAX_HOLD_DAYS, ChronoUnit.DAYS); // a reward never fails, it just stops growing at the cap
        grant(userId, item, end.isAfter(cap) ? cap : end);
        return publicJson(item);
    }

    /** Item details for another feature (e.g. the daily reward screen). Null if the item is gone. */
    @Transactional(readOnly = true)
    public Map<String, Object> describe(String itemId) {
        return itemRepository.findById(itemId).map(StoreService::publicJson).orElse(null);
    }

    /** Wear a FRAME / BUBBLE / ENTRY_EFFECT. Backgrounds are chosen per room instead. */
    @Transactional
    public Map<String, Object> equip(User user, String itemId) {
        StoreItem item = itemRepository.findById(itemId).orElseThrow(() -> ApiException.notFound("Item not found"));
        if (item.getCategory() == StoreCategory.BACKGROUND) {
            throw ApiException.badRequest("Backgrounds are chosen for a room in the room settings");
        }
        Instant expiry = usableUntil(user.getId(), item); // throws if the user may not use it; null = free
        User me = freshUser(user.getId());
        switch (item.getCategory()) {
            case FRAME -> { me.setFrameItemId(item.getId()); me.setFrameUrl(withFit(item.getImageUrl(), item)); me.setFrameExpiresAt(expiry); }
            case BUBBLE -> {
                me.setBubbleItemId(item.getId()); me.setBubbleUrl(item.getImageUrl());
                me.setBubbleTextColor(item.getTextColor()); me.setBubbleExpiresAt(expiry);
            }
            case ENTRY_EFFECT -> {
                me.setEntryItemId(item.getId()); me.setEntryName(item.getName());
                me.setEntryVideoUrl(item.getVideoUrl()); me.setEntryExpiresAt(expiry);
            }
            default -> throw ApiException.badRequest("This item cannot be worn");
        }
        userRepository.save(me);
        socketUserResolver.refreshClients(server, me);
        return Map.of("equipped", equippedJson(me));
    }

    @Transactional
    public Map<String, Object> unequip(User user, StoreCategory category) {
        User me = freshUser(user.getId());
        switch (category) {
            case FRAME -> { me.setFrameItemId(null); me.setFrameUrl(null); me.setFrameExpiresAt(null); }
            case BUBBLE -> { me.setBubbleItemId(null); me.setBubbleUrl(null); me.setBubbleTextColor(null); me.setBubbleExpiresAt(null); }
            case ENTRY_EFFECT -> { me.setEntryItemId(null); me.setEntryName(null); me.setEntryVideoUrl(null); me.setEntryExpiresAt(null); }
            default -> throw ApiException.badRequest("Backgrounds are removed in the room settings");
        }
        userRepository.save(me);
        socketUserResolver.refreshClients(server, me);
        return Map.of("equipped", equippedJson(me));
    }

    /**
     * Put a store background on a room (or clear it with a null/blank id). The host must be allowed to use it:
     * free, or paid and not expired. Called when a room is created and from room settings.
     */
    public void applyRoomBackground(AudioRoom room, User host, String itemId) {
        if (itemId == null || itemId.isBlank()) {
            room.setBackgroundItemId(null);
            room.setBackgroundUrl(null);
            room.setBackgroundThumbUrl(null);
            room.setBackgroundScrim(null);
            room.setBackgroundVideoUrl(null);
            room.setBackgroundExpiresAt(null);
            return;
        }
        if (CUSTOM_BG_ID.equals(itemId)) {
            User h = freshUser(host.getId());
            if (!h.customBgActive()) throw ApiException.forbidden("Your own background has run out - get a new one from the VIP page");
            room.setBackgroundItemId(CUSTOM_BG_ID);
            room.setBackgroundUrl(customBgImage(h));
            room.setBackgroundThumbUrl(customBgThumb(h));
            room.setBackgroundVideoUrl("video".equals(h.getCustomBgKind()) ? h.getCustomBgUrl() : null);
            room.setBackgroundScrim(0.35);
            room.setBackgroundExpiresAt(h.getCustomBgExpiresAt());
            return;
        }
        StoreItem item = itemRepository.findById(itemId).orElseThrow(() -> ApiException.notFound("Background not found"));
        if (item.getCategory() != StoreCategory.BACKGROUND) throw ApiException.badRequest("That item is not a room background");
        Instant expiry = usableUntil(host.getId(), item);
        room.setBackgroundItemId(item.getId());
        room.setBackgroundUrl(item.getImageUrl());
        room.setBackgroundThumbUrl(thumbUrl(item));
        room.setBackgroundScrim(item.getScrim());
        room.setBackgroundVideoUrl(null);
        room.setBackgroundExpiresAt(expiry);
    }

    // ------------------------------------------------------------------ app side helpers

    private User freshUser(String id) {
        return userRepository.findById(id).orElseThrow(() -> ApiException.notFound("User not found"));
    }

    private Map<String, UserItem> ownedByItem(String userId) {
        Map<String, UserItem> m = new HashMap<>();
        for (UserItem ui : userItemRepository.findByUserIdAndExpiresAtAfterOrderByExpiresAtAsc(userId, Instant.now())) {
            m.put(ui.getItemId(), ui);
        }
        return m;
    }

    private StoreItem purchasable(String itemId, int days, String forUserId) {
        if (!DURATIONS.contains(days)) throw ApiException.badRequest("Choose " + DURATIONS + " days");
        StoreItem item = itemRepository.findById(itemId).filter(StoreItem::isActive).filter(i -> i.visibleTo(forUserId))
                .orElseThrow(() -> ApiException.badRequest("This item is no longer available"));
        if (item.isOfficialOnly()) throw ApiException.forbidden("This item is for officials only and can't be bought");
        if (item.isVipOnly()) throw ApiException.forbidden("VIP items can't be bought - reach VIP " + item.requiredVipLevel() + " to use it");
        if (item.isFree()) throw ApiException.badRequest("This item is free - no need to buy it");
        return item;
    }

    /** When the rental will end if `days` are added now (stacks on top of days still left). */
    private Instant projectedExpiry(String userId, StoreItem item, int days) {
        Instant now = Instant.now();
        Instant base = userItemRepository.findByUserIdAndItemId(userId, item.getId())
                .map(UserItem::getExpiresAt).filter(e -> e.isAfter(now)).orElse(now);
        Instant end = base.plus(days, ChronoUnit.DAYS);
        if (Duration.between(now, end).toDays() > MAX_HOLD_DAYS) {
            throw ApiException.unprocessable("You can hold at most " + MAX_HOLD_DAYS + " days of one item");
        }
        return end;
    }

    /** Save the rental and push the new end date onto anything the owner is already wearing / using it in. */
    private void grant(String userId, StoreItem item, Instant newExpiry) {
        UserItem ui = userItemRepository.findByUserIdAndItemId(userId, item.getId()).orElseGet(() -> {
            UserItem n = new UserItem();
            n.setUserId(userId);
            n.setItemId(item.getId());
            return n;
        });
        ui.setExpiresAt(newExpiry);
        ui.setUpdatedAt(Instant.now());
        userItemRepository.save(ui);

        switch (item.getCategory()) {
            case FRAME -> userRepository.extendFrame(userId, item.getId(), newExpiry);
            case BUBBLE -> userRepository.extendBubble(userId, item.getId(), newExpiry);
            case ENTRY_EFFECT -> userRepository.extendEntry(userId, item.getId(), newExpiry);
            case BACKGROUND -> roomRepository.extendBackground(userId, item.getId(), newExpiry);
        }
        userRepository.findById(userId).ifPresent(u -> socketUserResolver.refreshClients(server, u));
    }

    /**
     * May this user use this item right now? Returns the end of their rental, or null for a free item.
     * Throws if they may not.
     */
    private Instant usableUntil(String userId, StoreItem item) {
        if (!item.visibleTo(userId)) throw ApiException.forbidden("This item is not available");
        if (freshUser(userId).isDeveloper()) {
            if (!item.isActive()) throw ApiException.badRequest("This item is no longer available");
            return item.isFree() ? null : User.DEVELOPER_UNTIL;
        }
        if (item.isOfficialOnly()) {
            if (!item.isActive()) throw ApiException.badRequest("This item is no longer available");
            if (!isOfficial(freshUser(userId))) throw ApiException.forbidden("This item is for officials only");
            return userItemRepository.findByUserIdAndItemId(userId, item.getId())
                    .filter(UserItem::isActive).map(UserItem::getExpiresAt)
                    .orElseThrow(() -> ApiException.forbidden("A super admin has to give you this item first (or it has expired)"));
        }
        if (item.isVipOnly()) {
            if (!item.isActive()) throw ApiException.badRequest("This item is no longer available");
            Instant until = vipAccess.accessUntil(userId, item.requiredVipLevel());
            if (until == null) throw ApiException.forbidden("This item is for VIP " + item.requiredVipLevel() + " and above");
            return until; // lasts as long as the level
        }
        if (item.isFree()) {
            if (!item.isActive()) throw ApiException.badRequest("This item is no longer available");
            return null;
        }
        return userItemRepository.findByUserIdAndItemId(userId, item.getId())
                .filter(UserItem::isActive).map(UserItem::getExpiresAt)
                .orElseThrow(() -> ApiException.forbidden("Buy this item first (or it has expired)"));
    }

    // ------------------------------------------------------------------ JSON shapes

    // ---------------------------------------------------------------- official giving (super admin)

    /** Super admin, BD or agency owner: the people officials-only items are meant for. */
    public boolean isOfficial(User u) {
        if (u == null) return false;
        return u.isSuperAdmin() || bdProfiles.existsById(u.getId()) || agencyRepository.findByOwnerId(u.getId()).isPresent();
    }

    /** Items an official can hand out: active, paid or officials-only, not VIP-exclusive. Optional name search. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> officialCatalog(String q) {
        String needle = q == null ? "" : q.trim().toLowerCase();
        return itemRepository.findAll().stream()
                .filter(i -> i.isActive() && !i.isFree() && !i.isVipOnly() && i.getExclusiveUserId() == null)
                .filter(i -> needle.isEmpty() || i.getName().toLowerCase().contains(needle))
                .sorted(Comparator.comparing(StoreItem::getCategory).thenComparingInt(StoreItem::getSortOrder).thenComparing(StoreItem::getName))
                .map(StoreService::publicJson)
                .toList();
    }

    /** Gives `days` of a paid item for free. Returns the item (for the grant log) and when it ends. */
    @Transactional
    public Map<String, Object> giveOfficial(User giver, User receiver, String itemId, int days) {
        if (days < 1 || days > MAX_HOLD_DAYS) throw ApiException.badRequest("Days must be between 1 and " + MAX_HOLD_DAYS);
        StoreItem item = itemRepository.findById(itemId).orElseThrow(() -> ApiException.notFound("Item not found"));
        if (!item.isActive() || item.isFree() || item.isVipOnly() || !item.visibleTo(receiver.getId())) throw ApiException.badRequest("This item can't be given");
        if (item.isOfficialOnly() && !isOfficial(receiver)) {
            throw ApiException.unprocessable("\"" + item.getName() + "\" is for officials only (super admin, BD or agency). "
                    + receiver.getName() + " is not one.");
        }
        Map<String, Object> shown = grantDays(receiver.getId(), item, days);

        Map<String, Object> note = new LinkedHashMap<>();
        note.put("item", shown);
        note.put("days", days);
        note.put("from", DtoMapper.userBrief(giver));
        server.getRoomOperations("user:" + receiver.getId()).sendEvent("store:item-received", note);

        Instant ends = userItemRepository.findByUserIdAndItemId(receiver.getId(), item.getId()).map(UserItem::getExpiresAt).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("itemId", item.getId());
        out.put("name", item.getName());
        out.put("category", item.getCategory().name());
        out.put("imageUrl", thumbUrl(item));
        out.put("expiresAt", ends);
        return out;
    }

    /**
     * Role default (admin panel -> Role defaults): gives `days` of an item for free. Unlike giveOfficial it never throws and
     * sends no popup, and it also allows officials-only items (the admin chose them for that role on purpose).
     * Returns the item for the grant log, or null when it can't be given (gone, turned off, free, VIP-only).
     */
    @Transactional
    public Map<String, Object> giveDefault(String userId, String itemId, int days) {
        StoreItem item = itemRepository.findById(itemId).orElse(null);
        if (item == null || !item.isActive() || item.isFree() || item.isVipOnly() || !item.visibleTo(userId) || days < 1 || days > MAX_HOLD_DAYS) return null;
        grantDays(userId, item, days);
        Instant ends = userItemRepository.findByUserIdAndItemId(userId, item.getId()).map(UserItem::getExpiresAt).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("itemId", item.getId());
        out.put("name", item.getName());
        out.put("category", item.getCategory().name());
        out.put("imageUrl", thumbUrl(item));
        out.put("expiresAt", ends);
        return out;
    }

    /** Takes a given item back: the rental row goes, and it is taken off the user if they are wearing it. */
    @Transactional
    public void revokeOfficial(String userId, String itemId) {
        userItemRepository.findByUserIdAndItemId(userId, itemId).ifPresent(userItemRepository::delete);
        User u = userRepository.findById(userId).orElse(null);
        if (u == null) return;
        boolean changed = false;
        if (itemId.equals(u.getFrameItemId())) { u.setFrameItemId(null); u.setFrameUrl(null); u.setFrameExpiresAt(null); changed = true; }
        if (itemId.equals(u.getBubbleItemId())) { u.setBubbleItemId(null); u.setBubbleUrl(null); u.setBubbleTextColor(null); u.setBubbleExpiresAt(null); changed = true; }
        if (itemId.equals(u.getEntryItemId())) { u.setEntryItemId(null); u.setEntryName(null); u.setEntryVideoUrl(null); u.setEntryExpiresAt(null); changed = true; }
        if (changed) {
            userRepository.save(u);
            socketUserResolver.refreshClients(server, u);
        }
    }

    /** Shared by the shelf, the backpack and the admin list. */
    private static Map<String, Object> publicJson(StoreItem i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", i.getId());
        m.put("category", i.getCategory());
        m.put("name", i.getName());
        m.put("free", i.isFree());
        m.put("pricePerDay", i.getPricePerDay());
        m.put("imageUrl", withFit(i.getImageUrl(), i));
        m.put("thumbUrl", thumbUrl(i));
        m.put("videoUrl", i.getVideoUrl());
        if (i.getCategory() == StoreCategory.FRAME) {
            m.put("frameScale", i.getFrameScale());
            m.put("frameOffsetX", i.getFrameOffsetX());
            m.put("frameOffsetY", i.getFrameOffsetY());
            m.put("frameAspect", i.getFrameAspect());
        }
        m.put("textColor", i.getTextColor());
        m.put("scrim", i.getScrim());
        m.put("vipOnly", i.isVipOnly());
        m.put("vipLevel", i.isVipOnly() ? i.requiredVipLevel() : null);
        m.put("officialOnly", i.isOfficialOnly());
        return m;
    }

    /** publicJson + this user's state: usable, when the rental ends, and whether it is being worn. */
    private static Map<String, Object> appJson(StoreItem i, User me, UserItem ui, int tier) {
        Map<String, Object> m = publicJson(i);
        boolean rented = ui != null && ui.isActive();
        boolean vipUsable = i.isVipOnly() && tier >= i.requiredVipLevel();
        m.put("usable", i.isVipOnly() ? vipUsable : (i.isFree() || rented)); // official-only: only officials are ever shown it, and they need the rental
        m.put("expiresAt", i.isVipOnly() ? (vipUsable && me != null && me.getVipTierExpiresAt() != null ? me.getVipTierExpiresAt().toString() : null)
                : (rented ? ui.getExpiresAt().toString() : null));
        m.put("equipped", me != null && isWorn(me, i));
        return unlockIf(me != null && me.isDeveloper(), m);
    }

    private static Map<String, Object> unlockIf(boolean developer, Map<String, Object> m) {
        if (developer) {
            m.put("usable", true);
            m.put("expiresAt", User.DEVELOPER_UNTIL.toString());
        }
        return m;
    }

    private static boolean isWorn(User u, StoreItem i) {
        return switch (i.getCategory()) {
            case FRAME -> i.getId().equals(u.getFrameItemId()) && u.activeFrameUrl() != null;
            case BUBBLE -> i.getId().equals(u.getBubbleItemId()) && u.hasActiveBubble();
            case ENTRY_EFFECT -> i.getId().equals(u.getEntryItemId()) && u.hasActiveEntryEffect();
            case BACKGROUND -> false;
        };
    }

    private static Map<String, Object> equippedJson(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("frameItemId", u.activeFrameUrl() != null ? u.getFrameItemId() : null);
        m.put("bubbleItemId", u.hasActiveBubble() ? u.getBubbleItemId() : null);
        m.put("entryItemId", u.hasActiveEntryEffect() ? u.getEntryItemId() : null);
        return m;
    }

    /** Small picture for shelf grids. Cloudinary resizes on the fly; anything else is served as uploaded. */
    /** Cloudinary keeps animated WebP under "image", MP4 and WebM under "video". */
    private static String clipKind(MultipartFile clip) {
        return "image/webp".equals(clip.getContentType()) ? "image" : "video";
    }

    private static String storedKind(String url) {
        return url != null && url.contains("/image/upload/") ? "image" : "video";
    }

    private static void checkClipLength(CloudinaryService.MediaResult clip) {
        if (clip.duration() != null && clip.duration() > StoreMediaValidator.VIDEO_MAX_SECONDS + 0.5) {
            throw ApiException.unprocessable("Effect video can be at most " + (int) StoreMediaValidator.VIDEO_MAX_SECONDS + " seconds long");
        }
    }

    private static String thumbUrl(StoreItem i) {
        String t = switch (i.getCategory()) {
            case BACKGROUND -> "c_fill,w_270,h_480,f_jpg,q_auto";
            case FRAME, BUBBLE -> "c_limit,w_256,h_256,f_png,q_auto";
            case ENTRY_EFFECT -> "c_limit,w_256,h_256,q_auto";
        };
        String url = transform(i.getImageUrl(), t);
        return i.getCategory() == StoreCategory.FRAME ? withFit(url, i) : url;
    }

    /**
     * A frame's url carries its fit in the url fragment ("#fit=scale,offsetX,offsetY,aspect"). The fragment is never sent
     * to the image server, but it travels with the url everywhere a user payload goes (profile, seats, chat, PK, ...), so
     * every Avatar in the app places the frame correctly with no extra field. No fit saved = the plain url (old frames).
     */
    static String withFit(String url, StoreItem i) {
        if (url == null || i.getCategory() != StoreCategory.FRAME || i.getFrameScale() == null) return url;
        int hash = url.indexOf('#');
        String base = hash >= 0 ? url.substring(0, hash) : url;
        return base + "#fit=" + num(i.getFrameScale()) + "," + num(orZero(i.getFrameOffsetX())) + "," + num(orZero(i.getFrameOffsetY()))
                + "," + num(i.getFrameAspect() == null ? 1.0 : i.getFrameAspect());
    }

    private static double orZero(Double d) { return d == null ? 0 : d; }

    private static String num(double d) {
        String t = String.format(Locale.ROOT, "%.4f", d);
        t = t.contains(".") ? t.replaceAll("0+$", "").replaceAll("\\.$", "") : t;
        return t.equals("-0") ? "0" : t;
    }

    private static String transform(String url, String transformation) {
        if (url == null) return null;
        String marker = "/image/upload/";
        int at = url.indexOf(marker);
        if (at < 0 || !url.contains("res.cloudinary.com")) return url;
        return url.substring(0, at + marker.length()) + transformation + "/" + url.substring(at + marker.length());
    }

    // ================================================================== admin side

    @Transactional(readOnly = true)
    public List<Map<String, Object>> adminList(StoreCategory category) {
        List<StoreItem> all = category == null
                ? itemRepository.findAllByOrderByCategoryAscSortOrderAscCreatedAtAsc()
                : itemRepository.findByCategoryOrderBySortOrderAscCreatedAtAsc(category);
        return all.stream().map(this::adminJson).toList();
    }

    private Map<String, Object> adminJson(StoreItem i) {
        Map<String, Object> m = publicJson(i);
        m.put("active", i.isActive());
        m.put("sortOrder", i.getSortOrder());
        m.put("createdAt", i.getCreatedAt());
        return m;
    }

    public Map<String, Object> adminSpecs() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("specs", StoreMediaValidator.specs());
        m.put("durations", DURATIONS);
        m.put("maxPricePerDay", MAX_PRICE_PER_DAY);
        return m;
    }

    @Transactional
    public Map<String, Object> adminCreate(StoreCategory category, String name, boolean free, Long pricePerDay, Integer vipLevel,
                                           boolean officialOnly, Integer sortOrder, String textColor, Double scrim,
                                           Double frameScale, Double frameOffsetX, Double frameOffsetY, Double frameAspect,
                                           MultipartFile image, MultipartFile preview, MultipartFile video) {
        StoreItem item = new StoreItem();
        item.setCategory(category);
        item.setName(cleanName(name));
        boolean vipOnly = vipLevel != null && vipLevel > 0;
        if (vipOnly && !VipService.isLevel(vipLevel)) throw ApiException.unprocessable("VIP level must be 2, 4, 5, 6, 7 or 8");
        if (vipOnly && officialOnly) throw ApiException.unprocessable("Pick one: a VIP level, or Officials only");
        if (officialOnly) markOfficialOnly(item); else if (vipOnly) markVipOnly(item, vipLevel); else applyPrice(item, free, pricePerDay);
        item.setSortOrder(sortOrder == null ? 0 : sortOrder);
        applyExtras(item, textColor, scrim);
        applyFrameFit(item, frameScale, frameOffsetX, frameOffsetY, frameAspect);

        // 1) validate EVERYTHING before anything is uploaded, so a rejected file never leaves orphans behind
        if (category == StoreCategory.ENTRY_EFFECT) {
            byte[] previewBytes = require(preview, "A preview image (preview) is required");
            byte[] videoBytes = require(video, "The effect video (video) is required");
            validate(() -> StoreMediaValidator.validatePreview(previewBytes));
            validate(() -> StoreMediaValidator.validateEntryClip(videoBytes));
        } else {
            byte[] imageBytes = require(image, "The image (image) is required");
            validate(() -> validateImage(category, imageBytes));
        }

        // 2) upload, cleaning up if the second upload fails
        String folder = "commengine/store/" + category.name().toLowerCase();
        List<String[]> uploaded = new ArrayList<>(); // {publicId, kind}
        try {
            if (category == StoreCategory.ENTRY_EFFECT) {
                CloudinaryService.MediaResult p = cloudinaryService.uploadMedia(preview, folder, "image");
                uploaded.add(new String[]{p.publicId(), "image"});
                item.setImageUrl(p.url());
                item.setImagePublicId(p.publicId());
                String clipKind = clipKind(video);
                CloudinaryService.MediaResult v = cloudinaryService.uploadMedia(video, folder, clipKind);
                uploaded.add(new String[]{v.publicId(), clipKind});
                checkClipLength(v);
                item.setVideoUrl(v.url());
                item.setVideoPublicId(v.publicId());
            } else {
                CloudinaryService.MediaResult up = cloudinaryService.uploadMedia(image, folder, "image");
                uploaded.add(new String[]{up.publicId(), "image"});
                item.setImageUrl(up.url());
                item.setImagePublicId(up.publicId());
            }
            itemRepository.save(item);
        } catch (RuntimeException e) {
            uploaded.forEach(u -> cloudinaryService.delete(u[0], u[1]));
            throw e;
        }
        return adminJson(item);
    }

    @Transactional
    public Map<String, Object> adminUpdate(String id, String name, Boolean free, Long pricePerDay, Integer vipLevel, Boolean officialOnly,
                                           Integer sortOrder, Boolean active, String textColor, Double scrim,
                                           Double frameScale, Double frameOffsetX, Double frameOffsetY, Double frameAspect,
                                           MultipartFile image, MultipartFile preview, MultipartFile video) {
        StoreItem item = itemRepository.findById(id).orElseThrow(() -> ApiException.notFound("Item not found"));
        StoreCategory category = item.getCategory();
        boolean wasFree = item.isFree();
        boolean wasVip = item.isVipOnly();
        boolean wasOfficial = item.isOfficialOnly();
        int wasLevel = item.requiredVipLevel();
        boolean setVip = vipLevel != null && vipLevel > 0;   // moves the item to that VIP level
        boolean clearVip = vipLevel != null && vipLevel <= 0; // back to a normal item
        if (setVip && !VipService.isLevel(vipLevel)) throw ApiException.unprocessable("VIP level must be 2, 4, 5, 6, 7 or 8");
        if (setVip && Boolean.TRUE.equals(officialOnly)) {
            throw ApiException.unprocessable("Pick one: a VIP level, or Officials only");
        }
        boolean nowOfficial = officialOnly != null ? officialOnly : wasOfficial;
        boolean nowVip = setVip || (!clearVip && wasVip);
        if (Boolean.TRUE.equals(officialOnly)) nowVip = false;
        if (setVip) nowOfficial = false;
        if (name != null) item.setName(cleanName(name));
        if (nowOfficial) {
            item.setVipLevel(null);
            markOfficialOnly(item);
        } else if (nowVip) {
            item.setOfficialOnly(false);
            markVipOnly(item, setVip ? vipLevel : wasLevel);
        } else if (wasVip || wasOfficial) {
            // VIP / officials-only -> normal item: it needs a normal price (or to be free) again
            item.setVipLevel(null);
            item.setOfficialOnly(false);
            applyPrice(item, free != null && free, pricePerDay);
        } else if (free != null || pricePerDay != null) {
            applyPrice(item, free != null ? free : item.isFree(), pricePerDay != null ? pricePerDay : (item.getPricePerDay() > 0 ? item.getPricePerDay() : null));
        }
        if (sortOrder != null) item.setSortOrder(sortOrder);
        if (active != null) item.setActive(active);
        if (textColor != null || scrim != null) applyExtras(item, textColor, scrim);
        applyFrameFit(item, frameScale, frameOffsetX, frameOffsetY, frameAspect);

        // validate any replacement files first
        boolean entry = category == StoreCategory.ENTRY_EFFECT;
        if (!entry && has(preview)) throw ApiException.unprocessable("Only entry effects have a preview image");
        if (!entry && has(video)) throw ApiException.unprocessable("Only entry effects have a video");
        if (entry && has(image)) throw ApiException.unprocessable("Entry effects use preview + video, not image");
        if (has(image)) { byte[] b = require(image, ""); validate(() -> validateImage(category, b)); }
        if (has(preview)) { byte[] b = require(preview, ""); validate(() -> StoreMediaValidator.validatePreview(b)); }
        if (has(video)) { byte[] b = require(video, ""); validate(() -> StoreMediaValidator.validateEntryClip(b)); }

        String folder = "commengine/store/" + category.name().toLowerCase();
        List<String[]> toDelete = new ArrayList<>();
        List<String[]> uploaded = new ArrayList<>();
        try {
            if (has(image) || has(preview)) {
                MultipartFile f = has(image) ? image : preview;
                CloudinaryService.MediaResult up = cloudinaryService.uploadMedia(f, folder, "image");
                uploaded.add(new String[]{up.publicId(), "image"});
                toDelete.add(new String[]{item.getImagePublicId(), "image"});
                item.setImageUrl(up.url());
                item.setImagePublicId(up.publicId());
            }
            if (has(video)) {
                String clipKind = clipKind(video);
                CloudinaryService.MediaResult up = cloudinaryService.uploadMedia(video, folder, clipKind);
                uploaded.add(new String[]{up.publicId(), clipKind});
                checkClipLength(up);
                toDelete.add(new String[]{item.getVideoPublicId(), storedKind(item.getVideoUrl())});
                item.setVideoUrl(up.url());
                item.setVideoPublicId(up.publicId());
            }
            item.setUpdatedAt(Instant.now());
            itemRepository.save(item);
        } catch (RuntimeException e) {
            uploaded.forEach(u -> cloudinaryService.delete(u[0], u[1]));
            throw e;
        }
        toDelete.forEach(d -> cloudinaryService.delete(d[0], d[1]));

        // keep the copies on users / rooms in step with the shelf
        if (wasVip != item.isVipOnly() || wasLevel != item.requiredVipLevel() || wasOfficial != item.isOfficialOnly() || wasFree != item.isFree() || (item.isFree() && !item.isActive())) {
            // free <-> paid <-> VIP changed (or a free item was switched off): nobody keeps wearing it on the old terms
            clearEverywhere(item.getId());
        } else {
            refreshEverywhere(item);
        }
        return adminJson(item);
    }

    @Transactional
    public void adminDelete(String id) {
        StoreItem item = itemRepository.findById(id).orElseThrow(() -> ApiException.notFound("Item not found"));
        clearEverywhere(item.getId());
        userItemRepository.deleteByItemId(item.getId());
        dailyRewardDays.clearItem(item.getId(), DailyRewardType.NONE); // reward days that gave it become "not set"
        levelConfigs.clearItem(item.getId(), DailyRewardType.NONE);    // level rewards that gave it become "no reward"
        itemRepository.delete(item);
        cloudinaryService.delete(item.getImagePublicId(), "image");
        cloudinaryService.delete(item.getVideoPublicId(), storedKind(item.getVideoUrl()));
    }

    private void refreshEverywhere(StoreItem item) {
        switch (item.getCategory()) {
            case FRAME -> userRepository.refreshFrame(item.getId(), withFit(item.getImageUrl(), item));
            case BUBBLE -> userRepository.refreshBubble(item.getId(), item.getImageUrl(), item.getTextColor());
            case ENTRY_EFFECT -> userRepository.refreshEntry(item.getId(), item.getName(), item.getVideoUrl());
            case BACKGROUND -> roomRepository.refreshBackground(item.getId(), item.getImageUrl(), thumbUrl(item), item.getScrim());
        }
    }

    private void clearEverywhere(String itemId) {
        userRepository.clearFrame(itemId);
        userRepository.clearBubble(itemId);
        userRepository.clearEntry(itemId);
        roomRepository.clearBackground(itemId);
    }

    // ------------------------------------------------------------------ admin helpers

    private static String cleanName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 60) throw ApiException.unprocessable("Name must be 1-60 characters");
        return n;
    }

    /** VIP-exclusive items are never for sale and never "free for everyone". */
    private static void markVipOnly(StoreItem item, int level) {
        item.setVipLevel(level);
        item.setFree(false);
        item.setPricePerDay(0);
    }

    /** Officials-only items are never for sale and never "free for everyone". */
    private static void markOfficialOnly(StoreItem item) {
        item.setOfficialOnly(true);
        item.setFree(false);
        item.setPricePerDay(0);
    }

    private static void applyPrice(StoreItem item, boolean free, Long pricePerDay) {
        item.setFree(free);
        if (free) {
            item.setPricePerDay(0);
            return;
        }
        if (pricePerDay == null || pricePerDay < 1 || pricePerDay > MAX_PRICE_PER_DAY) {
            throw ApiException.unprocessable("A paid item needs a price per day between 1 and " + MAX_PRICE_PER_DAY + " coins");
        }
        item.setPricePerDay(pricePerDay);
    }

    /** textColor matters for BUBBLE, scrim for BACKGROUND; other categories ignore them. */
    private static void applyExtras(StoreItem item, String textColor, Double scrim) {
        if (item.getCategory() == StoreCategory.BUBBLE) {
            String c = textColor == null || textColor.isBlank() ? (item.getTextColor() == null ? "#FFFFFF" : item.getTextColor()) : textColor.trim();
            if (!HEX_COLOR.matcher(c).matches()) throw ApiException.unprocessable("Text colour must look like #FFFFFF");
            item.setTextColor(c.toUpperCase());
        }
        if (item.getCategory() == StoreCategory.BACKGROUND) {
            double s = scrim == null ? (item.getScrim() == null ? 0.35 : item.getScrim()) : scrim;
            if (s < 0 || s > 0.8) throw ApiException.unprocessable("Darkness (scrim) must be between 0 and 0.8");
            item.setScrim(s);
        }
    }

    /** FRAME only: where the avatar sits inside the frame image (set in the admin editor). Null values keep what is saved. */
    private static void applyFrameFit(StoreItem item, Double scale, Double ox, Double oy, Double aspect) {
        if (scale == null && ox == null && oy == null && aspect == null) return;
        if (item.getCategory() != StoreCategory.FRAME) return;
        double sc = scale != null ? scale : (item.getFrameScale() != null ? item.getFrameScale() : 1 / 0.7);
        double x = ox != null ? ox : orZero(item.getFrameOffsetX());
        double y = oy != null ? oy : orZero(item.getFrameOffsetY());
        double a = aspect != null ? aspect : (item.getFrameAspect() != null ? item.getFrameAspect() : 1.0);
        if (!Double.isFinite(sc) || sc < StoreMediaValidator.FIT_MIN_SCALE || sc > StoreMediaValidator.FIT_MAX_SCALE) {
            throw ApiException.unprocessable("Frame zoom must be between " + StoreMediaValidator.FIT_MIN_SCALE + " and " + StoreMediaValidator.FIT_MAX_SCALE);
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || Math.abs(x) > StoreMediaValidator.FIT_MAX_OFFSET || Math.abs(y) > StoreMediaValidator.FIT_MAX_OFFSET) {
            throw ApiException.unprocessable("Frame position is out of range - drag it closer to the avatar");
        }
        if (!Double.isFinite(a) || a < StoreMediaValidator.FIT_MIN_ASPECT || a > StoreMediaValidator.FIT_MAX_ASPECT) {
            throw ApiException.unprocessable("Frame shape is out of range");
        }
        item.setFrameScale(sc);
        item.setFrameOffsetX(x);
        item.setFrameOffsetY(y);
        item.setFrameAspect(a);
    }

    private static boolean has(MultipartFile f) {
        return f != null && !f.isEmpty();
    }

    private static byte[] require(MultipartFile f, String missingMessage) {
        if (!has(f)) throw ApiException.unprocessable(missingMessage);
        try {
            return f.getBytes();
        } catch (IOException e) {
            throw ApiException.unprocessable("Could not read the uploaded file");
        }
    }

    private static void validateImage(StoreCategory category, byte[] bytes) {
        switch (category) {
            case FRAME -> StoreMediaValidator.validateFrame(bytes);
            case BUBBLE -> StoreMediaValidator.validateBubble(bytes);
            case BACKGROUND -> StoreMediaValidator.validateBackground(bytes);
            default -> throw new IllegalArgumentException("This category does not take a single image");
        }
    }

    private static void validate(Runnable check) {
        try {
            check.run();
        } catch (IllegalArgumentException e) {
            throw ApiException.unprocessable(e.getMessage());
        }
    }
}
