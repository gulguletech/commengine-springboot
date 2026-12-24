package com.commengine.socket.payload;

import lombok.Data;

@Data
public class EmojiPayload {
    private String roomId;
    private String emojiId;
}
