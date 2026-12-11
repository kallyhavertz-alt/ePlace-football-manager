package com.eplaceapi.eplace_backend;

import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/chat")
@RequiredArgsConstructor
public class ChatController {

    private final ChatService chatService;

    @PostMapping("/send")
    public ResponseEntity<MessageResponse> sendMessage(
            @RequestParam Long userId,
            @RequestBody SendMessageRequest request) {
        return ResponseEntity.ok(chatService.sendMessage(userId, request));
    }

    @GetMapping("/conversations")
    public ResponseEntity<List<ConversationResponse>> getUserConversations(
            @RequestParam Long userId) {
        return ResponseEntity.ok(chatService.getUserConversations(userId));
    }

    @GetMapping("/conversations/{conversationId}/messages")
    public ResponseEntity<List<MessageResponse>> getConversationMessages(
            @PathVariable UUID conversationId,
            @RequestParam Long userId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime cursor,
            @RequestParam(defaultValue = "30") int limit) {
        return ResponseEntity.ok(chatService.getConversationMessages(userId, conversationId, cursor, limit));
    }

    @PutMapping("/conversations/{conversationId}/read")
    public ResponseEntity<Void> markAsRead(
            @PathVariable UUID conversationId,
            @RequestParam Long userId) {
        chatService.markConversationAsRead(userId, conversationId);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/messages/delete-for-me")
    public ResponseEntity<Void> deleteMessagesForMe(
            @RequestParam Long userId,
            @RequestBody BatchDeleteForMeRequest request) {
        chatService.deleteMessagesForMe(userId, request);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/conversations/{conversationId}/clear")
    public ResponseEntity<Void> clearChat(
            @PathVariable UUID conversationId,
            @RequestParam Long userId) {
        chatService.clearChatForUser(userId, conversationId);
        return ResponseEntity.ok().build();
    }

    @PutMapping("/conversations/{conversationId}/disappearing")
    public ResponseEntity<Object> updateDisappearingSetting(
            @PathVariable UUID conversationId,
            @RequestParam Long userId,
            @RequestBody DisappearingSettingRequest request) {
        return ResponseEntity.ok(chatService.updateDisappearingSetting(userId, conversationId, request));
    }
}
