package com.eplaceapi.eplace_backend;

import jakarta.validation.constraints.NotEmpty;
import java.util.List;

public record LeagueInviteRequest(
        @NotEmpty(message = "At least one invitee user ID is required")
        List<Long> inviteeUserIds
) {}