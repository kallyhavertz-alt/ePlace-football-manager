package com.eplaceapi.eplace_backend;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class NotificationServiceImpl implements NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationServiceImpl.class);

    private final NotificationRepository notificationRepository;
    private final UserProfileRepository userProfileRepository;

    public NotificationServiceImpl(NotificationRepository notificationRepository,
                                   UserProfileRepository userProfileRepository) {
        this.notificationRepository = notificationRepository;
        this.userProfileRepository = userProfileRepository;
    }

    @Override
    @Transactional
    public void sendNotificationToUser(Long userId, Long senderId, String title, String message) {
        Notification notification = new Notification(userId, title, message, NotificationType.SYSTEM);
        notification.setSenderId(senderId);
        notificationRepository.save(notification);

        String pictureUrl = null;
        if (senderId != null) {
            pictureUrl = userProfileRepository.findByUserId(senderId)
                    .map(UserProfile::getProfilePictureUrl)
                    .orElse(null);
        }

        sendFcmPushToUserTopic(userId, title, message, NotificationType.SYSTEM.name(), pictureUrl);
    }

    @Override
    @Transactional
    public void sendChatMessageNotification(
            Long recipientUserId,
            Long senderId,
            String senderUsername,
            String conversationId,
            String messageId,
            String messageType,
            String previewText
    ) {
        if (recipientUserId == null || recipientUserId.equals(senderId)) {
            return;
        }

        String displaySender = (senderUsername != null && !senderUsername.isBlank())
                ? senderUsername
                : "New message";
        String normalizedType = (messageType != null && !messageType.isBlank())
                ? messageType.trim().toUpperCase()
                : "TEXT";
        String body = (previewText != null && !previewText.isBlank())
                ? previewText
                : defaultChatPreview(normalizedType);

        String title = "💬 " + displaySender;

        NotificationType notifType = resolveChatNotificationType();
        Notification notification = new Notification(recipientUserId, title, body, notifType);
        // notificationRepository.save(notification);

        UserProfile senderProfile = (senderId != null)
                ? userProfileRepository.findByUserId(senderId).orElse(null)
                : null;
        String pictureUrl = senderProfile != null ? senderProfile.getProfilePictureUrl() : null;

        try {
            String userTopic = "user_" + recipientUserId;

            com.google.firebase.messaging.Notification fcmNotification =
                    com.google.firebase.messaging.Notification.builder()
                            .setTitle(title)
                            .setBody(body)
                            .build();

            Message.Builder builder = Message.builder()
                    .setTopic(userTopic)
                    .setNotification(fcmNotification)
                    .putData("type", "CHAT")
                    .putData("event", "CHAT_MESSAGE")
                    .putData("userId", String.valueOf(recipientUserId))
                    .putData("senderUsername", displaySender)
                    .putData("messageType", normalizedType)
                    .putData("content", body);

            if (senderId != null) {
                builder.putData("senderId", String.valueOf(senderId));
            }
            if (conversationId != null && !conversationId.isBlank()) {
                builder.putData("conversationId", conversationId);
            }
            if (messageId != null && !messageId.isBlank()) {
                builder.putData("messageId", messageId);
            }
            if (pictureUrl != null && !pictureUrl.isBlank()) {
                builder.putData("senderProfilePictureUrl", pictureUrl);
            }

            String response = FirebaseMessaging.getInstance().send(builder.build());
            log.info("Chat FCM sent to [{}]: {}", userTopic, response);
        } catch (Exception e) {
            log.error("Failed to send chat FCM to user {}: {}", recipientUserId, e.getMessage(), e);
        }
    }

    private String defaultChatPreview(String messageType) {
        return switch (messageType) {
            case "IMAGE" -> "Sent a photo";
            case "VIDEO" -> "Sent a video";
            case "AUDIO" -> "Sent a voice message";
            case "MATCH_CODE" -> "Sent a match code";
            default -> "Sent you a message";
        };
    }

    private NotificationType resolveChatNotificationType() {
        try {
            return NotificationType.valueOf("CHAT");
        } catch (IllegalArgumentException ignored) {
            return NotificationType.SYSTEM;
        }
    }

    @Override
    @Transactional
    public void sendMatchDisputedAdminNotification(
            Long adminUserId,
            Long fixtureId,
            String leagueName,
            String causeTitle,
            String fullDetails
    ) {
        if (adminUserId == null) {
            log.warn("Skipping disputed admin notification for fixture {} — adminUserId is null", fixtureId);
            return;
        }

        boolean isAuto = causeTitle != null && causeTitle.toUpperCase().startsWith("AUTO_RESOLVED");
        String prefix = isAuto ? "Auto-Resolved Dispute" : "Match Disputed";
        String title = String.format("%s: %s (Fixture #%d) — %s",
                prefix,
                leagueName != null ? leagueName : "League",
                fixtureId != null ? fixtureId : 0L,
                causeTitle != null ? causeTitle : "DISPUTED");

        if (title.length() > 240) {
            title = title.substring(0, 237) + "...";
        }

        Notification notification = new Notification(
                adminUserId,
                title,
                fullDetails != null ? fullDetails : causeTitle,
                NotificationType.LEAGUE
        );
        notificationRepository.save(notification);

        String pushBody = truncateForFcm(fullDetails == null ? title : fullDetails, 220);

        try {
            Message fcmMessage = Message.builder()
                    .setTopic("user_" + adminUserId)
                    .setNotification(com.google.firebase.messaging.Notification.builder()
                            .setTitle(title)
                            .setBody(pushBody)
                            .build())
                    .putData("type", "MATCH_DISPUTED")
                    .putData("fixtureId", String.valueOf(fixtureId))
                    .putData("cause", causeTitle != null ? causeTitle : "DISPUTED")
                    .build();
            FirebaseMessaging.getInstance().send(fcmMessage);
        } catch (Exception e) {
            log.error("Failed to send FCM dispute push to admin {}: {}", adminUserId, e.getMessage());
        }
    }

    @Override
    @Transactional
    public void sendLeagueCompletedAdminNotification(
            Long adminUserId,
            Long leagueId,
            String leagueName,
            String awardTypeLabel,
            String winnersBreakdown
    ) {
        String title = "🏁 League Completed: " + leagueName;
        String fullMessage = String.format(
                "League '%s' (%s) has finished and is ready in Pending Payouts.\n\n%s",
                leagueName,
                awardTypeLabel,
                winnersBreakdown
        );

        Notification notification = new Notification(adminUserId, title, fullMessage, NotificationType.LEAGUE);
        notificationRepository.save(notification);

        String pushBody = truncateForFcm(fullMessage, 220);

        try {
            String userTopic = "user_" + adminUserId;

            com.google.firebase.messaging.Notification fcmNotification =
                    com.google.firebase.messaging.Notification.builder()
                            .setTitle(title)
                            .setBody(pushBody)
                            .build();

            Message fcmMessage = Message.builder()
                    .setTopic(userTopic)
                    .setNotification(fcmNotification)
                    .putData("type", NotificationType.LEAGUE.name())
                    .putData("event", "LEAGUE_COMPLETED")
                    .putData("leagueId", String.valueOf(leagueId))
                    .putData("userId", String.valueOf(adminUserId))
                    .build();

            String response = FirebaseMessaging.getInstance().send(fcmMessage);
            log.info("Admin league completion FCM sent to [{}]: {}", userTopic, response);
        } catch (Exception e) {
            log.error("Failed to send Admin league completion FCM: {}", e.getMessage(), e);
        }
    }

    @Override
    @Transactional
    public void sendLeagueInviteNotification(
            Long inviteeUserId,
            Long inviterUserId,
            Long inviteId,
            Long leagueId,
            String title,
            String message
    ) {
        Notification notification = new Notification(
                inviteeUserId,
                title,
                message,
                NotificationType.LEAGUE
        );
        notification.setSenderId(inviterUserId);
        notificationRepository.save(notification);

        UserProfile inviterProfile = (inviterUserId != null)
                ? userProfileRepository.findByUserId(inviterUserId).orElse(null)
                : null;
        String pictureUrl = inviterProfile != null ? inviterProfile.getProfilePictureUrl() : null;

        try {
            String userTopic = "user_" + inviteeUserId;

            com.google.firebase.messaging.Notification fcmNotification =
                    com.google.firebase.messaging.Notification.builder()
                            .setTitle(title)
                            .setBody(truncateForFcm(message, 220))
                            .build();

            Message.Builder messageBuilder = Message.builder()
                    .setTopic(userTopic)
                    .setNotification(fcmNotification)
                    .putData("type", NotificationType.LEAGUE.name())
                    .putData("event", "LEAGUE_INVITE")
                    .putData("inviteId", String.valueOf(inviteId))
                    .putData("leagueId", String.valueOf(leagueId))
                    .putData("userId", String.valueOf(inviteeUserId));

            if (inviterUserId != null) {
                messageBuilder.putData("senderId", String.valueOf(inviterUserId));
            }
            if (pictureUrl != null && !pictureUrl.isBlank()) {
                messageBuilder.putData("senderProfilePictureUrl", pictureUrl);
            }

            String response = FirebaseMessaging.getInstance().send(messageBuilder.build());
            log.info("League invite FCM sent to [{}]: {}", userTopic, response);
        } catch (Exception e) {
            log.error("Failed to send League invite FCM: {}", e.getMessage(), e);
        }
    }

    @Override
    @Transactional
    public void sendApprovalNotification(Long userId, String username, String leagueName, BigDecimal amount, boolean isCreation) {
        String actionType = isCreation ? "created" : "joined";
        String title = isCreation ? "🎉 League Creation Approved!" : "🎉 League Entry Verified!";

        String message = String.format(
                "Congratulations %s! Your M-Pesa payment of KES %s for %s the league '%s' has been verified by Admin. Get your squad ready!",
                username, amount, actionType, leagueName
        );

        Notification notification = new Notification(userId, title, message, NotificationType.LEAGUE);
        notificationRepository.save(notification);

        sendFcmPushToUserTopic(userId, title, message, NotificationType.LEAGUE.name(), null);
    }

    @Override
    @Transactional
    public void sendRejectionNotification(Long userId, String username, String leagueName, BigDecimal amount, boolean isCreation) {
        String actionType = isCreation ? "creation" : "entry";
        String title = "⚠️ Request Unsuccessful";

        String message = String.format(
                "Hello %s, we could not verify your M-Pesa transaction of KES %s for the '%s' request for league '%s'. If you believe this is an error, please contact ePlace support.",
                username, amount, actionType, leagueName
        );

        Notification notification = new Notification(userId, title, message, NotificationType.LEAGUE);
        notificationRepository.save(notification);

        sendFcmPushToUserTopic(userId, title, message, NotificationType.LEAGUE.name(), null);
    }

    @Override
    @Transactional
    public void sendFriendRequestNotification(Long userId, Long senderId, String title, String message) {
        Notification notification = new Notification(userId, title, message, NotificationType.FRIEND_REQUEST);
        notification.setSenderId(senderId);
        notificationRepository.save(notification);

        UserProfile senderProfile = (senderId != null)
                ? userProfileRepository.findByUserId(senderId).orElse(null)
                : null;
        String pictureUrl = senderProfile != null ? senderProfile.getProfilePictureUrl() : null;

        sendFcmPushToUserTopic(userId, title, message, NotificationType.FRIEND_REQUEST.name(), pictureUrl);
    }

    private void sendFcmPushToUserTopic(Long userId, String title, String body, String type, String profilePictureUrl) {
        try {
            String userTopic = "user_" + userId;

            com.google.firebase.messaging.Notification fcmNotification =
                    com.google.firebase.messaging.Notification.builder()
                            .setTitle(title)
                            .setBody(truncateForFcm(body, 220))
                            .build();

            Message.Builder messageBuilder = Message.builder()
                    .setTopic(userTopic)
                    .setNotification(fcmNotification)
                    .putData("type", type)
                    .putData("userId", String.valueOf(userId));

            if (profilePictureUrl != null && !profilePictureUrl.isBlank()) {
                messageBuilder.putData("senderProfilePictureUrl", profilePictureUrl);
            }

            String response = FirebaseMessaging.getInstance().send(messageBuilder.build());
            log.info("✅ FCM Push Notification sent successfully to topic [{}]: {}", userTopic, response);

        } catch (Exception e) {
            log.error("❌ Failed to send FCM Push Notification: {}", e.getMessage(), e);
        }
    }

    private String truncateForFcm(String raw, int maxLen) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.length() <= maxLen) return trimmed;
        return trimmed.substring(0, Math.max(0, maxLen - 3)) + "...";
    }

    @Override
    @Transactional(readOnly = true)
    public List<NotificationResponse> getUserNotifications(Long userId) {
        return notificationRepository.findByUserIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public void markAsRead(Long notificationId) {
        Notification notification = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new RuntimeException("Notification not found with ID: " + notificationId));
        notification.setRead(true);
        notificationRepository.save(notification);
    }

    @Override
    @Transactional
    public void sendLeagueFullHostNotification(
            Long hostUserId,
            String hostUsername,
            String leagueName,
            int totalTeams,
            int totalRounds
    ) {
        String title = "🏆 League Full — Kickoff Live!";
        String message = String.format(
                "Hey %s, '%s' has reached %d/%d teams! Double round-robin fixtures (%d rounds) are generated and Round 1 (6-hour window) is now live.",
                hostUsername, leagueName, totalTeams, totalTeams, totalRounds
        );

        Notification notification = new Notification(hostUserId, title, message, NotificationType.LEAGUE);
        notificationRepository.save(notification);

        sendFcmPushToUserTopic(hostUserId, title, message, NotificationType.LEAGUE.name(), null);
    }

    @Override
    @Transactional
    public void sendLeagueStartedParticipantNotification(
            Long participantUserId,
            String leagueName,
            int totalTeams,
            int totalRounds
    ) {
        String title = "⚽ League Started — Check Your Fixture!";
        String message = String.format(
                "'%s' is now full (%d/%d teams) and officially underway across %d rounds! Round 1 is open for 6 hours—check your fixtures and get ready.",
                leagueName, totalTeams, totalTeams, totalRounds
        );

        Notification notification = new Notification(participantUserId, title, message, NotificationType.LEAGUE);
        notificationRepository.save(notification);

        sendFcmPushToUserTopic(participantUserId, title, message, NotificationType.LEAGUE.name(), null);
    }

    @Override
    @Transactional
    public void sendRoundReshuffledNotification(
            Long userId,
            String leagueName,
            int roundNumber,
            boolean wasReshuffled
    ) {
        String title = wasReshuffled
                ? "🔄 Round " + roundNumber + " Reshuffled"
                : "⏱️ Round " + roundNumber + " Now Live";

        String message = wasReshuffled
                ? String.format(
                "The 6-hour window for '%s' closed and unplayed fixtures were reshuffled into Round %d so the league stays moving. Check your updated matchup!",
                leagueName, roundNumber
        )
                : String.format(
                "Round %d of '%s' is now open for 6 hours. Play your match and upload your OCR result before the timer runs out.",
                roundNumber, leagueName
        );

        Notification notification = new Notification(userId, title, message, NotificationType.LEAGUE);
        notificationRepository.save(notification);

        sendFcmPushToUserTopic(userId, title, message, NotificationType.LEAGUE.name(), null);
    }

    @Override
    @Transactional(readOnly = true)
    public long getUnreadCount(Long userId) {
        return notificationRepository.countByUserIdAndIsReadFalse(userId);
    }

    private NotificationResponse mapToResponse(Notification n) {
        String pictureUrl = null;

        if (n.getSenderId() != null) {
            UserProfile senderProfile = userProfileRepository.findByUserId(n.getSenderId()).orElse(null);
            pictureUrl = senderProfile != null ? senderProfile.getProfilePictureUrl() : null;
        }

        return new NotificationResponse(
                n.getId(),
                n.getUserId(),
                n.getSenderId(),
                n.getTitle(),
                n.getMessage(),
                n.getType(),
                n.isRead(),
                pictureUrl,
                n.getCreatedAt()
        );
    }
}