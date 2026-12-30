package com.eplaceapi.eplace_backend;

import jakarta.validation.constraints.NotNull;

public record ResolveDisputeRequest(
        @NotNull DisputeResolutionAction action,
        Integer homeScore,
        Integer awayScore,
        Long cheaterUserId,
        Boolean zeroCheaterRating,
        String broadcastMessage,
        Boolean broadcastToLeague,
        String resolutionNote
) {
    public enum DisputeResolutionAction {
        AWARD_HOME,
        AWARD_AWAY,
        DRAW,
        WALKOVER_HOME,
        WALKOVER_AWAY,
        WAITING_RESHUFFLE,
        BROADCAST_ONLY
    }
}
