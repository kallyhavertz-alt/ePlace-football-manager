package com.eplaceapi.eplace_backend;

public interface EmailService {
    void sendAdminLeagueNotification(String username, String leagueName, String amount, String accountCode);
    void sendAdminJoinNotification(String username, String leagueName, String amount, String accountCode);

    void sendLeagueCompletedParticipantEmail(
            String toEmail,
            String username,
            String leagueName,
            int position,
            int totalParticipants,
            int played,
            int won,
            int drawn,
            int lost,
            int points,
            int goalsFor,
            int goalsAgainst,
            String leagueSummary,
            String winnersList,
            String personalPrizeLine
    );

    void sendWinnerPaymentConfirmationEmail(
            String toEmail,
            String username,
            String leagueName,
            int rank,
            String amountPaid,
            String phoneNumber,
            String paymentReference,
            String customMessage
    );

    void sendLeagueAnnouncementEmail(
            String toEmail,
            String username,
            String leagueName,
            String subject,
            String message
    );
}