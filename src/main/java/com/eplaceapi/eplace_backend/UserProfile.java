package com.eplaceapi.eplace_backend;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "user_profiles")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserProfile {

    @Id
    private Long userId;

    @OneToOne(fetch = FetchType.LAZY)
    @MapsId
    @JoinColumn(name = "user_id")
    private User user;

    private String bio;
    private String location;

    @Column(name = "profile_picture_url")
    private String profilePictureUrl;

    @Column(name = "rating_percentage", nullable = false)
    @Builder.Default
    private Integer ratingPercentage = 50;

    @Builder.Default
    private Integer efootballStrength = 3000;

    @Builder.Default
    private Integer createdLeaguesLimit = 50;

    @Builder.Default
    private Integer createdLeaguesCount = 0;

    @Builder.Default
    private Integer leaguesPlayed = 0;

    @Builder.Default
    private Integer leaguesWon = 0;

    @PrePersist
    protected void onCreate() {
        if (this.ratingPercentage == null) {
            this.ratingPercentage = 50;
        }
        if (this.efootballStrength == null) {
            this.efootballStrength = 3000;
        }
        if (this.createdLeaguesLimit == null) {
            this.createdLeaguesLimit = 50;
        }
        if (this.createdLeaguesCount == null) {
            this.createdLeaguesCount = 0;
        }
        if (this.leaguesPlayed == null) {
            this.leaguesPlayed = 0;
        }
        if (this.leaguesWon == null) {
            this.leaguesWon = 0;
        }
    }
}