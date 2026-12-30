package com.eplaceapi.eplace_backend;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "rating_ledger",
        indexes = {
                @Index(name = "idx_rating_ledger_user", columnList = "user_id, created_at"),
                @Index(name = "idx_rating_ledger_event_key", columnList = "event_key", unique = true)
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RatingLedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "delta_percent", nullable = false)
    private int deltaPercent;

    @Column(name = "previous_rating", nullable = false)
    private int previousRating;

    @Column(name = "new_rating", nullable = false)
    private int newRating;

    @Column(name = "reason", nullable = false, length = 100)
    private String reason;

    @Column(name = "event_key", nullable = false, unique = true, length = 160)
    private String eventKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = LocalDateTime.now();
        }
    }
}