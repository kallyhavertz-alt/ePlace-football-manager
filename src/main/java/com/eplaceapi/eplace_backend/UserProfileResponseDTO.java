package com.eplaceapi.eplace_backend;

import lombok.*;

import java.util.List;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class UserProfileResponseDTO {
    private Long userId;
    private String username;
    private String email;
    private Integer badgeCount;
    private List<PlayerBadgeDTO> badges;
    private List<LeagueHistoryItemDTO> leagueHistory;
    private String profilePictureUrl;
    private String bio;
    private String location;
    private boolean isVerified;
    private Integer efootballStrength;
    private Integer friendCount;

    private Integer createdLeaguesLimit;
    private Integer createdLeaguesCount;
    private Integer leaguesPlayed;
    private Integer leaguesWon;
    private Integer leaguesNeverWon;
    private Double winProbabilityPercentage;
    private Double lossProbabilityPercentage;
}