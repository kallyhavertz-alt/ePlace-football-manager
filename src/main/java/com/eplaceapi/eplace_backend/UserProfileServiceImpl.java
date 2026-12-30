package com.eplaceapi.eplace_backend;

import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class UserProfileServiceImpl implements UserProfileService {

    private final UserProfileRepository userProfileRepository;
    private final LeagueParticipantRepository leagueParticipantRepository;
    private final UserRepository userRepository;
    private final LeagueRepository leagueRepository;
    private final FriendshipRepository friendshipRepository;
    private final RatingService ratingService;
    private final PasswordEncoder passwordEncoder;

    private final String uploadDir = "uploads/profiles/";

    @Override
    @Transactional(readOnly = true)
    public UserProfileResponseDTO getUserProfile(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));

        UserProfile profile = userProfileRepository.findByUserId(userId)
                .orElseGet(() -> createDefaultProfile(user));

        int friendCount = friendshipRepository.countAcceptedFriends(userId);

        int played = profile.getLeaguesPlayed();
        int won = profile.getLeaguesWon();
        int neverWon = Math.max(0, played - won);

        double winPct = played > 0 ? ((double) won / played) * 100.0 : 0.0;
        double lossPct = played > 0 ? 100.0 - winPct : 0.0;

        return UserProfileResponseDTO.builder()
                .userId(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .isVerified(user.isVerified())
                .bio(profile.getBio())
                .location(profile.getLocation())
                .profilePictureUrl(profile.getProfilePictureUrl())
                .efootballStrength(profile.getEfootballStrength())
                .friendCount(friendCount)
                .createdLeaguesLimit(profile.getCreatedLeaguesLimit())
                .createdLeaguesCount(profile.getCreatedLeaguesCount())
                .leaguesPlayed(played)
                .leaguesWon(won)
                .leaguesNeverWon(neverWon)
                .winProbabilityPercentage(Math.round(winPct * 10.0) / 10.0)
                .lossProbabilityPercentage(Math.round(lossPct * 10.0) / 10.0)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public PlayerAnalyticsResponseDTO getUserAnalytics(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));

        UserProfile profile = userProfileRepository.findByUserId(userId)
                .orElseGet(() -> createDefaultProfile(user));

        int currentRating = profile.getRatingPercentage() != null
                ? profile.getRatingPercentage()
                : RatingService.INITIAL_RATING;
        String tierLetter = ratingService.toTierLetter(currentRating);
        Integer numericTier = toNumericTier(tierLetter);
        RatingService.CompletionMetrics overallCompletion = ratingService.getOverallCompletion(userId);
        int overallPctInt = (int) Math.round(overallCompletion.completionPercentage());

        List<LeagueParticipant> participations = leagueParticipantRepository.findByUserIdOrderByJoinedAtDesc(userId);
        List<PlayerBadgeDTO> badges = new ArrayList<>();
        List<LeagueHistoryItemDTO> history = buildLeagueHistoryAndBadges(
                userId,
                participations,
                overallCompletion,
                badges
        );

        int totalMatchesPlayed = 0;
        int totalMatchWins = 0;
        int totalMatchDraws = 0;
        int totalMatchLosses = 0;

        List<Integer> recentPerformances = new ArrayList<>();

        for (LeagueParticipant p : participations) {
            int mp = p.getMatchesPlayed() != null ? p.getMatchesPlayed() : 0;
            int w = p.getWon() != null ? p.getWon() : 0;
            int d = p.getDrawn() != null ? p.getDrawn() : 0;
            int l = p.getLost() != null ? p.getLost() : 0;

            totalMatchesPlayed += mp;
            totalMatchWins += w;
            totalMatchDraws += d;
            totalMatchLosses += l;

            if (recentPerformances.size() < 5) {
                int pct = mp > 0
                        ? (int) Math.round(((w + (0.5 * d)) / mp) * 100.0)
                        : 0;
                recentPerformances.add(Math.max(0, Math.min(100, pct)));
            }
        }

        while (recentPerformances.size() < 5) {
            recentPerformances.add(0);
        }

        double matchWinPossibility = totalMatchesPlayed > 0
                ? ((totalMatchWins + (0.5 * totalMatchDraws)) / totalMatchesPlayed) * 100.0
                : 0.0;
        double roundedMatchWinPossibility = Math.round(matchWinPossibility * 10.0) / 10.0;

        int playedLeagues = !participations.isEmpty() ? participations.size() : profile.getLeaguesPlayed();
        int wonLeagues = (int) badges.stream()
                .filter(b -> b.getRank() != null && b.getRank() == 1)
                .count();
        wonLeagues = Math.max(profile.getLeaguesWon(), wonLeagues);
        int neverWonLeagues = Math.max(0, playedLeagues - wonLeagues);
        double leagueWinRate = playedLeagues > 0
                ? Math.round(((double) wonLeagues / playedLeagues) * 1000.0) / 10.0
                : 0.0;

        return PlayerAnalyticsResponseDTO.builder()
                .userId(userId)
                .ratingPercentage(currentRating)
                .ratingTier(numericTier)
                .ratingTierLetter(tierLetter)
                .overallFixtureCompletionPercentage(overallPctInt)
                .createdLeagues(profile.getCreatedLeaguesCount())
                .maxCreatedLeagues(profile.getCreatedLeaguesLimit())
                .leaguesPlayed(playedLeagues)
                .leaguesWon(wonLeagues)
                .leaguesNeverWon(neverWonLeagues)
                .totalMatchesPlayed(totalMatchesPlayed)
                .totalMatchWins(totalMatchWins)
                .totalMatchDraws(totalMatchDraws)
                .totalMatchLosses(totalMatchLosses)
                .matchWinPossibilityPercentage(roundedMatchWinPossibility)
                .leagueWinRatePercentage(leagueWinRate)
                .recentPerformances(recentPerformances)
                .badges(badges)
                .badgeCount(badges.size())
                .leagueHistory(history)
                .fairPlayRatingPending(false)
                .fairPlayNote("Rating: " + currentRating + "% (" + tierLetter + ") | Overall fixture completion: "
                        + overallCompletion.completionPercentage() + "%")
                .build();
    }

    private Integer toNumericTier(String tierLetter) {
        return switch (tierLetter) {
            case "A" -> 5;
            case "B" -> 4;
            case "C" -> 3;
            case "D" -> 2;
            default -> 1; // E
        };
    }

    private List<LeagueHistoryItemDTO> buildLeagueHistoryAndBadges(
            Long userId,
            List<LeagueParticipant> participations,
            RatingService.CompletionMetrics overallCompletion,
            List<PlayerBadgeDTO> badgesOut
    ) {
        List<LeagueHistoryItemDTO> history = new ArrayList<>();

        for (LeagueParticipant participation : participations) {
            Optional<League> leagueOpt = leagueRepository.findById(participation.getLeagueId());
            if (leagueOpt.isEmpty()) {
                continue;
            }

            League league = leagueOpt.get();
            String statusName = league.getStatus() != null ? league.getStatus().name() : "UNKNOWN";
            Integer finishedPosition = null;
            RatingService.CompletionMetrics leagueCompletion = ratingService.getSingleLeagueCompletion(userId, league.getId());

            if (league.getStatus() == LeagueStatus.COMPLETED) {
                List<LeagueParticipant> standings = leagueParticipantRepository
                        .findByLeagueIdOrderByPointsDescGoalDifferenceDescGoalsForDescTeamNameAsc(league.getId());

                for (int i = 0; i < standings.size(); i++) {
                    if (standings.get(i).getUserId().equals(userId)) {
                        finishedPosition = i + 1;
                        break;
                    }
                }

                if (finishedPosition != null && finishedPosition <= 3) {
                    badgesOut.add(createPodiumBadge(finishedPosition, league.getName()));
                }
            }

            history.add(LeagueHistoryItemDTO.builder()
                    .leagueId(league.getId())
                    .leagueName(league.getName())
                    .leagueStatus(statusName)
                    .positionFinished(finishedPosition)
                    .leagueCompletedFixtures(leagueCompletion.completedFixtures())
                    .leagueTotalFixtures(leagueCompletion.totalFixtures())
                    .leagueCompletionPercentage(leagueCompletion.completionPercentage())
                    .overallCompletedFixtures(overallCompletion.completedFixtures())
                    .overallTotalFixtures(overallCompletion.totalFixtures())
                    .leaguesPlayed(participation.getMatchesPlayed())
                    .matchesPlayed(participation.getMatchesPlayed())
                    .won(participation.getWon())
                    .drawn(participation.getDrawn())
                    .lost(participation.getLost())
                    .points(participation.getPoints())
                    .build());
        }

        return history;
    }

    private PlayerBadgeDTO createPodiumBadge(int rank, String leagueName) {
        switch (rank) {
            case 1:
                return PlayerBadgeDTO.builder()
                        .code("FIRST_PLACE")
                        .title("League Champion")
                        .subtitle("Finished #1 in " + leagueName)
                        .leagueName(leagueName)
                        .rank(1)
                        .tier("GOLD")
                        .build();
            case 2:
                return PlayerBadgeDTO.builder()
                        .code("SECOND_PLACE")
                        .title("Runner-Up")
                        .subtitle("Finished #2 in " + leagueName)
                        .leagueName(leagueName)
                        .rank(2)
                        .tier("SILVER")
                        .build();
            case 3:
            default:
                return PlayerBadgeDTO.builder()
                        .code("THIRD_PLACE")
                        .title("Third Place")
                        .subtitle("Finished #3 in " + leagueName)
                        .leagueName(leagueName)
                        .rank(3)
                        .tier("BRONZE")
                        .build();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserProfileResponseDTO> searchUsersByUsername(String username) {
        List<User> matchingUsers = userRepository.findByUsernameContainingIgnoreCase(username);

        return matchingUsers.stream()
                .map(user -> getUserProfile(user.getId()))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public UserProfileResponseDTO updateProfile(Long userId, UpdateProfileRequestDTO request) {
        return updateProfile(userId, request, null);
    }

    @Override
    @Transactional
    public UserProfileResponseDTO updateProfile(Long userId, UpdateProfileRequestDTO request, MultipartFile profilePicture) {

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));

        if (request.getUsername() != null && !request.getUsername().isBlank()) {
            String newUsername = request.getUsername().trim();
            if (!newUsername.equals(user.getUsername())) {
                if (userRepository.existsByUsername(newUsername)) {
                    throw new IllegalArgumentException("Username is already taken.");
                }
                user.setUsername(newUsername);
            }
        }

        if (request.getNewPassword() != null && !request.getNewPassword().isBlank()) {
            if (request.getCurrentPassword() == null || request.getCurrentPassword().isBlank()) {
                throw new IllegalArgumentException("Current password is required to set a new password.");
            }

            if (!passwordEncoder.matches(request.getCurrentPassword().trim(), user.getPassword())) {
                throw new IllegalArgumentException("Incorrect current password.");
            }

            user.setPassword(passwordEncoder.encode(request.getNewPassword().trim()));
        }
        userRepository.save(user);

        UserProfile profile = userProfileRepository.findByUserId(userId)
                .orElseGet(() -> createDefaultProfile(user));

        if (request.getBio() != null) profile.setBio(request.getBio().trim());
        if (request.getLocation() != null) profile.setLocation(request.getLocation().trim());
        if (request.getEfootballStrength() != null) profile.setEfootballStrength(request.getEfootballStrength());

        if (profilePicture != null && !profilePicture.isEmpty()) {
            try {
                File directory = new File(uploadDir);
                if (!directory.exists()) {
                    directory.mkdirs();
                }

                String fileName = "user_" + userId + "_" + UUID.randomUUID().toString().substring(0, 8) + ".jpg";
                Path filePath = Paths.get(uploadDir + fileName);
                Files.write(filePath, profilePicture.getBytes());

                profile.setProfilePictureUrl("/uploads/profiles/" + fileName);
            } catch (IOException e) {
                throw new RuntimeException("Failed to store profile picture: " + e.getMessage());
            }
        }

        userProfileRepository.save(profile);
        return getUserProfile(userId);
    }

    private UserProfile createDefaultProfile(User user) {
        UserProfile newProfile = UserProfile.builder()
                .user(user)
                .bio("ePlace Competitor")
                .location("Nairobi, Kenya")
                .ratingPercentage(RatingService.INITIAL_RATING)
                .efootballStrength(3000)
                .createdLeaguesLimit(50)
                .createdLeaguesCount(0)
                .leaguesPlayed(0)
                .leaguesWon(0)
                .build();
        return userProfileRepository.save(newProfile);
    }
}