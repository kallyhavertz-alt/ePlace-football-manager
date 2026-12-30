package com.eplaceapi.eplace_backend;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

@Entity
@Table(name = "league_payout_winners")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LeaguePayoutWinner {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "payout_id", nullable = false)
    private LeaguePayout payout;

    @Column(name = "rank", nullable = false)
    private Integer rank;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "username", nullable = false)
    private String username;

    @Column(name = "team_name", nullable = false)
    private String teamName;

    @Column(name = "email")
    private String email;

    @Column(name = "phone_number", length = 100)
    private String phoneNumber;

    @Column(name = "gross_award_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal grossAwardAmount;

    @Column(name = "expected_payout_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal expectedPayoutAmount;

    @Column(name = "matches_played", nullable = false)
    private Integer matchesPlayed;

    @Column(name = "won", nullable = false)
    private Integer won;

    @Column(name = "drawn", nullable = false)
    private Integer drawn;

    @Column(name = "lost", nullable = false)
    private Integer lost;

    @Column(name = "points", nullable = false)
    private Integer points;

    @Column(name = "goals_for", nullable = false)
    private Integer goalsFor;

    @Column(name = "goals_against", nullable = false)
    private Integer goalsAgainst;

    @Column(name = "goal_difference", nullable = false)
    private Integer goalDifference;

    @Column(name = "disputed_matches", nullable = false)
    private Integer disputedMatches;

    @Column(name = "successful_matches", nullable = false)
    private Integer successfulMatches;

    @Builder.Default
    @Column(name = "was_penalized_in_league", nullable = false)
    private boolean wasPenalizedInLeague = false;
}
