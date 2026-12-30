package com.eplaceapi.eplace_backend;

import java.util.List;

public interface RatingService {

    int INITIAL_RATING = 50;
    int MIN_PARTICIPATION_RATING = 25;

    // Active rewards
    int CLEAN_FIXTURE_BONUS = 3;
    int LEAGUE_FULL_CREATOR_BONUS = 5;
    int LEAGUE_COMPLETED_BONUS = 8;
    int LEAGUE_WINNER_BONUS = 10;
    int CLEAN_LEAGUE_NO_DISPUTES_BONUS = 3;

    // Active penalties
    int RESHUFFLE_UNPLAYED_PENALTY = -5;
    int MISSED_2MIN_UPLOAD_PENALTY = -15;
    int DISPUTE_FAKE_PROOF_PENALTY = -20;

    // Later implementation
    int FRIEND_INVITE_BONUS = 5;
    List<Integer> REWARDED_AD_TIERS = List.of(5, 10, 20);

    record CompletionMetrics(
            int completedFixtures,
            int totalFixtures,
            double completionPercentage
    ) {}

    record RatingSummary(
            int ratingPercentage,
            String tierLetter,
            boolean canJoinLeagues,
            boolean belowFloorLock,
            CompletionMetrics overallFixtures,
            List<RatingLedgerEntry> recentHistory
    ) {}

    String toTierLetter(int ratingPercentage);

    boolean isAboveFloor(int ratingPercentage);

    void validateCanCreateLeague(Long userId);

    void validateCanJoinLeague(Long userId, League league);

    void ensureActiveParticipantAllowedToPlay(Long userId, Long leagueId);

    void applyRatingChange(Long userId, int deltaPercent, String reason, String eventKey);

    void setRatingToZero(Long userId, String reason, String eventKey);

    CompletionMetrics getSingleLeagueCompletion(Long userId, Long leagueId);

    CompletionMetrics getOverallCompletion(Long userId);

    RatingSummary getRatingSummary(Long userId);

    // Later hooks (scaffolded)
    void applyFriendInviteReward(Long inviterUserId, Long invitedUserId);

    void applyRewardedAdBoost(Long userId, int boostPercent, String adVerificationId);

    void applyPurchasedRatingBoost(Long userId, int boostPercent, String paymentReference);
}
