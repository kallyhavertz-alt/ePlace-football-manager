package com.eplaceapi.eplace_backend;

import com.fasterxml.jackson.annotation.JsonIgnore;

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
        String form
) {
    @JsonIgnore
    public int rank() {
        return position;
    }

    @JsonIgnore
    public int matchesPlayed() {
        return mp;
    }

    @JsonIgnore
    public int won() {
        return w;
    }

    @JsonIgnore
    public int drawn() {
        return d;
    }

    @JsonIgnore
    public int lost() {
        return l;
    }

    @JsonIgnore
    public int goalsFor() {
        return gf;
    }

    @JsonIgnore
    public int goalsAgainst() {
        return ga;
    }

    @JsonIgnore
    public int goalDifference() {
        return gd;
    }
}