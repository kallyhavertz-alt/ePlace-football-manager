package com.eplaceapi.eplace_backend;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "league_participants",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_league_participant_user", columnNames = {"league_id", "user_id"})
        },
        indexes = {
                @Index(name = "idx_participants_standings", columnList = "league_id, points DESC, goal_difference DESC, goals_for DESC")
        }
)
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LeagueParticipant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "league_id", nullable = false)
    private Long leagueId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "team_name", nullable = false, length = 50)
    private String teamName;

    @Column(name = "logo_url")
    private String logoUrl;

    @Column(name = "matches_played", nullable = false)
    @Builder.Default
    private Integer matchesPlayed = 0;

    @Column(name = "won", nullable = false)
    @Builder.Default
    private Integer won = 0;

    @Column(name = "drawn", nullable = false)
    @Builder.Default
    private Integer drawn = 0;

    @Column(name = "lost", nullable = false)
    @Builder.Default
    private Integer lost = 0;

    @Column(name = "goals_for", nullable = false)
    @Builder.Default
    private Integer goalsFor = 0;

    @Column(name = "goals_against", nullable = false)
    @Builder.Default
    private Integer goalsAgainst = 0;

    @Column(name = "goal_difference", nullable = false)
    @Builder.Default
    private Integer goalDifference = 0;

    @Column(name = "points", nullable = false)
    @Builder.Default
    private Integer points = 0;


    @Column(name = "form", length = 5, nullable = false)
    @Builder.Default
    private String form = "";

    @Column(name = "joined_at", nullable = false, updatable = false)
    private LocalDateTime joinedAt;

    @PrePersist
    protected void onCreate() {
        if (this.joinedAt == null) {
            this.joinedAt = LocalDateTime.now();
        }
        if (this.form == null) {
            this.form = "";
        }
    }

    public void recalculateGoalDifference() {
        this.goalDifference = this.goalsFor - this.goalsAgainst;
    }
}
