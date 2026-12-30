package com.eplaceapi.eplace_backend;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LeagueHistoryItemDTO {
    private Long leagueId;
    private String leagueName;
    private String leagueStatus;
    private Integer positionFinished;
    private Integer leagueCompletedFixtures;
    private Integer leagueTotalFixtures;
    private Double leagueCompletionPercentage;
    private Integer overallCompletedFixtures;
    private Integer overallTotalFixtures;
    private Integer leaguesPlayed;
    private Integer matchesPlayed;
    private Integer won;
    private Integer drawn;
    private Integer lost;
    private Integer points;
}