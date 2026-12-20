package com.commengine.service;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import com.commengine.common.ApiException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Mirrors middleware/upload.js (multer-storage-cloudinary config). */
@Service
public class CloudinaryService {

    private static final Set<String> ALLOWED_FORMATS = Set.of(
            "jpg", "jpeg", "png", "webp", "mp4", "mov", "mp3", "wav", "m4a"
    );

    public record UploadResult(String url, String publicId, String resourceType) {}

    private final Cloudinary cloudinary;

    public CloudinaryService(Cloudinary cloudinary) {
        this.cloudinary = cloudinary;
    }

    /** Result of a gift upload: `duration` is in seconds and only set for videos. */
    public record MediaResult(String url, String publicId, Double duration) {}

    /**
     * Uploads one image or video into its own folder and reports the video length.
     * `kind` is "image" or "video"; the file's content type must match it.
     */
    public MediaResult uploadMedia(MultipartFile file, String folder, String kind) {
        if (file == null || file.isEmpty()) {
            throw ApiException.unprocessable("No file uploaded");
        }
        String contentType = file.getContentType() == null ? "" : file.getContentType();
        if (!contentType.startsWith(kind + "/")) {
            throw ApiException.unprocessable("Please upload a valid " + kind + " file");
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> result = cloudinary.uploader().upload(file.getBytes(), ObjectUtils.asMap(
                    "folder", folder,
                    "resource_type", kind
            ));
            Object d = result.get("duration");
            Double duration = d instanceof Number n ? n.doubleValue() : null;
            return new MediaResult(String.valueOf(result.get("secure_url")), String.valueOf(result.get("public_id")), duration);
        } catch (IOException e) {
            throw new ApiException("File upload failed: " + e.getMessage(), org.springframework.http.HttpStatus.BAD_GATEWAY);
        }
    }

    /** Best-effort delete of an old asset. Never throws. */
    public void delete(String publicId, String kind) {
        if (publicId == null || publicId.isBlank()) return;
        try {
            cloudinary.uploader().destroy(publicId, ObjectUtils.asMap("resource_type", kind));
        } catch (Exception ignored) {
            // leaving an orphan file in Cloudinary is better than failing the admin's request
        }
    }

    /** Uploads we make for users (profile picture, chat media, own backgrounds, video pictures). Never store / gift / banner art. */
    private static final java.util.regex.Pattern USER_UPLOAD =
            java.util.regex.Pattern.compile("^commengine/(?:[^/]+|chat/[^/]+|vip-backgrounds/[^/]+|avatar-videos/[^/]+)$");

    /**
     * Deletes a file a USER uploaded (found by its url) so a replaced picture / expired chat media does not pile up in the
     * cloud. Anything that is not a plain user upload (store items, gifts, banners, another site) is left alone. Never throws.
     */
    public void deleteOwnedUpload(String url) {
        try {
            String id = publicIdInFolder(url, "commengine");
            if (id == null || !USER_UPLOAD.matcher(id).matches()) return;
            delete(id, url.contains("/video/upload/") ? "video" : "image");
        } catch (Exception ignored) {
            // an orphan file is better than a failed request
        }
    }

    /**
     * The Cloudinary public id of an image WE uploaded into `folder` (null for anything else: another folder, another
     * site, a plain link). Used to delete a replaced picture without ever touching an image that belongs to something else.
     */
    public String publicIdInFolder(String url, String folder) {
        if (url == null || !url.contains("res.cloudinary.com")) return null;
        int i = url.indexOf("/upload/");
        if (i < 0) return null;
        String rest = url.substring(i + "/upload/".length());
        rest = rest.replaceFirst("^v\\d+/", "");                 // version segment
        int q = rest.indexOf('?');
        if (q >= 0) rest = rest.substring(0, q);
        int dot = rest.lastIndexOf('.');
        if (dot > rest.lastIndexOf('/')) rest = rest.substring(0, dot); // file extension
        return rest.startsWith(folder + "/") ? rest : null;
    }

    public UploadResult upload(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.unprocessable("No file uploaded");
        }

        String contentType = file.getContentType() == null ? "" : file.getContentType();
        boolean isVideo = contentType.startsWith("video/");
        boolean isAudio = contentType.startsWith("audio/");
        String resourceType = (isVideo || isAudio) ? "video" : "image"; // Cloudinary buckets audio under "video"

        String extension = extensionOf(file.getOriginalFilename());
        if (extension != null && !ALLOWED_FORMATS.contains(extension.toLowerCase())) {
            throw ApiException.unprocessable("Unsupported file format: " + extension);
        }

        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> result = cloudinary.uploader().upload(file.getBytes(), ObjectUtils.asMap(
                    "folder", "commengine",
                    "resource_type", resourceType
            ));
            return new UploadResult(
                    String.valueOf(result.get("secure_url")),
                    String.valueOf(result.get("public_id")),
                    String.valueOf(result.get("resource_type"))
            );
        } catch (IOException e) {
            throw new ApiException("File upload failed: " + e.getMessage(), org.springframework.http.HttpStatus.BAD_GATEWAY);
        }
    }

    private static String extensionOf(String filename) {
        if (filename == null) return null;
        int idx = filename.lastIndexOf('.');
        return idx == -1 ? null : filename.substring(idx + 1);
    }
}
