package com.eplaceapi.eplace_backend;

import java.util.List;

public record GamingPrerequisitesResponse(
        String title,
        int joinWindowMinutes,
        int matchWindowMinutes,
        int opponentUploadWindowMinutes,
        int forfeitPenaltyGoals,
        List<String> rules
) {}
