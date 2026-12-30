package com.eplaceapi.eplace_backend;

import jakarta.persistence.LockModeType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class LeagueFixtureServiceImpl implements LeagueFixtureService {

    private static final Logger log = LoggerFactory.getLogger(LeagueFixtureServiceImpl.class);
    private static final int ROUND_DURATION_HOURS = 6;
    private static final DateTimeFormatter SUMMARY_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository participantRepository;
    private final FixtureRepository fixtureRepository;
    private final UserRepository userRepository;
    private final RatingService ratingService;
    private final NotificationService notificationService;
    private final EmailService emailService;
    private final MatchDisputeRepository matchDisputeRepository;
    private final LeaguePayoutRepository leaguePayoutRepository;
    private final Long adminUserId;

    private final Set<Long> standingsAppliedFixtures = ConcurrentHashMap.newKeySet();

    public LeagueFixtureServiceImpl(
            LeagueRepository leagueRepository,
            LeagueParticipantRepository participantRepository,
            FixtureRepository fixtureRepository,
            UserRepository userRepository,
            RatingService ratingService,
            NotificationService notificationService,
            EmailService emailService,
            MatchDisputeRepository matchDisputeRepository,
            LeaguePayoutRepository leaguePayoutRepository,
            @Value("${eplace.admin.user-id:1}") Long adminUserId
    ) {
        this.leagueRepository = leagueRepository;
        this.participantRepository = participantRepository;
        this.fixtureRepository = fixtureRepository;
        this.userRepository = userRepository;
        this.ratingService = ratingService;
        this.notificationService = notificationService;
        this.emailService = emailService;
        this.matchDisputeRepository = matchDisputeRepository;
        this.leaguePayoutRepository = leaguePayoutRepository;
        this.adminUserId = adminUserId;
    }

    private boolean isTerminalStatus(MatchStatus status) {
        return status == MatchStatus.COMPLETED;
    }

    private boolean isPlayableStatus(MatchStatus status) {
        return status == MatchStatus.ACTIVE
                || status == MatchStatus.PENDING
                || status == MatchStatus.DISPUTED;
    }

    private boolean isActualDispute(MatchDispute d, Fixture f) {
        if (f != null && f.getStatus() == MatchStatus.DISPUTED) return true;
        if (d == null) return false;
        if (d.getPenalizedUserId() != null || d.getSecondPenalizedUserId() != null || d.isAutoResolved()) {
            return true;
        }
        return d.getStatus() == MatchDispute.DisputeStatus.PENDING
                || d.getStatus() == MatchDispute.DisputeStatus.RESOLVED
                || d.getStatus() == MatchDispute.DisputeStatus.AUTO_RESOLVED
                || d.getStatus() == MatchDispute.DisputeStatus.WAITING_RESHUFFLE;
    }

    private void checkAndCompleteLeagueIfAllFixturesFinished(Long leagueId) {
        League league = leagueRepository.findById(leagueId).orElse(null);
        if (league == null || league.getStatus() != LeagueStatus.ONGOING) {
            return;
        }

        List<Fixture> allFixtures = fixtureRepository.findByLeagueIdOrderByRoundNumberAscIdAsc(leagueId);
        if (allFixtures.isEmpty()) {
            return;
        }

        long remainingPlayable = allFixtures.stream()
                .filter(f -> isPlayableStatus(f.getStatus()))
                .count();
        boolean allFinished = (remainingPlayable == 0);

        log.info("[FIXTURE_AUDIT] stage=LEAGUE_FINISH_CHECK leagueId={} total={} remainingPlayable={} allFinished={}",
                leagueId, allFixtures.size(), remainingPlayable, allFinished);

        if (allFinished) {
            completeLeagueAndNotifyAdmin(league);
        }
    }

    @Override
    @Transactional
    public void generateDoubleRoundRobinFixtures(League league) {
        List<LeagueParticipant> participants = participantRepository.findByLeagueIdOrderByIdAsc(league.getId());
        if (participants.size() < 2) {
            throw new IllegalStateException("Cannot generate fixtures with fewer than 2 participants.");
        }

        List<Long> teamIds = participants.stream()
                .map(LeagueParticipant::getUserId)
                .collect(Collectors.toList());

        Collections.shuffle(teamIds);

        if (teamIds.size() % 2 != 0) {
            teamIds.add(null);
        }

        int numTeams = teamIds.size();
        int roundsPerLeg = numTeams - 1;
        int halfSize = numTeams / 2;

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime round1Deadline = now.plusHours(ROUND_DURATION_HOURS);

        List<Fixture> allFixtures = new ArrayList<>();
        List<Long> rotating = new ArrayList<>(teamIds.subList(1, numTeams));
        Long fixedTeam = teamIds.get(0);

        for (int roundIdx = 0; roundIdx < roundsPerLeg; roundIdx++) {
            int leg1Round = roundIdx + 1;
            int leg2Round = leg1Round + roundsPerLeg;

            List<Long> currentOrder = new ArrayList<>(numTeams);
            currentOrder.add(fixedTeam);
            currentOrder.addAll(rotating);

            for (int matchIdx = 0; matchIdx < halfSize; matchIdx++) {
                Long teamA = currentOrder.get(matchIdx);
                Long teamB = currentOrder.get(numTeams - 1 - matchIdx);

                if (teamA == null || teamB == null) {
                    continue;
                }

                boolean swapPolarity = (roundIdx % 2 == 1) && (matchIdx == 0);
                Long leg1Home = swapPolarity ? teamB : teamA;
                Long leg1Away = swapPolarity ? teamA : teamB;

                boolean isRound1 = (leg1Round == 1);
                Fixture leg1Fixture = Fixture.builder()
                        .leagueId(league.getId())
                        .roundNumber(leg1Round)
                        .leg(1)
                        .homeTeamId(leg1Home)
                        .awayTeamId(leg1Away)
                        .status(isRound1 ? MatchStatus.ACTIVE : MatchStatus.PENDING)
                        .timerStartedAt(isRound1 ? now : null)
                        .roundDeadline(isRound1 ? round1Deadline : null)
                        .reshuffled(false)
                        .build();

                Fixture leg2Fixture = Fixture.builder()
                        .leagueId(league.getId())
                        .roundNumber(leg2Round)
                        .leg(2)
                        .homeTeamId(leg1Away)
                        .awayTeamId(leg1Home)
                        .status(MatchStatus.PENDING)
                        .reshuffled(false)
                        .build();

                allFixtures.add(leg1Fixture);
                allFixtures.add(leg2Fixture);
            }

            Long last = rotating.remove(rotating.size() - 1);
            rotating.add(0, last);
        }

        fixtureRepository.saveAll(allFixtures);

        league.setCurrentRound(1);
        league.setTotalRounds(roundsPerLeg * 2);
        league.setCurrentRoundDeadline(round1Deadline);
        league.setStatus(LeagueStatus.ONGOING);
        leagueRepository.save(league);
    }

    @Scheduled(fixedRate = 120_000)
    @Transactional
    public void processExpiredRounds() {
        LocalDateTime now = LocalDateTime.now();
        List<League> ongoingLeagues = leagueRepository.findByStatusInOrderByCreatedAtDesc(
                List.of(LeagueStatus.ONGOING)
        );

        for (League league : ongoingLeagues) {
            if (league.getCurrentRoundDeadline() != null && now.isAfter(league.getCurrentRoundDeadline())) {
                log.info("[FIXTURE_AUDIT] stage=ROUND_EXPIRED leagueId={} round={} deadline={}",
                        league.getId(), league.getCurrentRound(), league.getCurrentRoundDeadline());
                advanceLeagueRound(league.getId());
            }
        }
    }

    @Override
    @Transactional
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    public void advanceLeagueRound(Long leagueId) {
        League league = leagueRepository.findById(leagueId)
                .orElseThrow(() -> new IllegalArgumentException("League not found: " + leagueId));

        if (league.getStatus() != LeagueStatus.ONGOING) {
            return;
        }

        int closingRound = league.getCurrentRound();
        LocalDateTime now = LocalDateTime.now();

        List<Fixture> allFixtures = fixtureRepository.findByLeagueIdOrderByRoundNumberAscIdAsc(leagueId);
        long playableBefore = allFixtures.stream()
                .filter(f -> isPlayableStatus(f.getStatus()))
                .count();

        if (!allFixtures.isEmpty() && playableBefore == 0) {
            completeLeagueAndNotifyAdmin(league);
            return;
        }

        List<Fixture> closingPlayable = new ArrayList<>();
        List<Fixture> allPending = new ArrayList<>();
        List<Fixture> otherActiveOrDisputed = new ArrayList<>();

        for (Fixture f : allFixtures) {
            if (f.getRoundNumber() == closingRound
                    && (f.getStatus() == MatchStatus.ACTIVE || f.getStatus() == MatchStatus.DISPUTED)) {
                closingPlayable.add(f);
            } else if (f.getStatus() == MatchStatus.PENDING) {
                allPending.add(f);
            } else if (f.getStatus() == MatchStatus.ACTIVE || f.getStatus() == MatchStatus.DISPUTED) {
                otherActiveOrDisputed.add(f);
            }
        }

        Set<Long> unplayedTeams = new LinkedHashSet<>();
        List<Fixture> fixturesToSave = new ArrayList<>();
        List<Fixture> unplayedReplacements = new ArrayList<>();

        for (Fixture f : closingPlayable) {
            Long home = f.getHomeTeamId();
            Long away = f.getAwayTeamId();

            if (home != null) {
                unplayedTeams.add(home);
                penalizeUnplayedAtReshuffle(f.getId(), closingRound, home);
            }
            if (away != null) {
                unplayedTeams.add(away);
                penalizeUnplayedAtReshuffle(f.getId(), closingRound, away);
            }

            f.setStatus(MatchStatus.RESHUFFLED);
            f.setReshuffled(true);
            fixturesToSave.add(f);

            if (home != null && away != null) {
                unplayedReplacements.add(Fixture.builder()
                        .leagueId(leagueId)
                        .roundNumber(closingRound + 1)
                        .leg(f.getLeg())
                        .homeTeamId(home)
                        .awayTeamId(away)
                        .status(MatchStatus.PENDING)
                        .reshuffled(true)
                        .build());
            }
        }

        int nextRound = closingRound + 1;
        LocalDateTime nextDeadline = now.plusHours(ROUND_DURATION_HOURS);

        List<Fixture> nextRoundPending = new ArrayList<>();
        List<Fixture> futurePending = new ArrayList<>();
        List<Fixture> strayPastPending = new ArrayList<>();

        for (Fixture f : allPending) {
            if (f.getRoundNumber() == nextRound) {
                nextRoundPending.add(f);
            } else if (f.getRoundNumber() > nextRound) {
                futurePending.add(f);
            } else {
                strayPastPending.add(f);
            }
        }

        Set<Long> busyInNextRound = new HashSet<>();
        List<Fixture> deferredFromNext = new ArrayList<>();
        int activatedInNextRound = 0;

        for (Fixture f : nextRoundPending) {
            Long home = f.getHomeTeamId();
            Long away = f.getAwayTeamId();
            boolean bothUnplayed = unplayedTeams.contains(home) && unplayedTeams.contains(away);

            if (!bothUnplayed
                    && !busyInNextRound.contains(home)
                    && !busyInNextRound.contains(away)) {
                activateFixtureInRound(f, nextRound, now, nextDeadline, f.isReshuffled());
                busyInNextRound.add(home);
                busyInNextRound.add(away);
                fixturesToSave.add(f);
                activatedInNextRound++;
            } else {
                deferredFromNext.add(f);
            }
        }

        Collections.shuffle(futurePending);
        Collections.shuffle(deferredFromNext);
        Collections.shuffle(unplayedReplacements);
        Collections.shuffle(strayPastPending);

        List<Fixture> remainingFuturePending = new ArrayList<>();
        for (Fixture f : futurePending) {
            if (tryActivateInNextRound(f, nextRound, now, nextDeadline, busyInNextRound)) {
                fixturesToSave.add(f);
                activatedInNextRound++;
            } else {
                remainingFuturePending.add(f);
            }
        }

        List<Fixture> toPlaceInFuture = new ArrayList<>();
        for (Fixture f : strayPastPending) {
            if (tryActivateInNextRound(f, nextRound, now, nextDeadline, busyInNextRound)) {
                fixturesToSave.add(f);
                activatedInNextRound++;
            } else {
                toPlaceInFuture.add(f);
            }
        }

        for (Fixture f : deferredFromNext) {
            if (tryActivateInNextRound(f, nextRound, now, nextDeadline, busyInNextRound)) {
                fixturesToSave.add(f);
                activatedInNextRound++;
            } else {
                toPlaceInFuture.add(f);
            }
        }

        for (Fixture f : unplayedReplacements) {
            if (tryActivateInNextRound(f, nextRound, now, nextDeadline, busyInNextRound)) {
                fixturesToSave.add(f);
                activatedInNextRound++;
            } else {
                toPlaceInFuture.add(f);
            }
        }

        Map<Integer, Set<Long>> busyByRound = new HashMap<>();
        int maxPlayableRound = activatedInNextRound > 0 ? nextRound : closingRound;

        for (Fixture f : otherActiveOrDisputed) {
            reserveTeamsInRound(busyByRound, f.getRoundNumber(), f.getHomeTeamId(), f.getAwayTeamId());
            maxPlayableRound = Math.max(maxPlayableRound, f.getRoundNumber());
        }
        for (Fixture f : remainingFuturePending) {
            reserveTeamsInRound(busyByRound, f.getRoundNumber(), f.getHomeTeamId(), f.getAwayTeamId());
            maxPlayableRound = Math.max(maxPlayableRound, f.getRoundNumber());
        }

        for (Fixture f : toPlaceInFuture) {
            int targetRound = findEarliestOpenRound(busyByRound, nextRound + 1, f.getHomeTeamId(), f.getAwayTeamId());
            f.setRoundNumber(targetRound);
            f.setStatus(MatchStatus.PENDING);
            f.setTimerStartedAt(null);
            f.setRoundDeadline(null);
            f.setReshuffled(true);
            reserveTeamsInRound(busyByRound, targetRound, f.getHomeTeamId(), f.getAwayTeamId());
            maxPlayableRound = Math.max(maxPlayableRound, targetRound);
            fixturesToSave.add(f);
        }

        fixtureRepository.saveAll(fixturesToSave);

        long playableAfter = activatedInNextRound
                + otherActiveOrDisputed.size()
                + remainingFuturePending.size()
                + toPlaceInFuture.size();

        log.info("[FIXTURE_AUDIT] stage=ROUND_ADVANCED leagueId={} closingRound={} nextRound={} " +
                        "expired={} activatedNext={} deferred={} playableBefore={} playableAfter={}",
                leagueId, closingRound, nextRound,
                closingPlayable.size(), activatedInNextRound, toPlaceInFuture.size(),
                playableBefore, playableAfter);

        if (playableAfter == 0) {
            completeLeagueAndNotifyAdmin(league);
            return;
        }

        boolean wasReshuffled = !closingPlayable.isEmpty() || !toPlaceInFuture.isEmpty();

        Set<Long> usersToNotify = new LinkedHashSet<>();
        for (Fixture f : fixturesToSave) {
            if (f.getRoundNumber() == nextRound && isPlayableStatus(f.getStatus())) {
                if (f.getHomeTeamId() != null) usersToNotify.add(f.getHomeTeamId());
                if (f.getAwayTeamId() != null) usersToNotify.add(f.getAwayTeamId());
            }
        }
        if (usersToNotify.isEmpty()) {
            for (Fixture f : allFixtures) {
                if (f.getRoundNumber() == nextRound && isPlayableStatus(f.getStatus())) {
                    if (f.getHomeTeamId() != null) usersToNotify.add(f.getHomeTeamId());
                    if (f.getAwayTeamId() != null) usersToNotify.add(f.getAwayTeamId());
                }
            }
        }

        league.setCurrentRound(nextRound);
        league.setTotalRounds(Math.max(league.getTotalRounds(), maxPlayableRound));
        league.setCurrentRoundDeadline(nextDeadline);
        leagueRepository.save(league);

        for (Long userId : usersToNotify) {
            notificationService.sendRoundReshuffledNotification(
                    userId,
                    league.getName(),
                    nextRound,
                    wasReshuffled
            );
        }
    }

    private boolean tryActivateInNextRound(
            Fixture f,
            int nextRound,
            LocalDateTime now,
            LocalDateTime nextDeadline,
            Set<Long> busyInNextRound
    ) {
        Long home = f.getHomeTeamId();
        Long away = f.getAwayTeamId();
        if (home == null || away == null) return false;
        if (busyInNextRound.contains(home) || busyInNextRound.contains(away)) return false;

        boolean wasMoved = (f.getRoundNumber() != nextRound) || f.isReshuffled();
        activateFixtureInRound(f, nextRound, now, nextDeadline, wasMoved);
        busyInNextRound.add(home);
        busyInNextRound.add(away);
        return true;
    }

    private void activateFixtureInRound(
            Fixture f,
            int roundNumber,
            LocalDateTime now,
            LocalDateTime deadline,
            boolean reshuffled
    ) {
        f.setRoundNumber(roundNumber);
        f.setStatus(MatchStatus.ACTIVE);
        f.setTimerStartedAt(now);
        f.setRoundDeadline(deadline);
        f.setReshuffled(reshuffled);
    }

    private void reserveTeamsInRound(
            Map<Integer, Set<Long>> busyByRound,
            int roundNumber,
            Long home,
            Long away
    ) {
        Set<Long> busy = busyByRound.computeIfAbsent(roundNumber, r -> new HashSet<>());
        if (home != null) busy.add(home);
        if (away != null) busy.add(away);
    }

    private int findEarliestOpenRound(
            Map<Integer, Set<Long>> busyByRound,
            int startRound,
            Long home,
            Long away
    ) {
        int r = startRound;
        while (true) {
            Set<Long> busy = busyByRound.get(r);
            if (busy == null || (!busy.contains(home) && !busy.contains(away))) {
                return r;
            }
            r++;
        }
    }

    private void penalizeUnplayedAtReshuffle(Long fixtureId, int roundNumber, Long userId) {
        if (userId == null) return;
        ratingService.applyRatingChange(
                userId,
                RatingService.RESHUFFLE_UNPLAYED_PENALTY,
                "RESHUFFLE_UNPLAYED_PENALTY",
                "RESHUFFLE_UNPLAYED:" + fixtureId + ":R" + roundNumber + ":" + userId
        );
    }

    private void completeLeagueAndNotifyAdmin(League league) {
        if (league.getStatus() == LeagueStatus.COMPLETED) {
            return;
        }

        LocalDateTime leagueEndedAt = LocalDateTime.now();
        league.setStatus(LeagueStatus.COMPLETED);
        league.setCurrentRoundDeadline(null);
        leagueRepository.save(league);

        log.info("[FIXTURE_AUDIT] stage=LEAGUE_COMPLETED leagueId={} name={}", league.getId(), league.getName());

        List<StandingRowDto> standings = getLeagueStandings(league.getId());
        List<Fixture> allFixtures = fixtureRepository.findByLeagueIdOrderByRoundNumberAscIdAsc(league.getId());
        List<MatchDispute> leagueDisputes = matchDisputeRepository.findByLeagueId(league.getId());

        Map<Long, MatchDispute> disputeByFixtureId = leagueDisputes.stream()
                .filter(d -> d.getFixtureId() != null)
                .collect(Collectors.toMap(MatchDispute::getFixtureId, Function.identity(), (a, b) -> b));

        List<Fixture> assignedFixtures = allFixtures.stream()
                .filter(f -> f.getStatus() != MatchStatus.RESHUFFLED)
                .toList();
        int reshuffledFixtures = (int) allFixtures.stream()
                .filter(f -> f.getStatus() == MatchStatus.RESHUFFLED)
                .count();

        int totalFixtures = assignedFixtures.size();
        int successfulFixtures = 0;
        int disputedAndSolvedFixtures = 0;
        int unresolvedDisputedFixtures = 0;
        int totalGoalsScored = 0;

        for (Fixture f : assignedFixtures) {
            if (f.getHomeScore() != null && f.getAwayScore() != null) {
                totalGoalsScored += f.getHomeScore() + f.getAwayScore();
            }
            MatchDispute d = disputeByFixtureId.get(f.getId());
            boolean disputed = isActualDispute(d, f);
            if (!disputed) {
                if (f.getStatus() == MatchStatus.COMPLETED) {
                    successfulFixtures++;
                }
            } else {
                if (d != null && (d.getStatus() == MatchDispute.DisputeStatus.RESOLVED
                        || d.getStatus() == MatchDispute.DisputeStatus.AUTO_RESOLVED
                        || d.getStatus() == MatchDispute.DisputeStatus.WAITING_RESHUFFLE)) {
                    disputedAndSolvedFixtures++;
                } else {
                    unresolvedDisputedFixtures++;
                }
            }
        }

        int totalDisputesConfirmed = (int) leagueDisputes.stream()
                .filter(MatchDispute::isAdminConfirmedDisputer)
                .count();

        Set<Long> penalizedUsers = new HashSet<>();
        for (MatchDispute d : leagueDisputes) {
            if (d.getPenalizedUserId() != null) penalizedUsers.add(d.getPenalizedUserId());
            if (d.getSecondPenalizedUserId() != null) penalizedUsers.add(d.getSecondPenalizedUserId());
        }

        LocalDateTime leagueStartedAt = allFixtures.stream()
                .map(Fixture::getTimerStartedAt)
                .filter(Objects::nonNull)
                .min(LocalDateTime::compareTo)
                .orElse(league.getCreatedAt());

        AwardType awardType = league.getAwardType() != null ? league.getAwardType() : AwardType.FIRST_ONLY;
        String awardDistribution = formatAwardDistribution(awardType);
        int confirmedParticipants = league.getCurrentTeams() != null && league.getCurrentTeams() > 0
                ? league.getCurrentTeams()
                : standings.size();

        BigDecimal joinAmount = league.getJoinAmount() != null
                ? league.getJoinAmount().setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal grossPool = joinAmount.multiply(BigDecimal.valueOf(confirmedParticipants))
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal netPoolAfterEntryCut = AwardType.calculateNetPoolAfterEntryCut(joinAmount, confirmedParticipants);

        int winnersToReport = Math.min(awardType.getWinnerCount(), standings.size());
        Set<Long> winnerUserIds = new HashSet<>();
        Map<Long, String> personalPrizeByUserId = new HashMap<>();

        LeaguePayout payout = leaguePayoutRepository.findByLeagueId(league.getId()).orElse(null);
        BigDecimal totalFinalPayouts = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        List<LeaguePayoutWinner> winnerEntities = new ArrayList<>();
        StringBuilder adminWinnersBreakdown = new StringBuilder();
        StringBuilder publicWinnersList = new StringBuilder();

        for (int i = 0; i < winnersToReport; i++) {
            StandingRowDto row = standings.get(i);
            Long winnerId = row.userId();
            winnerUserIds.add(winnerId);

            BigDecimal grossAward = awardType.getAwardAmountForRank(netPoolAfterEntryCut, i);
            BigDecimal finalPayout = AwardType.calculateFinalPayoutAfterSixPercentCut(grossAward);
            totalFinalPayouts = totalFinalPayouts.add(finalPayout);

            User user = userRepository.findById(winnerId).orElse(null);
            String username = user != null ? user.getUsername() : row.teamName();
            String email = user != null ? user.getEmail() : null;
            String phone = (user != null && user.getPhoneNumber() != null && !user.getPhoneNumber().isBlank())
                    ? user.getPhoneNumber()
                    : "No phone";

            int winnerDisputed = 0;
            int winnerSuccessful = 0;
            for (Fixture f : assignedFixtures) {
                boolean involved = winnerId.equals(f.getHomeTeamId()) || winnerId.equals(f.getAwayTeamId());
                if (!involved) continue;
                MatchDispute d = disputeByFixtureId.get(f.getId());
                if (isActualDispute(d, f)) {
                    winnerDisputed++;
                } else if (f.getStatus() == MatchStatus.COMPLETED) {
                    winnerSuccessful++;
                }
            }

            boolean wasPenalized = penalizedUsers.contains(winnerId);

            winnerEntities.add(LeaguePayoutWinner.builder()
                    .rank(i + 1)
                    .userId(winnerId)
                    .username(username)
                    .teamName(row.teamName())
                    .email(email)
                    .phoneNumber(phone)
                    .grossAwardAmount(grossAward)
                    .expectedPayoutAmount(finalPayout)
                    .matchesPlayed(row.matchesPlayed())
                    .won(row.won())
                    .drawn(row.drawn())
                    .lost(row.lost())
                    .points(row.points())
                    .goalsFor(row.goalsFor())
                    .goalsAgainst(row.goalsAgainst())
                    .goalDifference(row.goalDifference())
                    .disputedMatches(winnerDisputed)
                    .successfulMatches(winnerSuccessful)
                    .wasPenalizedInLeague(wasPenalized)
                    .build());

            adminWinnersBreakdown.append(String.format(
                    "#%d %s (%s) — Payout: KES %s | Phone: %s | Email: %s | %d Pts (%dW-%dD-%dL, Clean:%d, Disputed:%d)%s%n",
                    i + 1,
                    username,
                    row.teamName(),
                    finalPayout.toPlainString(),
                    phone,
                    email != null ? email : "N/A",
                    row.points(),
                    row.won(),
                    row.drawn(),
                    row.lost(),
                    winnerSuccessful,
                    winnerDisputed,
                    wasPenalized ? " [PENALIZED]" : ""
            ));

            publicWinnersList.append(String.format(
                    "#%d %s (%s) — %d pts (%dW-%dD-%dL)%n",
                    i + 1,
                    username,
                    row.teamName(),
                    row.points(),
                    row.won(),
                    row.drawn(),
                    row.lost()
            ));

            personalPrizeByUserId.put(
                    winnerId,
                    String.format(
                            "You finished #%d and earned a net payout of KES %s (after platform cuts). "
                                    + "Admin will send payment to your registered phone (%s) and send a confirmation message.",
                            i + 1,
                            finalPayout.toPlainString(),
                            phone
                    )
            );
        }

        BigDecimal platformCutTotal = grossPool.subtract(totalFinalPayouts).setScale(2, RoundingMode.HALF_UP);

        if (payout == null) {
            payout = LeaguePayout.builder()
                    .leagueId(league.getId())
                    .leagueName(league.getName())
                    .creatorId(league.getCreatorId())
                    .creatorUsername(league.getCreatorUsername())
                    .accountCode(league.getAccountCode())
                    .participantsCount(confirmedParticipants)
                    .joinAmount(joinAmount)
                    .awardType(awardType.name())
                    .awardDistribution(awardDistribution)
                    .grossPool(grossPool)
                    .netPoolAfterEntryCut(netPoolAfterEntryCut)
                    .platformCutTotal(platformCutTotal)
                    .totalRounds(league.getTotalRounds() != null ? league.getTotalRounds() : 0)
                    .totalFixtures(totalFixtures)
                    .successfulFixtures(successfulFixtures)
                    .disputedAndSolvedFixtures(disputedAndSolvedFixtures)
                    .unresolvedDisputedFixtures(unresolvedDisputedFixtures)
                    .reshuffledFixtures(reshuffledFixtures)
                    .totalGoalsScored(totalGoalsScored)
                    .totalDisputesConfirmed(totalDisputesConfirmed)
                    .totalCheatersPenalized(penalizedUsers.size())
                    .leagueStartedAt(leagueStartedAt)
                    .leagueEndedAt(leagueEndedAt)
                    .status(LeaguePayout.PayoutStatus.PENDING_PAYMENT)
                    .leagueMarkedEnded(false)
                    .build();

            for (LeaguePayoutWinner w : winnerEntities) {
                w.setPayout(payout);
                payout.getWinners().add(w);
            }
            leaguePayoutRepository.save(payout);
        }

        applyEndOfLeagueRatingRewards(league, standings, winnerUserIds);

        String startStr = leagueStartedAt != null ? leagueStartedAt.format(SUMMARY_DATE_FMT) : "N/A";
        String endStr = leagueEndedAt.format(SUMMARY_DATE_FMT);

        String leagueSummary = String.format(
                "• Creator: %s\n"
                        + "• Teams: %d\n"
                        + "• Award Distribution: %s\n"
                        + "• Started: %s | Ended: %s\n"
                        + "• Fixtures Assigned: %d (Reshuffled: %d)\n"
                        + "• Clean / No Dispute: %d | Disputed & Solved: %d | Unresolved: %d\n"
                        + "• Total Goals Scored: %d",
                league.getCreatorUsername() != null ? league.getCreatorUsername() : "N/A",
                confirmedParticipants,
                awardDistribution,
                startStr,
                endStr,
                totalFixtures,
                reshuffledFixtures,
                successfulFixtures,
                disputedAndSolvedFixtures,
                unresolvedDisputedFixtures,
                totalGoalsScored
        );

        String adminDetails = leagueSummary
                + String.format("\n• Gross Pool: KES %s | Net Pool (post 5%%): KES %s | Platform Cut: KES %s\n\nWINNERS:\n%s",
                grossPool.toPlainString(),
                netPoolAfterEntryCut.toPlainString(),
                platformCutTotal.toPlainString(),
                adminWinnersBreakdown.toString().trim());

        // Notify Admin (user_id = 1)
        notificationService.sendLeagueCompletedAdminNotification(
                adminUserId,
                league.getId(),
                league.getName(),
                awardDistribution,
                adminDetails
        );

        // Email every participant in the league with their position, league summary, and winner(s)
        String winnersText = publicWinnersList.toString().trim();
        for (int i = 0; i < standings.size(); i++) {
            StandingRowDto row = standings.get(i);
            User u = userRepository.findById(row.userId()).orElse(null);
            if (u == null || u.getEmail() == null || u.getEmail().isBlank()) continue;

            emailService.sendLeagueCompletedParticipantEmail(
                    u.getEmail(),
                    u.getUsername(),
                    league.getName(),
                    i + 1,
                    standings.size(),
                    row.matchesPlayed(),
                    row.won(),
                    row.drawn(),
                    row.lost(),
                    row.points(),
                    row.goalsFor(),
                    row.goalsAgainst(),
                    leagueSummary,
                    winnersText,
                    personalPrizeByUserId.get(row.userId())
            );
        }
    }

    private String formatAwardDistribution(AwardType awardType) {
        String percentages = awardType.getShares().stream()
                .map(s -> s.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP) + "%")
                .collect(Collectors.joining(" / "));
        return awardType.getLabel() + " (" + percentages + ")";
    }

    private void applyEndOfLeagueRatingRewards(
            League league,
            List<StandingRowDto> standings,
            Set<Long> winnerUserIds
    ) {
        List<Fixture> allFixtures = fixtureRepository.findByLeagueIdOrderByRoundNumberAscIdAsc(league.getId());

        for (StandingRowDto row : standings) {
            Long userId = row.userId();
            if (userId == null) continue;

            boolean wasPenalizedInLeague = matchDisputeRepository
                    .existsByLeagueIdAndAnyPenalizedUserId(league.getId(), userId);
            if (wasPenalizedInLeague) {
                log.info("[FIXTURE_AUDIT] stage=LEAGUE_BONUS_BLOCKED_CHEATER leagueId={} userId={}",
                        league.getId(), userId);
                continue;
            }

            int completedForUser = 0;
            int disputedForUser = 0;

            for (Fixture f : allFixtures) {
                boolean involved = userId.equals(f.getHomeTeamId()) || userId.equals(f.getAwayTeamId());
                if (!involved) continue;

                if (f.getStatus() == MatchStatus.COMPLETED) {
                    completedForUser++;
                } else if (f.getStatus() == MatchStatus.DISPUTED) {
                    disputedForUser++;
                }
            }

            if (completedForUser > 0) {
                ratingService.applyRatingChange(
                        userId,
                        RatingService.LEAGUE_COMPLETED_BONUS,
                        "LEAGUE_COMPLETED_BONUS",
                        "LEAGUE_COMPLETED:" + league.getId() + ":" + userId
                );

                if (disputedForUser == 0) {
                    ratingService.applyRatingChange(
                            userId,
                            RatingService.CLEAN_LEAGUE_NO_DISPUTES_BONUS,
                            "CLEAN_LEAGUE_NO_DISPUTES_BONUS",
                            "CLEAN_LEAGUE:" + league.getId() + ":" + userId
                    );
                }
            }

            if (winnerUserIds.contains(userId)) {
                ratingService.applyRatingChange(
                        userId,
                        RatingService.LEAGUE_WINNER_BONUS,
                        "LEAGUE_WINNER_BONUS",
                        "LEAGUE_WINNER:" + league.getId() + ":" + userId
                );
            }
        }
    }

    @Override
    @Transactional
    public void finalizeMatchScore(Long fixtureId, int homeScore, int awayScore, MatchStatus finalStatus) {
        finalizeMatchScoreInternal(fixtureId, homeScore, awayScore, finalStatus, null);
    }

    @Override
    @Transactional
    public void finalizeMatchScore(
            Long fixtureId,
            int homeScore,
            int awayScore,
            MatchStatus finalStatus,
            Long penalizedUserId
    ) {
        finalizeMatchScoreInternal(fixtureId, homeScore, awayScore, finalStatus, penalizedUserId);
    }

    private void finalizeMatchScoreInternal(
            Long fixtureId,
            int homeScore,
            int awayScore,
            MatchStatus finalStatus,
            Long penalizedUserId
    ) {
        if (finalStatus == null) {
            throw new IllegalArgumentException("Final match status is required.");
        }

        Fixture fixture = fixtureRepository.findById(fixtureId)
                .orElseThrow(() -> new IllegalArgumentException("Fixture not found: " + fixtureId));

        if (isTerminalStatus(fixture.getStatus())) {
            log.warn("[FIXTURE_AUDIT] stage=FINALIZE_SKIP fixtureId={} currentStatus={} requestedStatus={}",
                    fixtureId, fixture.getStatus(), finalStatus);
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        fixture.setHomeScore(homeScore);
        fixture.setAwayScore(awayScore);
        fixture.setStatus(finalStatus);
        fixture.setCompletedAt(now);
        fixtureRepository.save(fixture);

        log.info("[FIXTURE_AUDIT] stage=FINALIZED fixtureId={} status={} score={}-{} penalizedUserId={}",
                fixtureId, finalStatus, homeScore, awayScore, penalizedUserId);

        updateStandingsAfterMatch(fixture);

        if (finalStatus == MatchStatus.COMPLETED) {
            rewardCleanFixtureParticipants(fixture, penalizedUserId);
        }

        checkAndCompleteLeagueIfAllFixturesFinished(fixture.getLeagueId());
    }

    @Override
    @Transactional
    public FixtureResponse submitOcrResult(Long fixtureId, Long userId, Integer homeScore, Integer awayScore) {
        if (homeScore == null || awayScore == null || homeScore < 0 || awayScore < 0) {
            throw new IllegalArgumentException("Valid non-negative home and away scores are required.");
        }

        Fixture fixture = fixtureRepository.findById(fixtureId)
                .orElseThrow(() -> new IllegalArgumentException("Fixture not found: " + fixtureId));

        if (isTerminalStatus(fixture.getStatus())) {
            throw new IllegalStateException("This match has already been finalized (" + fixture.getStatus() + ").");
        }
        if (fixture.getStatus() == MatchStatus.PENDING || fixture.getStatus() == MatchStatus.RESHUFFLED) {
            throw new IllegalStateException("This match is not currently active for result upload.");
        }

        LocalDateTime now = LocalDateTime.now();

        if (fixture.getHomeTeamId().equals(userId)) {
            fixture.setHomeOcrHomeScore(homeScore);
            fixture.setHomeOcrAwayScore(awayScore);
            fixture.setHomeOcrSubmittedAt(now);
        } else if (fixture.getAwayTeamId().equals(userId)) {
            fixture.setAwayOcrHomeScore(homeScore);
            fixture.setAwayOcrAwayScore(awayScore);
            fixture.setAwayOcrSubmittedAt(now);
        } else {
            throw new IllegalArgumentException("User " + userId + " is not a participant in fixture " + fixtureId);
        }

        if (fixture.hasBothOcrSubmissions()) {
            if (fixture.doOcrScoresMatch()) {
                fixture.setHomeScore(fixture.getHomeOcrHomeScore());
                fixture.setAwayScore(fixture.getHomeOcrAwayScore());
                fixture.setStatus(MatchStatus.COMPLETED);
                fixture.setCompletedAt(now);
                fixtureRepository.save(fixture);

                matchDisputeRepository.findByFixtureId(fixture.getId()).ifPresent(d -> {
                    if (d.getStatus() == MatchDispute.DisputeStatus.CAPTURING
                            || d.getStatus() == MatchDispute.DisputeStatus.PENDING) {
                        boolean hasPenalty = d.getPenalizedUserId() != null
                                || d.getSecondPenalizedUserId() != null
                                || d.isAutoResolved();
                        d.setStatus(hasPenalty
                                ? MatchDispute.DisputeStatus.AUTO_RESOLVED
                                : MatchDispute.DisputeStatus.COMPLETED_VERIFIED);
                        d.setResolvedHomeScore(fixture.getHomeScore());
                        d.setResolvedAwayScore(fixture.getAwayScore());
                        d.setResolutionNote(d.getStatus() == MatchDispute.DisputeStatus.AUTO_RESOLVED
                                ? "Auto-closed after valid matching OCR proofs."
                                : "Both players' OCR scores matched.");
                        d.setResolvedAt(now);
                        matchDisputeRepository.save(d);
                    }
                });

                log.info("[FIXTURE_AUDIT] stage=OCR_MATCHED fixtureId={} score={}-{}",
                        fixtureId, fixture.getHomeScore(), fixture.getAwayScore());

                updateStandingsAfterMatch(fixture);
                rewardCleanFixtureParticipants(fixture, null);
                checkAndCompleteLeagueIfAllFixturesFinished(fixture.getLeagueId());
            } else {
                fixture.setStatus(MatchStatus.DISPUTED);
                fixtureRepository.save(fixture);
                log.warn("[FIXTURE_AUDIT] stage=OCR_CONFLICT fixtureId={} homeOcr={}-{} awayOcr={}-{}",
                        fixtureId,
                        fixture.getHomeOcrHomeScore(), fixture.getHomeOcrAwayScore(),
                        fixture.getAwayOcrHomeScore(), fixture.getAwayOcrAwayScore());

                String leagueName = leagueRepository.findById(fixture.getLeagueId())
                        .map(League::getName)
                        .orElse("League #" + fixture.getLeagueId());
                String homeName = userRepository.findById(fixture.getHomeTeamId())
                        .map(User::getUsername).orElse("User #" + fixture.getHomeTeamId());
                String awayName = userRepository.findById(fixture.getAwayTeamId())
                        .map(User::getUsername).orElse("User #" + fixture.getAwayTeamId());

                boolean homeFirst = fixture.getHomeOcrSubmittedAt() != null
                        && (fixture.getAwayOcrSubmittedAt() == null
                        || !fixture.getHomeOcrSubmittedAt().isAfter(fixture.getAwayOcrSubmittedAt()));

                Long firstId = homeFirst ? fixture.getHomeTeamId() : fixture.getAwayTeamId();
                String firstName = homeFirst ? homeName : awayName;
                LocalDateTime firstAt = homeFirst ? fixture.getHomeOcrSubmittedAt() : fixture.getAwayOcrSubmittedAt();

                String homeScoreStr = fixture.getHomeOcrHomeScore() + "-" + fixture.getHomeOcrAwayScore();
                String awayScoreStr = fixture.getAwayOcrHomeScore() + "-" + fixture.getAwayOcrAwayScore();
                String summary = String.format(
                        "OCR score mismatch: %s submitted %s, while %s submitted %s.",
                        homeName, homeScoreStr, awayName, awayScoreStr
                );

                MatchDispute dispute = matchDisputeRepository.findByFixtureId(fixture.getId())
                        .orElseGet(() -> MatchDispute.builder()
                                .fixtureId(fixture.getId())
                                .leagueId(fixture.getLeagueId())
                                .leagueName(leagueName)
                                .roundNumber(fixture.getRoundNumber())
                                .homeUserId(fixture.getHomeTeamId())
                                .homeUsername(homeName)
                                .awayUserId(fixture.getAwayTeamId())
                                .awayUsername(awayName)
                                .createdAt(now)
                                .build());

                if (dispute.getFirstUploaderUserId() == null) {
                    dispute.setFirstUploaderUserId(firstId);
                    dispute.setFirstUploaderUsername(firstName);
                    dispute.setFirstUploadedAt(firstAt);
                }
                dispute.setHomeOcrScore(homeScoreStr);
                dispute.setHomeUploadedAt(fixture.getHomeOcrSubmittedAt());
                dispute.setAwayOcrScore(awayScoreStr);
                dispute.setAwayUploadedAt(fixture.getAwayOcrSubmittedAt());
                dispute.setStatus(MatchDispute.DisputeStatus.PENDING);
                dispute.setDisputeCauseCode("SCORE_MISMATCH");
                dispute.setDisputeSummary(summary);
                matchDisputeRepository.save(dispute);

                notificationService.sendMatchDisputedAdminNotification(
                        adminUserId,
                        fixture.getId(),
                        leagueName,
                        "SCORE_MISMATCH",
                        "Date: " + now + "\nLeague: " + leagueName
                                + " | Round " + fixture.getRoundNumber()
                                + " | Fixture #" + fixture.getId()
                                + "\nPlayers: " + homeName + " vs " + awayName
                                + "\nFirst Uploader: " + firstName + " at " + firstAt
                                + "\n" + summary
                );
            }
        } else {
            fixtureRepository.save(fixture);
        }

        Map<Long, LeagueParticipant> participantMap = getParticipantMap(fixture.getLeagueId());
        return mapFixtureToResponse(fixture, participantMap, null);
    }

    private void rewardCleanFixtureParticipants(Fixture fixture, Long explicitPenalizedUserId) {
        Long homeId = fixture.getHomeTeamId();
        Long awayId = fixture.getAwayTeamId();

        if (homeId != null && !isPenalizedForFixture(fixture.getId(), homeId, explicitPenalizedUserId)) {
            ratingService.applyRatingChange(
                    homeId,
                    RatingService.CLEAN_FIXTURE_BONUS,
                    "CLEAN_FIXTURE_BONUS",
                    "CLEAN_FIXTURE:" + fixture.getId() + ":" + homeId
            );
        }

        if (awayId != null && !isPenalizedForFixture(fixture.getId(), awayId, explicitPenalizedUserId)) {
            ratingService.applyRatingChange(
                    awayId,
                    RatingService.CLEAN_FIXTURE_BONUS,
                    "CLEAN_FIXTURE_BONUS",
                    "CLEAN_FIXTURE:" + fixture.getId() + ":" + awayId
            );
        }
    }

    private boolean isPenalizedForFixture(Long fixtureId, Long userId, Long explicitPenalizedUserId) {
        if (userId == null) return false;
        if (userId.equals(explicitPenalizedUserId)) return true;
        return matchDisputeRepository.existsByFixtureIdAndAnyPenalizedUserId(fixtureId, userId);
    }

    private void updateStandingsAfterMatch(Fixture fixture) {
        if (fixture.getId() != null && !standingsAppliedFixtures.add(fixture.getId())) {
            log.warn("[FIXTURE_AUDIT] stage=STANDINGS_SKIP_DUP fixtureId={}", fixture.getId());
            return;
        }

        LeagueParticipant home = participantRepository
                .findByLeagueIdAndUserId(fixture.getLeagueId(), fixture.getHomeTeamId())
                .orElseThrow(() -> new IllegalStateException("Home participant missing in league"));

        LeagueParticipant away = participantRepository
                .findByLeagueIdAndUserId(fixture.getLeagueId(), fixture.getAwayTeamId())
                .orElseThrow(() -> new IllegalStateException("Away participant missing in league"));

        int hg = fixture.getHomeScore();
        int ag = fixture.getAwayScore();

        home.setMatchesPlayed(home.getMatchesPlayed() + 1);
        home.setGoalsFor(home.getGoalsFor() + hg);
        home.setGoalsAgainst(home.getGoalsAgainst() + ag);
        home.recalculateGoalDifference();

        away.setMatchesPlayed(away.getMatchesPlayed() + 1);
        away.setGoalsFor(away.getGoalsFor() + ag);
        away.setGoalsAgainst(away.getGoalsAgainst() + hg);
        away.recalculateGoalDifference();

        if (hg > ag) {
            home.setWon(home.getWon() + 1);
            home.setPoints(home.getPoints() + 3);
            away.setLost(away.getLost() + 1);
        } else if (hg < ag) {
            away.setWon(away.getWon() + 1);
            away.setPoints(away.getPoints() + 3);
            home.setLost(home.getLost() + 1);
        } else {
            home.setDrawn(home.getDrawn() + 1);
            home.setPoints(home.getPoints() + 1);
            away.setDrawn(away.getDrawn() + 1);
            away.setPoints(away.getPoints() + 1);
        }

        home.setForm(computeLastFiveForm(fixture.getLeagueId(), home.getUserId()));
        away.setForm(computeLastFiveForm(fixture.getLeagueId(), away.getUserId()));

        participantRepository.save(home);
        participantRepository.save(away);
    }

    private String computeLastFiveForm(Long leagueId, Long teamUserId) {
        List<Fixture> recentFive = fixtureRepository.findRecentCompletedByTeam(
                leagueId,
                teamUserId,
                PageRequest.of(0, 5)
        );

        Collections.reverse(recentFive);

        StringBuilder sb = new StringBuilder();
        for (Fixture f : recentFive) {
            boolean isHome = f.getHomeTeamId().equals(teamUserId);
            int myGoals = isHome ? f.getHomeScore() : f.getAwayScore();
            int oppGoals = isHome ? f.getAwayScore() : f.getHomeScore();

            if (myGoals > oppGoals) {
                sb.append('W');
            } else if (myGoals < oppGoals) {
                sb.append('L');
            } else {
                sb.append('D');
            }
        }
        return sb.toString();
    }

    @Override
    @Transactional(readOnly = true)
    public List<StandingRowDto> getLeagueStandings(Long leagueId) {
        List<LeagueParticipant> rows = participantRepository
                .findByLeagueIdOrderByPointsDescGoalDifferenceDescGoalsForDescTeamNameAsc(leagueId);

        List<StandingRowDto> table = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            LeagueParticipant p = rows.get(i);
            table.add(new StandingRowDto(
                    i + 1,
                    p.getId(),
                    p.getUserId(),
                    p.getLogoUrl(),
                    p.getTeamName(),
                    p.getMatchesPlayed(),
                    p.getWon(),
                    p.getDrawn(),
                    p.getLost(),
                    p.getGoalsFor(),
                    p.getGoalsAgainst(),
                    p.getGoalDifference(),
                    p.getPoints(),
                    p.getForm()
            ));
        }
        return table;
    }

    @Override
    @Transactional
    public void forceCompleteLeague(Long leagueId) {
        League league = leagueRepository.findById(leagueId)
                .orElseThrow(() -> new IllegalArgumentException("League not found: " + leagueId));

        if (league.getStatus() == LeagueStatus.COMPLETED) {
            return;
        }

        List<Fixture> fixtures = fixtureRepository.findByLeagueIdOrderByRoundNumberAscIdAsc(leagueId);
        for (Fixture f : fixtures) {
            if (isPlayableStatus(f.getStatus())) {
                if (f.getHomeScore() != null && f.getAwayScore() != null) {
                    f.setStatus(MatchStatus.COMPLETED);
                    if (f.getCompletedAt() == null) {
                        f.setCompletedAt(LocalDateTime.now());
                    }
                    updateStandingsAfterMatch(f);
                }
            }
        }
        fixtureRepository.saveAll(fixtures);

        completeLeagueAndNotifyAdmin(league);
    }

    @Override
    @Transactional(readOnly = true)
    public List<FixtureResponse> getUpcomingFixtures(Long leagueId) {
        Map<Long, LeagueParticipant> participantMap = getParticipantMap(leagueId);
        Map<Long, MatchDispute> disputeMap = getDisputeMap(leagueId);
        List<Fixture> upcoming = fixtureRepository.findByLeagueIdAndStatusInOrderByRoundNumberAscIdAsc(
                leagueId,
                List.of(MatchStatus.ACTIVE, MatchStatus.DISPUTED, MatchStatus.PENDING)
        );
        return upcoming.stream()
                .map(f -> mapFixtureToResponse(f, participantMap, disputeMap.get(f.getId())))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<FixtureResponse> getCompletedResults(Long leagueId) {
        Map<Long, LeagueParticipant> participantMap = getParticipantMap(leagueId);
        Map<Long, MatchDispute> disputeMap = getDisputeMap(leagueId);
        List<Fixture> completed = fixtureRepository.findByLeagueIdAndStatusOrderByCompletedAtDescIdDesc(
                leagueId,
                MatchStatus.COMPLETED
        );
        return completed.stream()
                .map(f -> mapFixtureToResponse(f, participantMap, disputeMap.get(f.getId())))
                .collect(Collectors.toList());
    }

    private Map<Long, MatchDispute> getDisputeMap(Long leagueId) {
        List<MatchDispute> disputes = matchDisputeRepository.findByLeagueId(leagueId);
        if (disputes == null || disputes.isEmpty()) {
            return Collections.emptyMap();
        }
        return disputes.stream()
                .filter(d -> d.getFixtureId() != null)
                .collect(Collectors.toMap(
                        MatchDispute::getFixtureId,
                        Function.identity(),
                        (a, b) -> b
                ));
    }

    private boolean isHistoricalDispute(MatchDispute d, Fixture f) {
        if (f.getStatus() == MatchStatus.DISPUTED) {
            return true;
        }
        if (d == null) {
            return false;
        }
        if (d.isAutoResolved()
                || d.getPenalizedUserId() != null
                || d.getSecondPenalizedUserId() != null) {
            return true;
        }
        MatchDispute.DisputeStatus st = d.getStatus();
        return st == MatchDispute.DisputeStatus.PENDING
                || st == MatchDispute.DisputeStatus.RESOLVED
                || st == MatchDispute.DisputeStatus.AUTO_RESOLVED
                || st == MatchDispute.DisputeStatus.WAITING_RESHUFFLE;
    }

    private Map<Long, LeagueParticipant> getParticipantMap(Long leagueId) {
        return participantRepository.findByLeagueIdOrderByIdAsc(leagueId)
                .stream()
                .collect(Collectors.toMap(LeagueParticipant::getUserId, Function.identity()));
    }

    private FixtureResponse mapFixtureToResponse(
            Fixture f,
            Map<Long, LeagueParticipant> participants,
            MatchDispute dispute
    ) {
        LeagueParticipant home = participants.get(f.getHomeTeamId());
        LeagueParticipant away = participants.get(f.getAwayTeamId());

        boolean hadDispute = isHistoricalDispute(dispute, f);
        String disputeStatus = (hadDispute && dispute != null && dispute.getStatus() != null)
                ? dispute.getStatus().name()
                : (hadDispute ? "DISPUTED" : null);

        return new FixtureResponse(
                f.getId(),
                f.getLeagueId(),
                f.getRoundNumber(),
                f.getLeg(),
                f.getHomeTeamId(),
                home != null ? home.getTeamName() : "Team " + f.getHomeTeamId(),
                home != null ? home.getLogoUrl() : null,
                f.getAwayTeamId(),
                away != null ? away.getTeamName() : "Team " + f.getAwayTeamId(),
                away != null ? away.getLogoUrl() : null,
                f.getHomeScore(),
                f.getAwayScore(),
                f.getStatus().name(),
                f.isReshuffled(),
                f.getRoundDeadline(),
                f.getCompletedAt(),
                f.getHomeOcrHomeScore() != null,
                f.getAwayOcrHomeScore() != null,
                hadDispute,
                disputeStatus
        );
    }
}