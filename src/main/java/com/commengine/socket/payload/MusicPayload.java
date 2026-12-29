package com.commengine.socket.payload;

public class MusicPayload {
    private String roomId;
    private Boolean playing;

    public String getRoomId() { return roomId; }
    public void setRoomId(String roomId) { this.roomId = roomId; }
    public Boolean getPlaying() { return playing; }
    public void setPlaying(Boolean playing) { this.playing = playing; }
}
