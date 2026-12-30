package com.eplaceapi.eplace_backend;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class RatingServiceImpl implements RatingService {

    private final UserProfileRepository userProfileRepository;
    private final UserRepository userRepository;
    private final RatingLedgerRepository ratingLedgerRepository;
    private final FixtureRepository fixtureRepository;
    private final LeagueParticipantRepository participantRepository;

    @Override
    public String toTierLetter(int rating) {
        int clamped = clamp(rating);
        if (clamped >= 91) return "A";
        if (clamped >= 76) return "B";
        if (clamped >= 60) return "C";
        if (clamped >= 45) return "D";
        return "E";
    }

    @Override
    public boolean isAboveFloor(int rating) {
        return clamp(rating) >= MIN_PARTICIPATION_RATING;
    }

    @Override
    @Transactional(readOnly = true)
    public void validateCanCreateLeague(Long userId) {
        int current = getOrInitRating(userId);
        if (current < MIN_PARTICIPATION_RATING) {
            throw new IllegalStateException(
                    "Your rating (" + current + "% - " + toTierLetter(current)
                            + ") is below the 25% minimum required to create a league."
            );
        }
    }

    @Override
    @Transactional(readOnly = true)
    public void validateCanJoinLeague(Long userId, League league) {
        int current = getOrInitRating(userId);
        if (current < MIN_PARTICIPATION_RATING) {
            throw new IllegalStateException(
                    "Your rating (" + current + "% - " + toTierLetter(current)
                            + ") is below 25%. Boost your rating to participate in leagues."
            );
        }
        // Optional creator-defined minimum rating on the league
        Integer leagueMin = league.getMinimumRating();
        if (leagueMin != null && current < leagueMin) {
            throw new IllegalStateException(
                    "This league requires a minimum rating of " + leagueMin
                            + "% (" + toTierLetter(leagueMin) + "). Your current rating is "
                            + current + "% (" + toTierLetter(current) + ")."
            );
        }
    }

    @Override
    @Transactional(readOnly = true)
    public void ensureActiveParticipantAllowedToPlay(Long userId, Long leagueId) {
        if (!participantRepository.existsByLeagueIdAndUserId(leagueId, userId)) {
            throw new SecurityException("User is not a participant in league " + leagueId);
        }
        int current = getOrInitRating(userId);
        if (current < MIN_PARTICIPATION_RATING) {
            throw new IllegalStateException(
                    "Your rating dropped below 25% (" + current + "%). Boost your rating to continue or leave the league without a refund."
            );
        }
    }

    @Override
    @Transactional(noRollbackFor = DataIntegrityViolationException.class)
    public void applyRatingChange(Long userId, int deltaPercent, String reason, String eventKey) {
        String effectiveKey = (eventKey != null && !eventKey.isBlank())
                ? eventKey
                : userId + ":" + reason + ":" + System.nanoTime();

        if (ratingLedgerRepository.existsByEventKey(effectiveKey)) {
            return;
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        UserProfile profile = userProfileRepository.findByUserId(userId)
                .orElseGet(() -> userProfileRepository.save(
                        UserProfile.builder()
                                .user(user)
                                .ratingPercentage(INITIAL_RATING)
                                .build()
                ));

        int prev = profile.getRatingPercentage() != null ? profile.getRatingPercentage() : INITIAL_RATING;
        int next = clamp(prev + deltaPercent);

        profile.setRatingPercentage(next);
        userProfileRepository.save(profile);

        try {
            ratingLedgerRepository.saveAndFlush(
                    RatingLedgerEntry.builder()
                            .userId(userId)
                            .deltaPercent(deltaPercent)
                            .previousRating(prev)
                            .newRating(next)
                            .reason(reason)
                            .eventKey(effectiveKey)
                            .build()
            );
        } catch (DataIntegrityViolationException ex) {

        }
    }

    @Override
    @Transactional(noRollbackFor = DataIntegrityViolationException.class)
    public void setRatingToZero(Long userId, String reason, String eventKey) {
        String effectiveKey = (eventKey != null && !eventKey.isBlank())
                ? eventKey
                : userId + ":ZERO_RATING:" + System.nanoTime();

        if (ratingLedgerRepository.existsByEventKey(effectiveKey)) {
            return;
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        UserProfile profile = userProfileRepository.findByUserId(userId)
                .orElseGet(() -> userProfileRepository.save(
                        UserProfile.builder()
                                .user(user)
                                .ratingPercentage(INITIAL_RATING)
                                .build()
                ));

        int prev = profile.getRatingPercentage() != null ? profile.getRatingPercentage() : INITIAL_RATING;
        int delta = -prev;

        profile.setRatingPercentage(0);
        userProfileRepository.save(profile);

        try {
            ratingLedgerRepository.saveAndFlush(
                    RatingLedgerEntry.builder()
                            .userId(userId)
                            .deltaPercent(delta)
                            .previousRating(prev)
                            .newRating(0)
                            .reason(reason)
                            .eventKey(effectiveKey)
                            .build()
            );
        } catch (DataIntegrityViolationException ex) {
            // Concurrent duplicate eventKey; safe to ignore
        }
    }

    @Override
    @Transactional(readOnly = true)
    public CompletionMetrics getSingleLeagueCompletion(Long userId, Long leagueId) {
        List<Fixture> leagueFixtures = fixtureRepository.findByLeagueIdOrderByRoundNumberAscIdAsc(leagueId);
        int total = 0;
        int completed = 0;

        for (Fixture f : leagueFixtures) {
            boolean involved = userId.equals(f.getHomeTeamId()) || userId.equals(f.getAwayTeamId());
            if (!involved) continue;
            total++;
            if (f.getStatus() == MatchStatus.COMPLETED) {
                completed++;
            }
        }

        double pct = total > 0 ? Math.round(((double) completed / total) * 1000.0) / 10.0 : 0.0;
        return new CompletionMetrics(completed, total, pct);
    }

    @Override
    @Transactional(readOnly = true)
    public CompletionMetrics getOverallCompletion(Long userId) {
        List<LeagueParticipant> participations = participantRepository.findByUserIdOrderByJoinedAtDesc(userId);
        int total = 0;
        int completed = 0;

        for (LeagueParticipant p : participations) {
            CompletionMetrics m = getSingleLeagueCompletion(userId, p.getLeagueId());
            total += m.totalFixtures();
            completed += m.completedFixtures();
        }

        double pct = total > 0 ? Math.round(((double) completed / total) * 1000.0) / 10.0 : 0.0;
        return new CompletionMetrics(completed, total, pct);
    }

    @Override
    @Transactional(readOnly = true)
    public RatingSummary getRatingSummary(Long userId) {
        int current = getOrInitRating(userId);
        List<RatingLedgerEntry> history = ratingLedgerRepository.findTop20ByUserIdOrderByCreatedAtDesc(userId);
        return new RatingSummary(
                current,
                toTierLetter(current),
                current >= MIN_PARTICIPATION_RATING,
                current < MIN_PARTICIPATION_RATING,
                getOverallCompletion(userId),
                history
        );
    }

    // --- Later features (scaffolded for future activation) ---

    @Override
    @Transactional
    public void applyFriendInviteReward(Long inviterUserId, Long invitedUserId) {
        applyRatingChange(
                inviterUserId,
                FRIEND_INVITE_BONUS,
                "FRIEND_INVITE_REWARD",
                "FRIEND_INVITE:" + inviterUserId + ":" + invitedUserId
        );
    }

    @Override
    @Transactional
    public void applyRewardedAdBoost(Long userId, int boostPercent, String adVerificationId) {
        if (!REWARDED_AD_TIERS.contains(boostPercent)) {
            throw new IllegalArgumentException("Unsupported ad boost tier: " + boostPercent);
        }
        applyRatingChange(
                userId,
                boostPercent,
                "REWARDED_AD_BOOST",
                "AD_BOOST:" + adVerificationId
        );
    }

    @Override
    @Transactional
    public void applyPurchasedRatingBoost(Long userId, int boostPercent, String paymentReference) {
        if (boostPercent <= 0) {
            throw new IllegalArgumentException("Rating boost must be positive.");
        }
        applyRatingChange(
                userId,
                boostPercent,
                "PURCHASED_RATING_BOOST",
                "PURCHASE_BOOST:" + paymentReference
        );
    }

    private int getOrInitRating(Long userId) {
        return userProfileRepository.findByUserId(userId)
                .map(p -> p.getRatingPercentage() != null ? p.getRatingPercentage() : INITIAL_RATING)
                .orElse(INITIAL_RATING);
    }

    private int clamp(int value) {
        return Math.max(0, Math.min(100, value));
    }
}