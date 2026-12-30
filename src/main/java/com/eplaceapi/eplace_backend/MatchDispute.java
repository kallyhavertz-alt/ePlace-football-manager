package com.eplaceapi.eplace_backend;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "match_disputes")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MatchDispute {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private Long fixtureId;

    @Column(name = "home_result_dots", length = 255)
    private String homeResultDots;

    @Column(name = "away_result_dots", length = 255)
    private String awayResultDots;

    @Column(name = "second_penalized_user_id")
    private Long secondPenalizedUserId;

    @Column(name = "second_penalized_username", length = 255)
    private String secondPenalizedUsername;

    @Builder.Default
    @Column(name = "admin_confirmed_disputer", nullable = false)
    private boolean adminConfirmedDisputer = false;

    private Long leagueId;
    private String leagueName;
    private Integer roundNumber;
    private LocalDateTime matchStartedAt;
    private String matchName;
    private LocalDateTime playedAt;

    private Long homeUserId;
    private String homeUsername;
    private Long awayUserId;
    private String awayUsername;

    private Long firstUploaderUserId;
    private String firstUploaderUsername;
    private LocalDateTime firstUploadedAt;


    private String homeFilename;
    private String homeExtension;
    private String homeDimensions;
    private String homeOcrScore;
    private String homeFailureCode;
    @Column(columnDefinition = "TEXT")
    private String homeFailureReason;
    private String homeWarningFlags;
    @Column(columnDefinition = "TEXT")
    private String homeTsvExtract;
    private LocalDateTime homeUploadedAt;
    private String homeExtractedTeams;


    private String awayFilename;
    private String awayExtension;
    private String awayDimensions;
    private String awayOcrScore;
    private String awayFailureCode;
    @Column(columnDefinition = "TEXT")
    private String awayFailureReason;
    private String awayWarningFlags;
    @Column(columnDefinition = "TEXT")
    private String awayTsvExtract;
    private LocalDateTime awayUploadedAt;
    private String awayExtractedTeams;


    private String disputeCauseCode;
    @Column(columnDefinition = "TEXT")
    private String disputeSummary;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private DisputeStatus status = DisputeStatus.PENDING;

    private Integer resolvedHomeScore;
    private Integer resolvedAwayScore;
    @Column(columnDefinition = "TEXT")
    private String resolutionNote;
    private LocalDateTime resolvedAt;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Builder.Default
    private boolean autoResolved = false;
    private Long penalizedUserId;
    private String penalizedUsername;
    private Integer penaltyPercent;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
    }



    public enum DisputeStatus {
        CAPTURING,
        PENDING,
        AUTO_RESOLVED,
        RESOLVED,
        WAITING_RESHUFFLE,
        COMPLETED_VERIFIED
    }
}