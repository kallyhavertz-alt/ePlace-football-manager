package com.eplaceapi.eplace_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
public class EmailServiceImpl implements EmailService {

    private final JavaMailSender mailSender;

    @Value("${admin.email.recipient:eplacemanager@gmail.com}")
    private String adminEmail;

    public EmailServiceImpl(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    @Async
    @Override
    public void sendAdminLeagueNotification(String username, String leagueName, String amount, String accountCode) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(adminEmail);
            message.setSubject("🚨 ePlace Alert: New LEAGUE CREATION Request");
            message.setText(String.format(
                    "Hello Admin,\n\n" +
                            "A user is requesting to CREATE a new league and host it on ePlace:\n\n" +
                            "• Host User: %s\n" +
                            "• League Name: %s\n" +
                            "• Account Code (M-Pesa Reference): %s\n" +
                            "• Creation/Stake Fee: KES %s\n\n" +
                            "Action Required:\n" +
                            "Verify M-Pesa receipt for Account Code '%s' (KES %s). Once confirmed, open your Admin Desk to APPROVE or REJECT the league.\n\n" +
                            "ePlace Automated Engine",
                    username, leagueName, accountCode, amount, accountCode, amount
            ));
            mailSender.send(message);
        } catch (Exception e) {
            System.err.println("Failed to send admin league creation email: " + e.getMessage());
        }
    }

    @Async
    @Override
    public void sendAdminJoinNotification(String username, String leagueName, String amount, String accountCode) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(adminEmail);
            message.setSubject("⚽ ePlace Alert: New PLAYER JOIN Request");
            message.setText(String.format(
                    "Hello Admin,\n\n" +
                            "A player is requesting to JOIN an existing league:\n\n" +
                            "• Player User: %s\n" +
                            "• Target League: %s\n" +
                            "• Account Code (M-Pesa Reference): %s\n" +
                            "• Entry Fee Paid: KES %s\n\n" +
                            "Action Required:\n" +
                            "Check your M-Pesa records for Account Code '%s' matching KES %s. Once verified, confirm their slot approval in the Admin Panel.\n\n" +
                            "ePlace Automated Engine",
                    username, leagueName, accountCode, amount, accountCode, amount
            ));
            mailSender.send(message);
        } catch (Exception e) {
            System.err.println("Failed to send admin player join email: " + e.getMessage());
        }
    }

    @Async
    @Override
    public void sendLeagueCompletedParticipantEmail(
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
    ) {
        if (toEmail == null || toEmail.isBlank()) return;
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(toEmail.trim());
            message.setSubject("🏁 League Finished: " + leagueName + " — Final Position #" + position);

            String prizeBlock = (personalPrizeLine != null && !personalPrizeLine.isBlank())
                    ? "\n\nYOUR PRIZE:\n" + personalPrizeLine
                    : "";

            message.setText(String.format(
                    "Hello %s,\n\n" +
                            "The league '%s' has officially ended!\n\n" +
                            "YOUR FINAL STANDING:\n" +
                            "• Position: #%d out of %d\n" +
                            "• Record: %d Played | %d W | %d D | %d L\n" +
                            "• Goals: %d GF | %d GA | %+d GD\n" +
                            "• Points: %d\n\n" +
                            "LEAGUE SUMMARY:\n%s\n\n" +
                            "FINAL WINNER(S):\n%s%s\n\n" +
                            "Thank you for competing on ePlace!\n" +
                            "ePlace Tournament Desk",
                    username,
                    leagueName,
                    position,
                    totalParticipants,
                    played, won, drawn, lost,
                    goalsFor, goalsAgainst, (goalsFor - goalsAgainst),
                    points,
                    leagueSummary,
                    winnersList,
                    prizeBlock
            ));
            mailSender.send(message);
        } catch (Exception e) {
            System.err.println("Failed to send league completed email to " + toEmail + ": " + e.getMessage());
        }
    }

    @Async
    @Override
    public void sendWinnerPaymentConfirmationEmail(
            String toEmail,
            String username,
            String leagueName,
            int rank,
            String amountPaid,
            String phoneNumber,
            String paymentReference,
            String customMessage
    ) {
        if (toEmail == null || toEmail.isBlank()) return;
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(toEmail.trim());
            message.setSubject("💰 Payout Sent: " + leagueName + " (KES " + amountPaid + ")");

            String refLine = (paymentReference != null && !paymentReference.isBlank())
                    ? "• Payment Reference: " + paymentReference + "\n"
                    : "";
            String customBlock = (customMessage != null && !customMessage.isBlank())
                    ? "\n\nMESSAGE FROM ADMIN:\n" + customMessage
                    : "";

            message.setText(String.format(
                    "Congratulations %s!\n\n" +
                            "Admin has confirmed your prize payout for finishing #%d in '%s'.\n\n" +
                            "• Amount Paid: KES %s\n" +
                            "• Sent To Phone: %s\n" +
                            "%s\n" +
                            "Please check your M-Pesa/account and reply or contact ePlace support if you have not received it.%s\n\n" +
                            "ePlace Tournament Desk",
                    username,
                    rank,
                    leagueName,
                    amountPaid,
                    (phoneNumber != null && !phoneNumber.isBlank()) ? phoneNumber : "Registered phone",
                    refLine,
                    customBlock
            ));
            mailSender.send(message);
        } catch (Exception e) {
            System.err.println("Failed to send winner payout email to " + toEmail + ": " + e.getMessage());
        }
    }

    @Async
    @Override
    public void sendLeagueAnnouncementEmail(
            String toEmail,
            String username,
            String leagueName,
            String subject,
            String body
    ) {
        if (toEmail == null || toEmail.isBlank()) return;
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(toEmail.trim());
            message.setSubject(subject != null && !subject.isBlank() ? subject : "Update: " + leagueName);
            message.setText(String.format(
                    "Hello %s,\n\n%s\n\n— ePlace Admin (%s)",
                    username,
                    body,
                    leagueName
            ));
            mailSender.send(message);
        } catch (Exception e) {
            System.err.println("Failed to send league announcement email to " + toEmail + ": " + e.getMessage());
        }
    }
}