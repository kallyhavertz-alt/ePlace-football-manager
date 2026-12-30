package com.eplaceapi.eplace_backend;

import java.math.BigDecimal;
import java.util.List;

public record LeagueInviteResponse(
        Long inviteId,
        Long leagueId,
        String leagueName,
        String creatorUsername,
        String inviterUsername,
        int currentTeams,
        int maxTeams,
        BigDecimal joinAmount,
        String awardDistributionLabel,
        List<PrizeTierBreakdown> prizes,
        int requiredRatingPercentage,
        String requiredTierLetter,
        String status
) {
    public record PrizeTierBreakdown(
            int rank,
            String label,
            BigDecimal netPayoutAmount
    ) {}
}