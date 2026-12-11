package com.eplaceapi.eplace_backend;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.*;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "fixtures",
        indexes = {
                @Index(name = "idx_fixtures_league_round", columnList = "league_id, round_number"),
                @Index(name = "idx_fixtures_league_status", columnList = "league_id, status"),
                @Index(name = "idx_fixtures_deadline", columnList = "status, round_deadline")
        }
)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Fixture {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "league_id", nullable = false)
    private Long leagueId;

    @Column(name = "round_number", nullable = false)
    private Integer roundNumber;


    @Column(name = "leg", nullable = false)
    private Integer leg;


    @Column(name = "home_team_id", nullable = false)
    private Long homeTeamId;


    @Column(name = "away_team_id", nullable = false)
    private Long awayTeamId;


    @Column(name = "home_score")
    private Integer homeScore;

    @Column(name = "away_score")
    private Integer awayScore;


    @Column(name = "home_ocr_home_score")
    private Integer homeOcrHomeScore;

    @Column(name = "home_ocr_away_score")
    private Integer homeOcrAwayScore;

    @Column(name = "home_ocr_submitted_at")
    private LocalDateTime homeOcrSubmittedAt;

    @Column(name = "away_ocr_home_score")
    private Integer awayOcrHomeScore;

    @Column(name = "away_ocr_away_score")
    private Integer awayOcrAwayScore;

    @Column(name = "away_ocr_submitted_at")
    private LocalDateTime awayOcrSubmittedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    @Builder.Default
    private MatchStatus status = MatchStatus.PENDING;

    @Column(name = "timer_started_at")
    private LocalDateTime timerStartedAt;

    @Column(name = "round_deadline")
    private LocalDateTime roundDeadline;

    @Column(name = "completed_at")
    private LocalDateTime completedAt;

    @Column(name = "reshuffled", nullable = false)
    @Builder.Default
    private boolean reshuffled = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = LocalDateTime.now();
        }
        if (this.status == null) {
            this.status = MatchStatus.PENDING;
        }
    }


    public boolean hasBothOcrSubmissions() {
        return homeOcrHomeScore != null && homeOcrAwayScore != null
                && awayOcrHomeScore != null && awayOcrAwayScore != null;
    }


    public boolean doOcrScoresMatch() {
        return hasBothOcrSubmissions()
                && homeOcrHomeScore.equals(awayOcrHomeScore)
                && homeOcrAwayScore.equals(awayOcrAwayScore);
    }
}