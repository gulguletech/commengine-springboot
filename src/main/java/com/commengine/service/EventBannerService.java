package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.EventBanner;
import com.commengine.entity.StoreItem;
import com.commengine.entity.User;
import com.commengine.repository.EventBannerRepository;
import com.commengine.repository.StoreItemRepository;
import com.commengine.repository.UserRepository;
import com.commengine.util.BannerImageValidator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Event banners on Home. The admin uploads pictures of one exact size; the app shows the active ones in order. */
@Service
public class EventBannerService {

    private static final int MAX_BANNERS = 20;

    private final EventBannerRepository repo;
    private final CloudinaryService cloudinary;
    private final UserRepository users;
    private final StoreItemRepository storeItems;

    public static final String LINK_NONE = "NONE";
    public static final String LINK_PROFILE = "PROFILE";
    public static final String LINK_STORE_ITEM = "STORE_ITEM";

    public EventBannerService(EventBannerRepository repo, CloudinaryService cloudinary,
                              UserRepository users, StoreItemRepository storeItems) {
        this.repo = repo;
        this.cloudinary = cloudinary;
        this.users = users;
        this.storeItems = storeItems;
    }

    // ------------------------------------------------------------------ link (what a tap opens)

    /** What the admin typed in: the type and the target (a user's id or public ID, or a store item's id). */
    private record Link(String type, String target) {}

    /**
     * Checks the link the admin set and turns it into what is stored. PROFILE accepts the user's internal id or the
     * public ID shown in the app; STORE_ITEM needs the store item's id. A link that points at nothing is rejected, so
     * a banner never goes live with a dead tap.
     */
    private Link resolveLink(String type, String target) {
        String t = type == null ? LINK_NONE : type.trim().toUpperCase();
        String id = target == null ? "" : target.trim();
        switch (t) {
            case "", LINK_NONE:
                return new Link(LINK_NONE, null);
            case LINK_PROFILE: {
                if (id.isEmpty()) throw ApiException.unprocessable("Enter the user ID this banner should open");
                User u = users.findById(id).or(() -> users.findByPublicId(id)).orElseThrow(
                        () -> ApiException.unprocessable("No user found with ID \"" + id + "\""));
                return new Link(LINK_PROFILE, u.getId());
            }
            case LINK_STORE_ITEM: {
                if (id.isEmpty()) throw ApiException.unprocessable("Pick the store item this banner should open");
                StoreItem it = storeItems.findById(id).orElseThrow(() -> ApiException.unprocessable("Store item not found"));
                return new Link(LINK_STORE_ITEM, it.getId());
            }
            default:
                throw ApiException.unprocessable("Link type must be NONE, PROFILE or STORE_ITEM");
        }
    }

    /** What the app gets for a tap, or null when the banner has no link or its target is gone (deleted / hidden). */
    private Map<String, Object> appLink(EventBanner b) {
        String type = b.getLinkType();
        String id = b.getLinkTarget();
        if (type == null || id == null || LINK_NONE.equals(type)) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type);
        m.put("id", id);
        if (LINK_PROFILE.equals(type)) {
            if (!users.existsById(id)) return null;
        } else if (LINK_STORE_ITEM.equals(type)) {
            StoreItem it = storeItems.findById(id).orElse(null);
            if (it == null || !it.isActive()) return null;
            m.put("category", it.getCategory().name()); // the app opens the right store tab
        } else {
            return null;
        }
        return m;
    }

    /** For the admin list: what the link points at, in words, plus whether it still works. */
    private Map<String, Object> adminLink(EventBanner b) {
        Map<String, Object> m = new LinkedHashMap<>();
        String type = b.getLinkType() == null ? LINK_NONE : b.getLinkType();
        m.put("type", type);
        m.put("id", b.getLinkTarget());
        String label = null;
        boolean ok = LINK_NONE.equals(type);
        if (LINK_PROFILE.equals(type) && b.getLinkTarget() != null) {
            User u = users.findById(b.getLinkTarget()).orElse(null);
            if (u != null) { label = u.getName() + (u.getPublicId() == null ? "" : " (ID " + u.getPublicId() + ")"); ok = true; }
        } else if (LINK_STORE_ITEM.equals(type) && b.getLinkTarget() != null) {
            StoreItem it = storeItems.findById(b.getLinkTarget()).orElse(null);
            if (it != null) { label = it.getName() + " · " + it.getCategory().name(); ok = it.isActive(); }
        }
        m.put("label", label);
        m.put("working", ok); // false = target deleted/hidden, so tapping the banner does nothing
        return m;
    }

    // ------------------------------------------------------------------ app side

    @Transactional(readOnly = true)
    public List<Map<String, Object>> active() {
        return repo.findByActiveTrueOrderBySortOrderAscCreatedAtDesc().stream().map(b -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", b.getId());
            m.put("imageUrl", b.getImageUrl());
            m.put("link", appLink(b)); // null = not tappable
            return m;
        }).toList();
    }

    // ------------------------------------------------------------------ admin side

    public Map<String, Object> spec() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("width", BannerImageValidator.WIDTH);
        m.put("height", BannerImageValidator.HEIGHT);
        m.put("maxBytes", BannerImageValidator.MAX_BYTES);
        m.put("format", "PNG or JPG");
        return m;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> adminList() {
        return repo.findAllByOrderBySortOrderAscCreatedAtDesc().stream().map(this::adminJson).toList();
    }

    private Map<String, Object> adminJson(EventBanner b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", b.getId());
        m.put("title", b.getTitle());
        m.put("imageUrl", b.getImageUrl());
        m.put("active", b.isActive());
        m.put("sortOrder", b.getSortOrder());
        m.put("link", adminLink(b));
        m.put("createdAt", b.getCreatedAt());
        return m;
    }

    private static byte[] checked(MultipartFile image) {
        byte[] bytes;
        try {
            bytes = image.getBytes();
        } catch (IOException e) {
            throw ApiException.unprocessable("Could not read the uploaded image");
        }
        try {
            BannerImageValidator.validate(bytes);
        } catch (IllegalArgumentException e) {
            throw ApiException.unprocessable(e.getMessage());
        }
        return bytes;
    }

    private static String cleanTitle(String t) {
        if (t == null) return null;
        String s = t.trim();
        if (s.length() > 80) throw ApiException.unprocessable("Title can be at most 80 characters");
        return s.isEmpty() ? null : s;
    }

    @Transactional
    public Map<String, Object> adminCreate(String title, Integer sortOrder, String linkType, String linkTarget, MultipartFile image) {
        if (image == null || image.isEmpty()) throw ApiException.unprocessable("Banner image is required");
        if (repo.count() >= MAX_BANNERS) throw ApiException.unprocessable("You can have at most " + MAX_BANNERS + " banners. Remove one first.");
        checked(image); // validate BEFORE uploading so a rejected file leaves nothing behind
        Link link = resolveLink(linkType, linkTarget); // so does a bad link

        CloudinaryService.MediaResult up = cloudinary.uploadMedia(image, "commengine/banners", "image");
        EventBanner b = new EventBanner();
        b.setTitle(cleanTitle(title));
        b.setSortOrder(sortOrder == null ? 0 : sortOrder);
        b.setLinkType(link.type());
        b.setLinkTarget(link.target());
        b.setImageUrl(up.url());
        b.setImagePublicId(up.publicId());
        repo.save(b);
        return adminJson(b);
    }

    @Transactional
    public Map<String, Object> adminUpdate(String id, String title, Integer sortOrder, Boolean active,
                                           String linkType, String linkTarget, MultipartFile image) {
        EventBanner b = repo.findById(id).orElseThrow(() -> ApiException.notFound("Banner not found"));
        if (linkType != null) { // sending linkType changes the link; linkType=NONE removes it
            Link link = resolveLink(linkType, linkTarget);
            b.setLinkType(link.type());
            b.setLinkTarget(link.target());
        }
        if (title != null) b.setTitle(cleanTitle(title));
        if (sortOrder != null) b.setSortOrder(sortOrder);
        if (active != null) b.setActive(active);
        if (image != null && !image.isEmpty()) {
            checked(image);
            String oldId = b.getImagePublicId();
            CloudinaryService.MediaResult up = cloudinary.uploadMedia(image, "commengine/banners", "image");
            b.setImageUrl(up.url());
            b.setImagePublicId(up.publicId());
            cloudinary.delete(oldId, "image");
        }
        b.setUpdatedAt(Instant.now());
        repo.save(b);
        return adminJson(b);
    }

    @Transactional
    public void adminDelete(String id) {
        EventBanner b = repo.findById(id).orElseThrow(() -> ApiException.notFound("Banner not found"));
        repo.delete(b);
        cloudinary.delete(b.getImagePublicId(), "image");
    }
}
