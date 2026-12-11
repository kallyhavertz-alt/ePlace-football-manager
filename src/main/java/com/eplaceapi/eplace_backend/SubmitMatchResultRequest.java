package com.eplaceapi.eplace_backend;

public record SubmitMatchResultRequest(
        Integer homeScore,
        Integer awayScore,
        String historyFileName,
        Integer historyWidth,
        Integer historyHeight,
        String historySha256,
        String fullTimeFileName,
        Integer fullTimeWidth,
        Integer fullTimeHeight,
        String fullTimeSha256
) {}
