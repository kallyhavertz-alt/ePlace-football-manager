package com.eplaceapi.eplace_backend;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "league_payouts")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LeaguePayout {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "league_id", nullable = false, unique = true)
    private Long leagueId;

    @Column(name = "league_name", nullable = false)
    private String leagueName;

    @Column(name = "creator_id")
    private Long creatorId;

    @Column(name = "creator_username")
    private String creatorUsername;

    @Column(name = "account_code")
    private String accountCode;

    @Column(name = "participants_count", nullable = false)
    private Integer participantsCount;

    @Column(name = "join_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal joinAmount;

    @Column(name = "award_type", nullable = false, length = 64)
    private String awardType;

    @Column(name = "award_distribution", nullable = false)
    private String awardDistribution;

    @Column(name = "gross_pool", nullable = false, precision = 19, scale = 2)
    private BigDecimal grossPool;

    @Column(name = "net_pool_after_entry_cut", nullable = false, precision = 19, scale = 2)
    private BigDecimal netPoolAfterEntryCut;

    @Column(name = "platform_cut_total", nullable = false, precision = 19, scale = 2)
    private BigDecimal platformCutTotal;

    @Column(name = "total_rounds", nullable = false)
    private Integer totalRounds;

    @Column(name = "total_fixtures", nullable = false)
    private Integer totalFixtures;

    @Column(name = "successful_fixtures", nullable = false)
    private Integer successfulFixtures;

    @Column(name = "disputed_and_solved_fixtures", nullable = false)
    private Integer disputedAndSolvedFixtures;

    @Column(name = "unresolved_disputed_fixtures", nullable = false)
    private Integer unresolvedDisputedFixtures;

    @Column(name = "reshuffled_fixtures", nullable = false)
    private Integer reshuffledFixtures;

    @Column(name = "total_goals_scored", nullable = false)
    private Integer totalGoalsScored;

    @Column(name = "total_disputes_confirmed", nullable = false)
    private Integer totalDisputesConfirmed;

    @Column(name = "total_cheaters_penalized", nullable = false)
    private Integer totalCheatersPenalized;

    @Column(name = "league_started_at")
    private LocalDateTime leagueStartedAt;

    @Column(name = "league_ended_at", nullable = false)
    private LocalDateTime leagueEndedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 40)
    @Builder.Default
    private PayoutStatus status = PayoutStatus.PENDING_PAYMENT;

    @Builder.Default
    @Column(name = "league_marked_ended", nullable = false)
    private boolean leagueMarkedEnded = false;

    @Column(name = "marked_ended_at")
    private LocalDateTime markedEndedAt;

    @Column(name = "payout_confirmed_at")
    private LocalDateTime payoutConfirmedAt;

    @Column(name = "payment_reference")
    private String paymentReference;

    @Column(name = "admin_note", columnDefinition = "TEXT")
    private String adminNote;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Builder.Default
    @OneToMany(mappedBy = "payout", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @OrderBy("rank ASC")
    private List<LeaguePayoutWinner> winners = new ArrayList<>();

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (status == null) status = PayoutStatus.PENDING_PAYMENT;
    }

    public enum PayoutStatus {
        PENDING_PAYMENT,
        PAYMENT_CONFIRMED
    }
}