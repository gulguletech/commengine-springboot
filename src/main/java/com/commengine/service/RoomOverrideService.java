package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.entity.RoomOverride;
import com.commengine.repository.RoomOverrideRepository;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Admin's forced background for all audio rooms, for at most 24 hours. */
@Service
public class RoomOverrideService {

    private static final int MAX_HOURS = 24;
    private static final long MAX_VIDEO_BYTES = 10_000_000;
    private static final long MAX_IMAGE_BYTES = 5_000_000;

    private final RoomOverrideRepository repo;
    private final CloudinaryService cloudinary;
    private final SocketIOServer socket;

    public RoomOverrideService(RoomOverrideRepository repo, CloudinaryService cloudinary, SocketIOServer socket) {
        this.repo = repo;
        this.cloudinary = cloudinary;
        this.socket = socket;
    }

    public Map<String, Object> current() {
        return view(repo.findById(1).orElseGet(RoomOverride::new));
    }

    /** One picture or one video. Replaces whatever is running. */
    public synchronized Map<String, Object> start(MultipartFile file, int hours) {
        if (file == null || file.isEmpty()) throw ApiException.badRequest("Choose a picture or a video");
        if (hours < 1 || hours > MAX_HOURS) throw ApiException.badRequest("Duration must be 1 to 24 hours");
        boolean video = file.getContentType() != null && file.getContentType().startsWith("video/");
        if (video && file.getSize() > MAX_VIDEO_BYTES) throw ApiException.badRequest("Video must be under 10 MB");
        if (!video && file.getSize() > MAX_IMAGE_BYTES) throw ApiException.badRequest("Picture must be under 5 MB");

        CloudinaryService.MediaResult up = cloudinary.uploadMedia(file, "commengine/room-override", video ? "video" : "image");

        RoomOverride o = repo.findById(1).orElseGet(RoomOverride::new);
        String oldVideo = o.getVideoPublicId(), oldImage = o.getImagePublicId();
        o.setVideoUrl(video ? up.url() : null);
        o.setVideoPublicId(video ? up.publicId() : null);
        o.setImageUrl(video ? null : up.url());
        o.setImagePublicId(video ? null : up.publicId());
        o.setExpiresAt(Instant.now().plus(Duration.ofHours(hours)));
        o = repo.save(o);
        cloudinary.delete(oldVideo, "video");
        cloudinary.delete(oldImage, "image");
        return publish(o);
    }

    public synchronized Map<String, Object> stop() {
        RoomOverride o = repo.findById(1).orElseGet(RoomOverride::new);
        String oldVideo = o.getVideoPublicId(), oldImage = o.getImagePublicId();
        o.setVideoUrl(null);
        o.setVideoPublicId(null);
        o.setImageUrl(null);
        o.setImagePublicId(null);
        o.setExpiresAt(null);
        o = repo.save(o);
        cloudinary.delete(oldVideo, "video");
        cloudinary.delete(oldImage, "image");
        return publish(o);
    }

    /** Tells every connected app right away. */
    private Map<String, Object> publish(RoomOverride o) {
        Map<String, Object> m = view(o);
        socket.getBroadcastOperations().sendEvent("audio:room-override", m);
        return m;
    }

    private Map<String, Object> view(RoomOverride o) {
        boolean on = o.isActive();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("active", on);
        m.put("videoUrl", on ? o.getVideoUrl() : null);
        // a video's first frame is shown until it starts
        String image = o.getVideoUrl() == null ? o.getImageUrl()
                : o.getVideoUrl().replace("/upload/", "/upload/so_0,f_jpg,q_auto/").replaceAll("\\.[^./]+$", ".jpg");
        m.put("imageUrl", on ? image : null);
        m.put("expiresAt", on ? o.getExpiresAt().toString() : null);
        // the app counts down with this, so a wrong phone clock does not matter
        m.put("remainingSeconds", on ? Math.max(1, Duration.between(Instant.now(), o.getExpiresAt()).toSeconds()) : 0);
        return m;
    }
}
