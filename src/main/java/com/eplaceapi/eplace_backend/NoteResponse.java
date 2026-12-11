package com.eplaceapi.eplace_backend;

import lombok.Data;
import java.time.LocalDateTime;
import java.util.UUID;

@Data
public class NoteResponse {
    private UUID id;
    private Long userId;
    private String username;
    private String profilePictureUrl;
    private String content;
    private String reactionEmoji;
    private Long reactedByUserId;
    private LocalDateTime createdAt;
    private LocalDateTime expiresAt;
    private boolean canInteract;
}