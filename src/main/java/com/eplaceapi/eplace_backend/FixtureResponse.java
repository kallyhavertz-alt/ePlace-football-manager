package com.eplaceapi.eplace_backend;

import java.time.LocalDateTime;

public record FixtureResponse(
        Long id,
        Long leagueId,
        Integer roundNumber,
        Integer leg,
        Long homeTeamId,
        String homeTeamName,
        String homeTeamLogo,
        Long awayTeamId,
        String awayTeamName,
        String awayTeamLogo,
        Integer homeScore,
        Integer awayScore,
        String status,
        boolean reshuffled,
        LocalDateTime roundDeadline,
        LocalDateTime completedAt,
        boolean homeSubmittedOcr,
        boolean awaySubmittedOcr,
        boolean hadDispute,
        String disputeStatus
) {
    public FixtureResponse(
            Long id,
            Long leagueId,
            int roundNumber,
            int leg,
            Long homeTeamId,
            String homeTeamName,
            String homeTeamLogo,
            Long awayTeamId,
            String awayTeamName,
            String awayTeamLogo,
            Integer homeScore,
            Integer awayScore,
            String status,
            boolean reshuffled,
            java.time.LocalDateTime roundDeadline,
            java.time.LocalDateTime completedAt,
            boolean homeOcrSubmitted,
            boolean awayOcrSubmitted
    ) {
        this(
                id, leagueId, roundNumber, leg,
                homeTeamId, homeTeamName, homeTeamLogo,
                awayTeamId, awayTeamName, awayTeamLogo,
                homeScore, awayScore, status, reshuffled,
                roundDeadline, completedAt,
                homeOcrSubmitted, awayOcrSubmitted,
                false, null
        );
    }
}
