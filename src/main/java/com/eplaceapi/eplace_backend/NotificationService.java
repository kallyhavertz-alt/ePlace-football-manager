
package com.eplaceapi.eplace_backend;

import java.math.BigDecimal;
import java.util.List;

public interface NotificationService {
    void sendApprovalNotification(Long userId, String username, String leagueName, BigDecimal amount, boolean isCreation);
    void sendRejectionNotification(Long userId, String username, String leagueName, BigDecimal amount, boolean isCreation);
    void sendLeagueFullHostNotification(Long hostUserId, String hostUsername, String leagueName, int totalTeams, int totalRounds);
    void sendLeagueCompletedAdminNotification(Long adminUserId, Long leagueId, String leagueName, String awardTypeLabel, String winnersBreakdown);

    void sendLeagueStartedParticipantNotification(Long participantUserId, String leagueName, int totalTeams, int totalRounds);

    void sendRoundReshuffledNotification(Long userId, String leagueName, int roundNumber, boolean wasReshuffled);
    void sendFriendRequestNotification(Long userId, Long senderId, String title, String message);
    List<NotificationResponse> getUserNotifications(Long userId);
    void markAsRead(Long notificationId);
    void sendNotificationToUser(Long userId, String title, String message);
    long getUnreadCount(Long userId);
}