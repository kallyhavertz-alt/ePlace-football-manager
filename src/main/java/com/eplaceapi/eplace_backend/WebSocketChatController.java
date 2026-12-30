package com.eplaceapi.eplace_backend;

import lombok.RequiredArgsConstructor;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.util.List;
import java.util.Map;

@Controller
@RequiredArgsConstructor
public class WebSocketChatController {

    private final ChatService chatService;
    private final SimpMessagingTemplate messagingTemplate;
    private final ConversationParticipantRepository participantRepository;
    private final NotificationService notificationService;
    private final UserRepository userRepository;


    @MessageMapping("/chat.send")
    public void sendChatMessage(@Payload SendMessageRequest request, SimpMessageHeaderAccessor headerAccessor) {

        Long senderId = request.getSenderId() != null
                ? request.getSenderId()
                : extractUserId(headerAccessor);

        MessageResponse savedMessage = chatService.sendMessage(senderId, request);

        Long recipientId = request.getRecipientId();

        if (recipientId == null && request.getConversationId() != null) {
            List<ConversationParticipant> participants = participantRepository.findByConversationId(request.getConversationId());
            recipientId = participants.stream()
                    .map(ConversationParticipant::getUserId)
                    .filter(id -> !id.equals(senderId))
                    .findFirst()
                    .orElse(null);
        }


        if (recipientId != null) {
            messagingTemplate.convertAndSendToUser(
                    recipientId.toString(),
                    "/queue/messages",
                    savedMessage
            );

            String senderUsername = userRepository.findById(senderId)
                    .map(User::getUsername)
                    .orElse("Player " + senderId);

            notificationService.sendChatMessageNotification(
                    recipientId,
                    senderId,
                    senderUsername,
                    savedMessage.getConversationId() != null ? savedMessage.getConversationId().toString() : null,
                    savedMessage.getId() != null ? savedMessage.getId().toString() : null,
                    savedMessage.getType() != null ? savedMessage.getType().name() : "TEXT",
                    savedMessage.getContent()
            );
        }

        messagingTemplate.convertAndSendToUser(
                senderId.toString(),
                "/queue/messages",
                savedMessage
        );
    }
    private Long extractUserId(SimpMessageHeaderAccessor headerAccessor) {
        Principal principal = headerAccessor.getUser();
        if (principal != null && principal.getName() != null) {
            try {
                return Long.parseLong(principal.getName());
            } catch (NumberFormatException ignored) {}
        }

        String userIdHeader = headerAccessor.getFirstNativeHeader("user-id");
        if (userIdHeader != null) {
            try {
                return Long.parseLong(userIdHeader);
            } catch (NumberFormatException ignored) {}
        }

        Map<String, Object> sessionAttributes = headerAccessor.getSessionAttributes();
        if (sessionAttributes != null && sessionAttributes.containsKey("userId")) {
            try {
                return Long.parseLong(sessionAttributes.get("userId").toString());
            } catch (NumberFormatException ignored) {}
        }

        throw new IllegalStateException("WebSocket client is not authenticated: Missing 'user-id' in headers or session.");
    }
    @MessageMapping("/chat.typing")
    public void handleTyping(@Payload Map<String, Object> payload, SimpMessageHeaderAccessor headerAccessor) {
        Long senderId = payload.get("senderId") != null
                ? Long.valueOf(payload.get("senderId").toString())
                : extractUserId(headerAccessor);

        Long recipientId = payload.get("recipientId") != null
                ? Long.valueOf(payload.get("recipientId").toString())
                : null;

        if (recipientId == null && payload.get("conversationId") != null) {
            try {
                java.util.UUID convId = java.util.UUID.fromString(payload.get("conversationId").toString());
                recipientId = participantRepository.findByConversationId(convId).stream()
                        .map(ConversationParticipant::getUserId)
                        .filter(id -> !id.equals(senderId))
                        .findFirst()
                        .orElse(null);
            } catch (IllegalArgumentException ignored) {}
        }

        if (recipientId != null) {
            boolean isTyping = Boolean.TRUE.equals(payload.get("isTyping"));
            messagingTemplate.convertAndSendToUser(
                    recipientId.toString(),
                    "/queue/typing",
                    Map.of(
                            "senderId", senderId,
                            "conversationId", payload.getOrDefault("conversationId", ""),
                            "isTyping", isTyping
                    )
            );
        }
    }
    @MessageMapping("/chat.react")
    public void handleMessageReaction(
            @Payload Map<String, Object> payload,
            SimpMessageHeaderAccessor headerAccessor
    ) {
        Long actorId = payload.get("userId") != null
                ? Long.valueOf(payload.get("userId").toString())
                : extractUserId(headerAccessor);

        Object rawMsgId = payload.get("messageId");
        if (rawMsgId == null) {
            throw new IllegalArgumentException("messageId is required for reaction");
        }
        java.util.UUID messageId = java.util.UUID.fromString(rawMsgId.toString());
        String emoji = payload.get("emoji") != null ? payload.get("emoji").toString() : null;

        MessageResponse updated = chatService.reactToMessage(actorId, messageId, emoji);
        broadcastToConversationParticipants(updated);
    }

    @MessageMapping("/chat.unsend")
    public void handleUnsendMessage(
            @Payload Map<String, Object> payload,
            SimpMessageHeaderAccessor headerAccessor
    ) {
        Long senderId = payload.get("userId") != null
                ? Long.valueOf(payload.get("userId").toString())
                : extractUserId(headerAccessor);

        Object rawMsgId = payload.get("messageId");
        if (rawMsgId == null) {
            throw new IllegalArgumentException("messageId is required to unsend");
        }
        java.util.UUID messageId = java.util.UUID.fromString(rawMsgId.toString());

        MessageResponse updated = chatService.unsendMessage(senderId, messageId);
        broadcastToConversationParticipants(updated);
    }

    private void broadcastToConversationParticipants(MessageResponse message) {
        if (message == null || message.getConversationId() == null) return;

        List<ConversationParticipant> participants =
                participantRepository.findByConversationId(message.getConversationId());

        for (ConversationParticipant participant : participants) {
            messagingTemplate.convertAndSendToUser(
                    participant.getUserId().toString(),
                    "/queue/messages",
                    message
            );
        }
    }

}