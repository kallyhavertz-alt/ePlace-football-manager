package com.eplaceapi.eplace_backend;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PlayerAnalyticsResponseDTO {
    private Long userId;
    private Integer createdLeagues;
    private Integer maxCreatedLeagues;
    private Integer ratingPercentage;
    private Integer ratingTier;
    private String ratingTierLetter;
    private Integer overallFixtureCompletionPercentage;
    private Integer leaguesPlayed;
    private Integer leaguesWon;
    private Integer leaguesNeverWon;


    private Integer totalMatchesPlayed;
    private Integer totalMatchWins;
    private Integer totalMatchDraws;
    private Integer totalMatchLosses;
    private Double matchWinPossibilityPercentage;
    private Double leagueWinRatePercentage;

    private List<Integer> recentPerformances;
    private List<PlayerBadgeDTO> badges;
    private Integer badgeCount;
    private List<LeagueHistoryItemDTO> leagueHistory;


    private boolean fairPlayRatingPending;
    private String fairPlayNote;
}