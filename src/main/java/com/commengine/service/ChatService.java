package com.commengine.service;

import com.commengine.common.ApiException;
import com.commengine.dto.DtoMapper;
import com.commengine.entity.Conversation;
import com.commengine.entity.Message;
import com.commengine.entity.MessageType;
import com.commengine.entity.User;
import com.commengine.repository.ConversationRepository;
import com.commengine.repository.MessageRepository;
import com.commengine.repository.UserRepository;
import com.corundumstudio.socketio.SocketIOServer;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
// See AudioRoomService for why this class-level readOnly transaction is required
// (open-in-view=false + lazy relations mapped by DtoMapper after the repository call).
@Transactional(readOnly = true)
public class ChatService {

    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final UserRepository userRepository;
    private final SocketIOServer socketIOServer;
    private final CloudinaryService cloudinary;
    @org.springframework.beans.factory.annotation.Autowired
    private PushService push;
    @org.springframework.beans.factory.annotation.Autowired
    private com.commengine.repository.UserBlockRepository blocks;

    /** Chats (and their pictures) older than this are deleted and no longer shown. */
    public static final int KEEP_DAYS = 3;
    private static final long MAX_IMAGE_BYTES = 8_000_000L;
    public static final String IMAGE_FOLDER = "commengine/chat";

    public ChatService(ConversationRepository conversationRepository, MessageRepository messageRepository,
                       UserRepository userRepository, SocketIOServer socketIOServer, CloudinaryService cloudinary) {
        this.cloudinary = cloudinary;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.userRepository = userRepository;
        this.socketIOServer = socketIOServer;
    }

    @Transactional
    public Conversation getOrCreateConversation(String userAId, String userBId) {
        String userOneId = userAId.compareTo(userBId) < 0 ? userAId : userBId;
        String userTwoId = userAId.compareTo(userBId) < 0 ? userBId : userAId;

        return conversationRepository.findByUserOneIdAndUserTwoId(userOneId, userTwoId)
                .orElseGet(() -> {
                    Conversation c = new Conversation();
                    c.setUserOne(userRepository.getReferenceById(userOneId));
                    c.setUserTwo(userRepository.getReferenceById(userTwoId));
                    return conversationRepository.save(c);
                });
    }

    public Map<String, Object> listConversations(User user) {
        List<Conversation> conversations = conversationRepository.findAllForUser(user.getId());
        List<Map<String, Object>> shaped = conversations.stream().map(c -> {
            Message last = messageRepository.findFirstByConversationIdOrderByCreatedAtDesc(c.getId())
                    .filter(m -> !m.getCreatedAt().isBefore(cutoff())).orElse(null); // only the last 3 days exist
            Map<String, Object> summary = DtoMapper.conversationSummary(c, user.getId(), last); // a mutable map
            String otherId = c.getUserOne().getId().equals(user.getId()) ? c.getUserTwo().getId() : c.getUserOne().getId();
            summary.put("blockedByMe", blocks.existsByBlockerIdAndBlockedId(user.getId(), otherId));
            return summary;
        }).collect(Collectors.toList());
        return Map.of("conversations", shaped);
    }

    @Transactional
    public Map<String, Object> openConversation(User user, String otherUserId) {
        if (otherUserId.equals(user.getId())) {
            throw ApiException.unprocessable("Cannot start a conversation with yourself");
        }
        User otherUser = userRepository.findById(otherUserId).orElseThrow(() -> ApiException.notFound("User not found"));
        Conversation conversation = getOrCreateConversation(user.getId(), otherUser.getId());
        return Map.of("conversation", DtoMapper.conversation(conversation));
    }

    @Transactional
    public Map<String, Object> getMessages(User user, String conversationId, Instant before, Integer limitParam) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.notFound("Conversation not found"));
        assertParticipant(conversation, user);

        int limit = Math.min(limitParam == null ? 50 : limitParam, 100);
        List<Message> messages = before != null
                ? messageRepository.findByConversationIdAndCreatedAtLessThanOrderByCreatedAtDesc(conversationId, before, PageRequest.of(0, limit))
                : messageRepository.findByConversationIdOrderByCreatedAtDesc(conversationId, PageRequest.of(0, limit));

        messageRepository.markConversationRead(conversationId, user.getId());

        Instant keepFrom = cutoff();
        List<Map<String, Object>> shaped = messages.stream().filter(m -> !m.getCreatedAt().isBefore(keepFrom)).map(DtoMapper::message).collect(Collectors.toList());
        Collections.reverse(shaped);
        return Map.of("messages", shaped);
    }

    @Transactional
    public Map<String, Object> sendMessage(User sender, String conversationId, String content, String mediaUrl, String type) {
        if ((content == null || content.isBlank()) && (mediaUrl == null || mediaUrl.isBlank())) {
            throw ApiException.unprocessable("content or mediaUrl is required");
        }
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.notFound("Conversation not found"));
        if (!conversation.getUserOne().getId().equals(sender.getId()) && !conversation.getUserTwo().getId().equals(sender.getId())) {
            throw ApiException.forbidden("Not authorized to message in this conversation");
        }

        MessageType messageType;
        try {
            messageType = MessageType.valueOf(type == null ? "TEXT" : type);
        } catch (IllegalArgumentException e) {
            messageType = MessageType.TEXT;
        }
        if (messageType == MessageType.IMAGE) requireImageRights(sender, mediaUrl);
        requireNotBlocked(conversation);
        return store(sender, conversation, content, mediaUrl, messageType);
    }

    /** VIP 4 and above can send pictures; the picture must be one uploaded through sendImage. */
    public static void requireImageRights(User sender, String mediaUrl) {
        if (sender.vipLevel() < VipService.MIN_CHAT_IMAGE_LEVEL) {
            throw new ApiException("Sending pictures in chat is for VIP members", HttpStatus.FORBIDDEN, Map.of("code", "VIP_REQUIRED"));
        }
        if (!isChatImageUrl(mediaUrl)) throw ApiException.unprocessable("Send the picture from the chat screen");
    }

    public static boolean isChatImageUrl(String url) {
        return url != null && url.contains("res.cloudinary.com") && url.contains("/" + IMAGE_FOLDER + "/");
    }

    public static Instant cutoff() {
        return Instant.now().minus(KEEP_DAYS, java.time.temporal.ChronoUnit.DAYS);
    }

    /** Upload a picture and send it as a chat message. VIP 4+. The picture is deleted with the message after 3 days. */
    @Transactional
    public Map<String, Object> sendImage(User sender, String conversationId, MultipartFile image) {
        if (sender.vipLevel() < VipService.MIN_CHAT_IMAGE_LEVEL) {
            throw new ApiException("Sending pictures in chat is for VIP members", HttpStatus.FORBIDDEN, Map.of("code", "VIP_REQUIRED"));
        }
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.notFound("Conversation not found"));
        if (!conversation.getUserOne().getId().equals(sender.getId()) && !conversation.getUserTwo().getId().equals(sender.getId())) {
            throw ApiException.forbidden("Not authorized to message in this conversation");
        }
        requireNotBlocked(conversation);
        if (image == null || image.isEmpty()) throw ApiException.unprocessable("Choose a picture");
        if (image.getSize() > MAX_IMAGE_BYTES) throw ApiException.unprocessable("Picture must be under 8 MB");
        try {
            byte[] all = image.getBytes();
            if (!VipService.looksLikeImage(java.util.Arrays.copyOf(all, Math.min(all.length, 16)))) {
                throw ApiException.unprocessable("Use a JPG, PNG or WebP picture");
            }
        } catch (java.io.IOException e) {
            throw ApiException.unprocessable("Could not read the picture");
        }
        CloudinaryService.MediaResult up = cloudinary.uploadMedia(image, IMAGE_FOLDER, "image");
        return store(sender, conversation, null, up.url(), MessageType.IMAGE);
    }

    private Map<String, Object> store(User sender, Conversation conversation, String content, String mediaUrl, MessageType type) {
        Message message = new Message();
        message.setConversation(conversation);
        message.setSender(sender);
        message.setContent(content);
        message.setMediaUrl(mediaUrl);
        message.setType(type);
        messageRepository.save(message);

        conversation.setUpdatedAt(Instant.now());
        conversationRepository.save(conversation);

        String recipientId = conversation.getUserOne().getId().equals(sender.getId())
                ? conversation.getUserTwo().getId() : conversation.getUserOne().getId();

        Map<String, Object> messageJson = DtoMapper.message(message);
        socketIOServer.getRoomOperations("user:" + recipientId).sendEvent("chat:new-message", messageJson);

        // phone notification (works when the app is closed)
        String preview = type == MessageType.IMAGE ? "\uD83D\uDCF7 Photo"
                : (content == null || content.isBlank()) ? "New message"
                : (content.length() > 120 ? content.substring(0, 120) + "\u2026" : content);
        push.toUser(recipientId, sender.getName(), preview, Map.of("type", "chat", "conversationId", conversation.getId()));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message", messageJson);
        return data;
    }

    private void requireNotBlocked(Conversation c) {
        if (blocks.isBlockedEitherWay(c.getUserOne().getId(), c.getUserTwo().getId())) {
            throw ApiException.forbidden("You can't message this user");
        }
    }

    private void assertParticipant(Conversation conversation, User user) {
        if (!conversation.getUserOne().getId().equals(user.getId()) && !conversation.getUserTwo().getId().equals(user.getId())) {
            throw ApiException.forbidden("Not authorized to view this conversation");
        }
    }
}