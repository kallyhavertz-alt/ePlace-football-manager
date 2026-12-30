package com.eplaceapi.eplace_backend;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ChatServiceImpl implements ChatService {

    private static final int SEVEN_DAYS_IN_SECONDS = 7 * 24 * 60 * 60; // 604800

    private final ConversationRepository conversationRepository;
    private final ConversationParticipantRepository participantRepository;
    private final MessageRepository messageRepository;
    private final DeletedMessageForUserRepository deletedMessageForUserRepository;
    private final UserRepository userRepository;
    private final FriendshipRepository friendshipRepository;
    private final UserProfileRepository userProfileRepository;
    private final SimpMessagingTemplate messagingTemplate;

    private static final List<MessageStatus> UNREAD_STATUSES =
            List.of(MessageStatus.SENT, MessageStatus.DELIVERED);

    @Override
    @Transactional
    public MessageResponse sendMessage(Long senderId, SendMessageRequest request) {
        Long recipientId = request.getRecipientId();
        UUID conversationId = request.getConversationId();

        if (senderId.equals(recipientId)) {
            throw new IllegalArgumentException("You cannot message yourself.");
        }

        Conversation conversation;
        if (conversationId != null) {
            conversation = conversationRepository.findById(conversationId)
                    .orElseThrow(() -> new RuntimeException("Conversation not found"));
        } else {
            if (recipientId == null) {
                throw new IllegalArgumentException("Recipient ID is required when starting a new chat.");
            }

            conversation = conversationRepository.findDirectConversationBetweenUsers(
                    senderId, recipientId, ConversationType.DIRECT
            ).orElseGet(() -> {
                Conversation newConv = new Conversation();
                newConv.setType(ConversationType.DIRECT);
                Conversation savedConv = conversationRepository.save(newConv);

                ConversationParticipant p1 = new ConversationParticipant();
                p1.setConversation(savedConv);
                p1.setUserId(senderId);
                participantRepository.save(p1);

                ConversationParticipant p2 = new ConversationParticipant();
                p2.setConversation(savedConv);
                p2.setUserId(recipientId);
                participantRepository.save(p2);

                return savedConv;
            });
        }

        requireParticipant(conversation.getId(), senderId);

        boolean areFriends = recipientId != null && isFriend(senderId, recipientId);
        ConversationParticipant senderParticipant = participantRepository
                .findByConversationIdAndUserId(conversation.getId(), senderId)
                .orElseThrow(() -> new RuntimeException("Participant record not found"));

        if (!areFriends) {
            if (senderParticipant.getMessagesSentCount() >= 50) {
                throw new IllegalStateException("You have reached the 50-message limit for non-friends. Add this user as a friend to continue chatting.");
            }
            senderParticipant.incrementMessagesSent();
            participantRepository.save(senderParticipant);
        }

        String resolvedReplyContent = request.getReplyToContent();
        UUID resolvedReplyId = request.getReplyToMessageId();

        if ((resolvedReplyContent == null || resolvedReplyContent.isBlank()) && resolvedReplyId != null) {
            resolvedReplyContent = messageRepository.findById(resolvedReplyId)
                    .map(Message::getContent)
                    .orElse(null);
        }

        LocalDateTime now = LocalDateTime.now();

        Message message = new Message();
        message.setConversation(conversation);
        message.setSenderId(senderId);
        message.setMediaUrl(request.getMediaUrl());
        message.setMediaType(request.getMediaType());
        message.setMediaDurationSeconds(request.getMediaDurationSeconds());
        message.setContent(request.getContent());
        message.setReplyToMessageId(resolvedReplyId);
        message.setReplyToContent(resolvedReplyContent);
        message.setType(request.getType() != null ? request.getType() : MessageType.TEXT);
        message.setStatus(MessageStatus.SENT);
        message.setExpiresAt(computeExpiresAt(conversation, now));

        Message savedMessage = messageRepository.save(message);

        // Hook for push notifications (e.g. FCM) goes here once ChatNotificationService is added.
        return mapToMessageResponse(savedMessage);
    }

    @Override
    @Transactional
    public MessageResponse reactToMessage(Long actorId, UUID messageId, String emoji) {
        Message message = messageRepository.findById(messageId)
                .orElseThrow(() -> new IllegalArgumentException("Message not found"));

        if (message.isUnsent()) {
            throw new IllegalStateException("Cannot react to a message that was unsent.");
        }

        requireParticipant(message.getConversation().getId(), actorId);

        String trimmedEmoji = emoji != null ? emoji.trim() : "";
        if (trimmedEmoji.isEmpty()) {
            message.setReactionEmoji(null);
            message.setReactedByUserId(null);
        } else if (actorId.equals(message.getReactedByUserId())
                && trimmedEmoji.equals(message.getReactionEmoji())) {
            message.setReactionEmoji(null);
            message.setReactedByUserId(null);
        } else {
            message.setReactionEmoji(trimmedEmoji);
            message.setReactedByUserId(actorId);
        }

        Message saved = messageRepository.save(message);
        return mapToMessageResponse(saved);
    }

    @Override
    @Transactional
    public MessageResponse unsendMessage(Long senderId, UUID messageId) {
        Message message = messageRepository.findById(messageId)
                .orElseThrow(() -> new IllegalArgumentException("Message not found"));

        if (!message.getSenderId().equals(senderId)) {
            throw new SecurityException("Only the sender can unsend this message.");
        }

        if (!message.isUnsent()) {
            message.markAsUnsent();
            messageRepository.save(message);
        }

        return mapToMessageResponse(message);
    }

    @Override
    @Transactional
    public void deleteMessagesForMe(Long userId, BatchDeleteForMeRequest request) {
        if (request == null || request.getConversationId() == null) {
            throw new IllegalArgumentException("Conversation ID is required.");
        }
        requireParticipant(request.getConversationId(), userId);

        if (request.getMessageIds() == null || request.getMessageIds().isEmpty()) {
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        for (UUID messageId : request.getMessageIds()) {
            if (!deletedMessageForUserRepository.existsByUserIdAndMessageId(userId, messageId)) {
                DeletedMessageForUser entry = new DeletedMessageForUser();
                entry.setUserId(userId);
                entry.setConversationId(request.getConversationId());
                entry.setMessageId(messageId);
                entry.setDeletedAt(now);
                deletedMessageForUserRepository.save(entry);
            }
        }
    }

    @Override
    @Transactional
    public void clearChatForUser(Long userId, UUID conversationId) {
        requireParticipant(conversationId, userId);

        List<Message> messages = messageRepository.findByConversationIdOrderByCreatedAtAsc(conversationId);
        LocalDateTime now = LocalDateTime.now();

        for (Message msg : messages) {
            if (!deletedMessageForUserRepository.existsByUserIdAndMessageId(userId, msg.getId())) {
                DeletedMessageForUser entry = new DeletedMessageForUser();
                entry.setUserId(userId);
                entry.setConversationId(conversationId);
                entry.setMessageId(msg.getId());
                entry.setDeletedAt(now);
                deletedMessageForUserRepository.save(entry);
            }
        }
    }

    @Override
    @Transactional
    public Object updateDisappearingSetting(Long userId, UUID conversationId, DisappearingSettingRequest request) {
        requireParticipant(conversationId, userId);

        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> new RuntimeException("Conversation not found"));

        boolean enabled = request != null && request.isEnabled();
        if (enabled) {
            int seconds = (request.getDurationSeconds() != null && request.getDurationSeconds() > 0)
                    ? request.getDurationSeconds()
                    : SEVEN_DAYS_IN_SECONDS;
            conversation.setDisappearingSeconds(seconds);
        } else {
            conversation.setDisappearingSeconds(null);
        }

        Conversation saved = conversationRepository.save(conversation);
        int activeSeconds = saved.getDisappearingSeconds() != null ? saved.getDisappearingSeconds() : 0;

        Map<String, Object> payload = Map.of(
                "eventType", "DISAPPEARING_SETTING_UPDATED",
                "conversationId", conversationId.toString(),
                "enabled", saved.getDisappearingSeconds() != null,
                "disappearingSeconds", activeSeconds,
                "updatedBy", userId
        );

        List<ConversationParticipant> participants = participantRepository.findByConversationId(conversationId);
        for (ConversationParticipant participant : participants) {
            messagingTemplate.convertAndSendToUser(
                    String.valueOf(participant.getUserId()),
                    "/queue/messages",
                    payload
            );
        }

        return payload;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConversationResponse> getUserConversations(Long userId) {
        List<ConversationParticipant> myParticipations = participantRepository.findUserConversationsOrderedByRecent(userId);
        LocalDateTime now = LocalDateTime.now();



        return myParticipations.stream().map(myPart -> {
            Conversation conv = myPart.getConversation();


            List<ConversationParticipant> allParts = participantRepository.findByConversationId(conv.getId());
            Long otherUserId = allParts.stream()
                    .map(ConversationParticipant::getUserId)
                    .filter(id -> !id.equals(userId))
                    .findFirst()
                    .orElse(userId);

            User otherUser = userRepository.findById(otherUserId).orElse(null);

            UserSummaryDto otherDto = new UserSummaryDto();
            if (otherUser != null) {
                otherDto.setId(otherUser.getId());
                otherDto.setUsername(otherUser.getUsername());
                otherDto.setOnline(true);
                otherDto.setLastSeenText("Active now");
            }

            Set<UUID> hiddenIds = new HashSet<>(
                    deletedMessageForUserRepository.findDeletedMessageIdsByUserAndConversation(userId, conv.getId())
            );

            Message lastMsg = messageRepository.findFirstByConversationIdOrderByCreatedAtDesc(conv.getId())
                    .filter(m -> !isExpired(m, now) && !hiddenIds.contains(m.getId()))
                    .orElse(null);

           // long unreadCount = messageRepository.countUnreadMessages(conv.getId(), userId, MessageStatus.READ);
            long unreadCount = messageRepository.countUnreadMessages(
                    conv.getId(), userId, UNREAD_STATUSES);

            boolean areFriends = otherUser != null && isFriend(userId, otherUser.getId());

            ConversationResponse resp = new ConversationResponse();
            resp.setConversationId(conv.getId());
            resp.setOtherParticipant(otherDto);
            resp.setLastMessageSnippet(lastMsg != null ? lastMsg.getEffectiveContent() : "No messages yet");
            resp.setLastMessageStatus(lastMsg != null ? lastMsg.getStatus() : MessageStatus.SENT);
            resp.setLastMessageAt(lastMsg != null ? lastMsg.getCreatedAt() : conv.getCreatedAt());
            resp.setUnreadCount(unreadCount);
            resp.setNonFriendChat(!areFriends);
            resp.setMessagesSentByMe(myPart.getMessagesSentCount());

            return resp;
        }).collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<MessageResponse> getConversationMessages(Long userId, UUID conversationId, LocalDateTime cursor, int limit) {
        requireParticipant(conversationId, userId);

        PageRequest pageable = PageRequest.of(0, limit);
        List<Message> messages;

        if (cursor == null) {
            messages = messageRepository.findByConversationIdOrderByCreatedAtDesc(conversationId, pageable);
        } else {
            messages = messageRepository.findOlderMessages(conversationId, cursor, pageable);
        }

        LocalDateTime now = LocalDateTime.now();
        Set<UUID> hiddenIds = new HashSet<>(
                deletedMessageForUserRepository.findDeletedMessageIdsByUserAndConversation(userId, conversationId)
        );

        return messages.stream()
                .filter(m -> !isExpired(m, now))
                .filter(m -> !hiddenIds.contains(m.getId()))
                .map(this::mapToMessageResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public void markConversationAsRead(Long userId, UUID conversationId) {
        requireParticipant(conversationId, userId);
        messageRepository.markMessagesAsRead(
                conversationId, userId, UNREAD_STATUSES, MessageStatus.READ);
    }

    private ConversationParticipant requireParticipant(UUID conversationId, Long userId) {
        return participantRepository.findByConversationIdAndUserId(conversationId, userId)
                .orElseThrow(() -> new SecurityException("Not a participant in this conversation"));
    }

    private LocalDateTime computeExpiresAt(Conversation conversation, LocalDateTime createdAt) {
        Integer seconds = conversation.getDisappearingSeconds();
        if (seconds != null && seconds > 0) {
            return createdAt.plusSeconds(seconds);
        }
        return null;
    }

    private boolean isExpired(Message message, LocalDateTime now) {
        return message.getExpiresAt() != null && message.getExpiresAt().isBefore(now);
    }

    private boolean isFriend(Long user1Id, Long user2Id) {
        return friendshipRepository.findFriendshipBetween(user1Id, user2Id)
                .map(f -> f.getStatus() == FriendshipStatus.ACCEPTED)
                .orElse(false);
    }

    private MessageResponse mapToMessageResponse(Message message) {
        MessageResponse response = new MessageResponse();
        response.setId(message.getId());
        response.setConversationId(message.getConversation().getId());
        response.setSenderId(message.getSenderId());
        response.setContent(message.getEffectiveContent());
        response.setReplyToMessageId(message.getReplyToMessageId());
        response.setReplyToContent(message.getReplyToContent());
        response.setType(message.getType());
        response.setStatus(message.getStatus());
        response.setReactionEmoji(message.getReactionEmoji());
        response.setReactedByUserId(message.getReactedByUserId());
        response.setUnsent(message.isUnsent());
        response.setCreatedAt(message.getCreatedAt());
        response.setMediaUrl(message.getMediaUrl());
        response.setMediaType(message.getMediaType());
        response.setMediaDurationSeconds(message.getMediaDurationSeconds());
        return response;
    }
}