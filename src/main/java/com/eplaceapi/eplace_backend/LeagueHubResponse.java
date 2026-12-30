package com.eplaceapi.eplace_backend;

import java.time.LocalDateTime;
import java.util.List;

public record LeagueHubResponse(
        Long leagueId,
        String leagueName,
        String leagueImageUrl,
        String status,
        Integer currentRound,
        Integer totalRounds,
        LocalDateTime currentRoundDeadline,
        Integer currentTeams,
        Integer maxTeams,
        java.math.BigDecimal joinAmount,
        String awardType,
        List<StandingRowDto> standings,
        List<FixtureResponse> fixtures,
        List<FixtureResponse> results
) {}