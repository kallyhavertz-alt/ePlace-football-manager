package com.eplaceapi.eplace_backend;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "match_sessions")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MatchSession {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "fixture_id", nullable = false, unique = true)
    private Long fixtureId;

    @Column(name = "league_id", nullable = false)
    private Long leagueId;

    @Column(name = "home_user_id", nullable = false)
    private Long homeUserId;

    @Column(name = "away_user_id", nullable = false)
    private Long awayUserId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private MatchSessionStatus status = MatchSessionStatus.IDLE;


    @Column(name = "initiator_user_id")
    private Long initiatorUserId;

    @Column(name = "ready_started_at")
    private LocalDateTime readyStartedAt;


    @Column(name = "join_deadline")
    private LocalDateTime joinDeadline;

    @Column(name = "opponent_joined_at")
    private LocalDateTime opponentJoinedAt;


    @Column(name = "match_deadline")
    private LocalDateTime matchDeadline;

      @Column(name = "room_chat_channel_id")
    private String roomChatChannelId;

     @Column(name = "first_uploader_user_id")
    private Long firstUploaderUserId;

    @Column(name = "first_upload_at")
    private LocalDateTime firstUploadAt;

    @Column(name = "opponent_upload_deadline")
    private LocalDateTime opponentUploadDeadline;

     @Column(name = "first_home_score")
    private Integer firstHomeScore;

    @Column(name = "first_away_score")
    private Integer firstAwayScore;

    @Column(name = "second_uploader_user_id")
    private Long secondUploaderUserId;

    @Column(name = "second_home_score")
    private Integer secondHomeScore;

    @Column(name = "second_away_score")
    private Integer secondAwayScore;

    @Column(name = "forfeited_by_user_id")
    private Long forfeitedByUserId;

    @Column(name = "dispute_reason", length = 500)
    private String disputeReason;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    protected void touch() {
        this.updatedAt = LocalDateTime.now();
    }
}