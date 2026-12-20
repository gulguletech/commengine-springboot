package com.commengine.service;

import com.commengine.entity.Message;
import com.commengine.repository.MessageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Chats disappear after 3 days: the messages and the pictures / audio / video that were sent in them are deleted from the
 * database AND from the cloud, so old chats never pile up in storage.
 */
@Component
public class ChatCleanupSweeper {

    private static final Logger log = LoggerFactory.getLogger(ChatCleanupSweeper.class);

    private final MessageRepository messages;
    private final CloudinaryService cloudinary;

    public ChatCleanupSweeper(MessageRepository messages, CloudinaryService cloudinary) {
        this.messages = messages;
        this.cloudinary = cloudinary;
    }

    @Scheduled(fixedDelay = 20 * 60_000L, initialDelay = 90_000L)
    public void sweep() {
        try {
            Instant cutoff = ChatService.cutoff();
            int total = 0;
            for (int round = 0; round < 20; round++) {
                List<Message> old = messages.findTop500ByCreatedAtBefore(cutoff);
                if (old.isEmpty()) break;
                for (Message m : old) {
                    if (m.getMediaUrl() != null && !m.getMediaUrl().isBlank()) cloudinary.deleteOwnedUpload(m.getMediaUrl());
                }
                messages.deleteAllInBatch(old);
                total += old.size();
                if (old.size() < 500) break;
            }
            if (total > 0) log.info("Chat clean-up removed {} messages older than {} days", total, ChatService.KEEP_DAYS);
        } catch (Exception e) {
            log.warn("Chat clean-up failed", e);
        }
    }
}
