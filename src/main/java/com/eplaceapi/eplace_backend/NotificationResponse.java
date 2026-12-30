package com.eplaceapi.eplace_backend;

import java.time.LocalDateTime;

public record NotificationResponse(
        Long id,
        Long userId,
        Long senderId,
        String title,
        String message,
        NotificationType type,
        boolean isRead,
        String senderProfilePictureUrl,
        LocalDateTime createdAt
) {}