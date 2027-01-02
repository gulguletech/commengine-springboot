package com.commengine.socket;

/** Mirrors the seat shape broadcast by sockets/audioRoomSocket.js (null = empty seat). */
public class Seat {
    public String userId;
    public String name;
    public String avatarUrl;
    public boolean isMuted;
    /** Equipped avatar frame (store), or null. */
    public String frameUrl;
    /** VIP 5+ short video profile picture, or null. */
    public String avatarVideoUrl;
    /** Gifts received since this person entered the room. */
    public int giftCount;
    /** Beans earned from gifts since this person entered the room (shown under the seat). */
    public long giftBeans;

    public Seat() {}

    /** Lets the app match Agora's "who is speaking" reports to a seat. */
    public long getAgoraUid() {
        return userId == null ? 0 : com.commengine.util.AgoraUidUtil.deriveAgoraUid(userId);
    }

    public Seat(String userId, String name, String avatarUrl, boolean isMuted) {
        this(userId, name, avatarUrl, isMuted, null);
    }

    public Seat(String userId, String name, String avatarUrl, boolean isMuted, String frameUrl) {
        this.userId = userId;
        this.name = name;
        this.avatarUrl = avatarUrl;
        this.isMuted = isMuted;
        this.frameUrl = frameUrl;
    }
}
