
package com.eplaceapi.eplace_backend;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LeagueInviteServiceImpl implements LeagueInviteService {

    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository leagueParticipantRepository;
    private final LeagueInviteRepository leagueInviteRepository;
    private final UserRepository userRepository;
    private final RatingService ratingService;
    private final NotificationService notificationService;

    @Override
    @Transactional
    public List<LeagueInviteResponse> sendInvites(
            Long leagueId,
            Long inviterUserId,
            List<Long> inviteeUserIds) {

        League league = leagueRepository.findById(leagueId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "League not found with ID: " + leagueId));

        if (league.getStatus() == LeagueStatus.COMPLETED
                || league.getStatus() == LeagueStatus.REJECTED) {
            throw new IllegalStateException(
                    "Cannot invite players to a closed or completed league.");
        }

        int current = league.getCurrentTeams() != null
                ? league.getCurrentTeams() : 0;

        int max = league.getMaxTeams() != null
                ? league.getMaxTeams() : 0;

        if (current >= max) {
            throw new IllegalStateException("This league is already full.");
        }

        // FIX 1: Unwrap Optional<List<LeagueParticipant>>
        List<LeagueParticipant> existingParticipants =
                (List<LeagueParticipant>) leagueParticipantRepository.findByLeagueId(leagueId)
                        .orElse(Collections.emptyList());

        Set<Long> participantUserIds = existingParticipants.stream()
                .map(LeagueParticipant::getUserId)
                .collect(Collectors.toSet());

        boolean isCreator = league.getCreatorId() != null
                && league.getCreatorId().equals(inviterUserId);

        if (!isCreator && !participantUserIds.contains(inviterUserId)) {
            throw new SecurityException(
                    "Only joined league participants can invite other players.");
        }

        User inviter = userRepository.findById(inviterUserId)
                .orElseThrow(() ->
                        new IllegalArgumentException("Inviter not found."));

        String creatorUsername = league.getCreatorId() != null
                ? userRepository.findById(league.getCreatorId())
                .map(User::getUsername)
                .orElse("Host")
                : "Host";

        AwardType awardType = league.getAwardType() != null
                ? league.getAwardType()
                : AwardType.FIRST_ONLY;

        List<LeagueInviteResponse.PrizeTierBreakdown> prizeBreakdowns =
                buildPrizeBreakdowns(
                        league.getJoinAmount(),
                        max,
                        awardType
                );

        int requiredRating =
                (league.getMinimumRating() != null
                        && league.getMinimumRating()
                        > RatingService.MIN_PARTICIPATION_RATING)
                        ? league.getMinimumRating()
                        : RatingService.MIN_PARTICIPATION_RATING;

        String requiredTier = ratingService.toTierLetter(requiredRating);

        String formattedPrizes = prizeBreakdowns.stream()
                .map(p -> p.label() + ": KES "
                        + p.netPayoutAmount().toPlainString())
                .collect(Collectors.joining(", "));

        List<LeagueInviteResponse> results = new ArrayList<>();

        if (inviteeUserIds == null || inviteeUserIds.isEmpty()) {
            return results;
        }

        for (Long targetUserId : inviteeUserIds) {

            if (targetUserId == null
                    || targetUserId.equals(inviterUserId)) {
                continue;
            }

            if (participantUserIds.contains(targetUserId)) {
                continue;
            }

            if (leagueInviteRepository.existsByLeagueIdAndInviteeUserId(
                    leagueId, targetUserId)) {
                continue;
            }

            if (!userRepository.existsById(targetUserId)) {
                continue;
            }

            LeagueInvite saved = leagueInviteRepository.save(
                    LeagueInvite.builder()
                            .leagueId(leagueId)
                            .inviterUserId(inviterUserId)
                            .inviteeUserId(targetUserId)
                            .status("PENDING")
                            .build()
            );

            String title = "League Invite: " + league.getName();

            String body = String.format(
                    "%s invited you to join %s (Host: %s) • %d/%d players • Fee: KES %s • Rewards: %s • Min Rating: %d%% (Tier %s)",
                    inviter.getUsername(),
                    league.getName(),
                    creatorUsername,
                    current,
                    max,
                    league.getJoinAmount().toPlainString(),
                    formattedPrizes,
                    requiredRating,
                    requiredTier
            );

            notificationService.sendLeagueInviteNotification(
                    targetUserId,
                    inviterUserId,
                    saved.getId(),
                    leagueId,
                    title,
                    body
            );

            results.add(new LeagueInviteResponse(
                    saved.getId(),
                    leagueId,
                    league.getName(),
                    creatorUsername,
                    inviter.getUsername(),
                    current,
                    max,
                    league.getJoinAmount(),
                    awardType.getLabel(),
                    prizeBreakdowns,
                    requiredRating,
                    requiredTier,
                    saved.getStatus()
            ));
        }

        return results;
    }


    @Override
    @Transactional(readOnly = true)
    public List<Long> getAlreadyInvitedOrJoinedUserIds(Long leagueId) {

        Optional<List<LeagueParticipant>> participantsOptional =
                leagueParticipantRepository.findByLeagueId(leagueId);

        List<LeagueParticipant> participants =
                participantsOptional.orElse(new ArrayList<LeagueParticipant>());

        Set<Long> excluded = participants.stream()
                .map(LeagueParticipant::getUserId)
                .collect(Collectors.toSet());

        leagueInviteRepository.findByLeagueId(leagueId)
                .forEach(inv -> excluded.add(inv.getInviteeUserId()));

        return new ArrayList<>(excluded);
    }


    private List<LeagueInviteResponse.PrizeTierBreakdown> buildPrizeBreakdowns(
            BigDecimal joinAmount,
            int maxParticipants,
            AwardType awardType) {

        BigDecimal netPool =
                AwardType.calculateNetPoolAfterEntryCut(
                        joinAmount,
                        maxParticipants
                );

        String[] rankLabels = {"1st", "2nd", "3rd"};

        List<LeagueInviteResponse.PrizeTierBreakdown> list =
                new ArrayList<>();

        for (int i = 0; i < awardType.getWinnerCount(); i++) {

            BigDecimal grossAward =
                    awardType.getAwardAmountForRank(netPool, i);

            BigDecimal finalNetPayout =
                    AwardType.calculateFinalPayoutAfterSixPercentCut(
                            grossAward
                    );

            String label = i < rankLabels.length
                    ? rankLabels[i]
                    : (i + 1) + "th";

            list.add(
                    new LeagueInviteResponse.PrizeTierBreakdown(
                            i + 1,
                            label,
                            finalNetPayout
                    )
            );
        }

        return list;
    }
}
