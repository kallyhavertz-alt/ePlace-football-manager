package com.eplaceapi.eplace_backend;

import java.time.LocalDateTime;
import java.util.List;

public record MatchSessionResponse(
        Long fixtureId,
        Long leagueId,
        boolean canSeeToMatchButton,
        MatchSessionStatus status,
        Long initiatorUserId,
        LocalDateTime joinDeadline,
        LocalDateTime matchDeadline,
        LocalDateTime opponentUploadDeadline,
        String roomChatChannelId,
        Integer firstHomeScore,
        Integer firstAwayScore,
        Integer secondHomeScore,
        Integer secondAwayScore,
        Long forfeitedByUserId,
        String disputeReason,
        List<String> availableActions
) {}
