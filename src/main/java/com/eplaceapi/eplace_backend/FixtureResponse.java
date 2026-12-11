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
        boolean awaySubmittedOcr
) {}
