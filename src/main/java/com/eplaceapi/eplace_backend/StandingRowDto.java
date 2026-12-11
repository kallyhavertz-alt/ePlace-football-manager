package com.eplaceapi.eplace_backend;

public record StandingRowDto(
        int position,
        Long participantId,
        Long userId,
        String logoUrl,
        String teamName,
        int mp,
        int w,
        int d,
        int l,
        int gf,
        int ga,
        int gd,
        int points,
        String form )
{}
