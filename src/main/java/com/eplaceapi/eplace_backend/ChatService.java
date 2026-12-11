package com.eplaceapi.eplace_backend;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public interface ChatService {
    MessageResponse sendMessage(Long senderId, SendMessageRequest request);
    List<ConversationResponse> getUserConversations(Long userId);
    void deleteMessagesForMe(Long userId, BatchDeleteForMeRequest request);

    void clearChatForUser(Long userId, UUID conversationId);
    List<MessageResponse> getConversationMessages(Long userId, UUID conversationId, LocalDateTime cursor, int limit);
    void markConversationAsRead(Long userId, UUID conversationId);
    MessageResponse reactToMessage(Long actorId, UUID messageId, String emoji);
    MessageResponse unsendMessage(Long senderId, UUID messageId);

    Object updateDisappearingSetting(Long userId, UUID conversationId, DisappearingSettingRequest request);

}
