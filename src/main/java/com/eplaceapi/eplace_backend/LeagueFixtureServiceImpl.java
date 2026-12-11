package com.eplaceapi.eplace_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class LeagueFixtureServiceImpl implements LeagueFixtureService {

    private static final int ROUND_DURATION_HOURS = 6;

    private final LeagueRepository leagueRepository;
    private final LeagueParticipantRepository participantRepository;
    private final FixtureRepository fixtureRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final Long adminUserId;

    public LeagueFixtureServiceImpl(
            LeagueRepository leagueRepository,
            LeagueParticipantRepository participantRepository,
            FixtureRepository fixtureRepository,
            UserRepository userRepository,
            NotificationService notificationService,
            @Value("${eplace.admin.user-id:1}") Long adminUserId
    ) {
        this.leagueRepository = leagueRepository;
        this.participantRepository = participantRepository;
        this.fixtureRepository = fixtureRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
        this.adminUserId = adminUserId;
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

        boolean allCompleted = allFixtures.stream()
                .allMatch(f -> f.getStatus() == MatchStatus.COMPLETED);

        if (allCompleted) {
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
                advanceLeagueRound(league.getId());
            }
        }
    }

    @Override
    @Transactional
    public void advanceLeagueRound(Long leagueId) {
        League league = leagueRepository.findById(leagueId)
                .orElseThrow(() -> new IllegalArgumentException("League not found: " + leagueId));

        if (league.getStatus() != LeagueStatus.ONGOING) {
            return;
        }

        int closingRound = league.getCurrentRound();
        int totalRounds = league.getTotalRounds();
        int roundsPerLeg = Math.max(1, totalRounds / 2);
        int closingLeg = (closingRound <= roundsPerLeg) ? 1 : 2;
        LocalDateTime now = LocalDateTime.now();

        List<Fixture> allLeagueFixtures = fixtureRepository.findByLeagueIdOrderByRoundNumberAscIdAsc(leagueId);
        boolean hasRemainingMatches = allLeagueFixtures.stream()
                .anyMatch(f -> f.getStatus() == MatchStatus.ACTIVE
                        || f.getStatus() == MatchStatus.PENDING
                        || f.getStatus() == MatchStatus.DISPUTED);

        if (!allLeagueFixtures.isEmpty() && !hasRemainingMatches) {
            completeLeagueAndNotifyAdmin(league);
            return;
        }

        List<Fixture> closingFixtures = fixtureRepository.findByLeagueIdAndRoundNumber(leagueId, closingRound);

        Set<Long> unplayedTeams = new LinkedHashSet<>();

        for (Fixture f : closingFixtures) {
            if (f.getStatus() == MatchStatus.ACTIVE || f.getStatus() == MatchStatus.DISPUTED) {
                unplayedTeams.add(f.getHomeTeamId());
                unplayedTeams.add(f.getAwayTeamId());
                f.setStatus(MatchStatus.RESHUFFLED);
            }
        }
        fixtureRepository.saveAll(closingFixtures);

        int nextRound = closingRound + 1;

        if (nextRound > totalRounds) {
            if (unplayedTeams.size() >= 2) {
                int catchUpRound = totalRounds + 1;
                league.setTotalRounds(catchUpRound);
                scheduleReshuffledPairs(leagueId, catchUpRound, closingLeg, new ArrayList<>(unplayedTeams), now);
                league.setCurrentRound(catchUpRound);
                league.setCurrentRoundDeadline(now.plusHours(ROUND_DURATION_HOURS));
                leagueRepository.save(league);
            } else {
                completeLeagueAndNotifyAdmin(league);
            }
            return;
        }

        int nextLeg = (nextRound <= roundsPerLeg) ? 1 : 2;
        LocalDateTime nextDeadline = now.plusHours(ROUND_DURATION_HOURS);

        List<Fixture> nextRoundFixtures = fixtureRepository.findByLeagueIdAndRoundNumber(leagueId, nextRound);

        Set<Long> teamsToReshuffle = new LinkedHashSet<>();

        for (Fixture nextFix : nextRoundFixtures) {
            if (nextFix.getStatus() != MatchStatus.PENDING) {
                continue;
            }

            Long home = nextFix.getHomeTeamId();
            Long away = nextFix.getAwayTeamId();
            boolean homeUnplayed = unplayedTeams.contains(home);
            boolean awayUnplayed = unplayedTeams.contains(away);

            if (homeUnplayed && awayUnplayed) {
                teamsToReshuffle.add(home);
                teamsToReshuffle.add(away);
                nextFix.setStatus(MatchStatus.RESHUFFLED);
            } else {
                nextFix.setStatus(MatchStatus.ACTIVE);
                nextFix.setTimerStartedAt(now);
                nextFix.setRoundDeadline(nextDeadline);
            }
        }

        for (Long teamId : unplayedTeams) {
            boolean hasActiveNextMatch = nextRoundFixtures.stream()
                    .anyMatch(f -> f.getStatus() == MatchStatus.ACTIVE
                            && (f.getHomeTeamId().equals(teamId) || f.getAwayTeamId().equals(teamId)));
            if (!hasActiveNextMatch) {
                teamsToReshuffle.add(teamId);
            }
        }

        fixtureRepository.saveAll(nextRoundFixtures);

        if (teamsToReshuffle.size() >= 2) {
            scheduleReshuffledPairs(leagueId, nextRound, nextLeg, new ArrayList<>(teamsToReshuffle), now);
        }

        league.setCurrentRound(nextRound);
        league.setCurrentRoundDeadline(nextDeadline);
        leagueRepository.save(league);
    }

    private void completeLeagueAndNotifyAdmin(League league) {
        if (league.getStatus() == LeagueStatus.COMPLETED) {
            return;
        }

        league.setStatus(LeagueStatus.COMPLETED);
        league.setCurrentRoundDeadline(null);
        leagueRepository.save(league);

        List<StandingRowDto> standings = getLeagueStandings(league.getId());
        AwardType awardType = league.getAwardType() != null ? league.getAwardType() : AwardType.FIRST_ONLY;
        int confirmedParticipants = league.getCurrentTeams() != null && league.getCurrentTeams() > 0
                ? league.getCurrentTeams()
                : standings.size();

        BigDecimal netPoolAfterEntryCut = AwardType.calculateNetPoolAfterEntryCut(
                league.getJoinAmount(),
                confirmedParticipants
        );

        int winnersToReport = Math.min(awardType.getWinnerCount(), standings.size());
        StringBuilder details = new StringBuilder();
        details.append("League: ").append(league.getName())
                .append(" | Award Type: ").append(awardType.getLabel())
                .append(" (").append(awardType.name()).append(")\n");

        for (int i = 0; i < winnersToReport; i++) {
            StandingRowDto row = standings.get(i);
            BigDecimal awardAmount = awardType.getAwardAmountForRank(netPoolAfterEntryCut, i);
            BigDecimal finalPayout = AwardType.calculateFinalPayoutAfterSixPercentCut(awardAmount);
            String phone = userRepository.findById(row.userId())
                    .map(u -> u.getPhoneNumber() != null && !u.getPhoneNumber().isBlank()
                            ? u.getPhoneNumber()
                            : "No phone")
                    .orElse("Unknown user");

            details.append(String.format(
                    "#%d %s — Final Payout: KES %s — Phone: %s%n",
                    i + 1,
                    row.teamName(),
                    finalPayout.toPlainString(),
                    phone
            ));
        }

        notificationService.sendLeagueCompletedAdminNotification(
                adminUserId,
                league.getId(),
                league.getName(),
                awardType.getLabel() + " (" + awardType.name() + ")",
                details.toString().trim()
        );


    }

    private void scheduleReshuffledPairs(
            Long leagueId,
            int roundNumber,
            int leg,
            List<Long> pool,
            LocalDateTime now
    ) {
        Collections.shuffle(pool);
        Set<Long> paired = new HashSet<>();
        LocalDateTime deadline = now.plusHours(ROUND_DURATION_HOURS);
        List<Fixture> allLeagueFixtures = fixtureRepository.findByLeagueIdOrderByRoundNumberAscIdAsc(leagueId);

        for (int i = 0; i < pool.size(); i++) {
            Long teamA = pool.get(i);
            if (paired.contains(teamA)) {
                continue;
            }

            for (int j = i + 1; j < pool.size(); j++) {
                Long teamB = pool.get(j);
                if (paired.contains(teamB)) {
                    continue;
                }

                boolean alreadyPlayedInLeg = fixtureRepository.haveTeamsPlayedInLeg(leagueId, leg, teamA, teamB);
                if (alreadyPlayedInLeg) {
                    continue;
                }

                Long homeId = teamA;
                Long awayId = teamB;

                for (Fixture futureFix : allLeagueFixtures) {
                    if (futureFix.getLeg() == leg
                            && futureFix.getStatus() == MatchStatus.PENDING
                            && ((futureFix.getHomeTeamId().equals(teamA) && futureFix.getAwayTeamId().equals(teamB))
                            || (futureFix.getHomeTeamId().equals(teamB) && futureFix.getAwayTeamId().equals(teamA)))) {
                        homeId = futureFix.getHomeTeamId();
                        awayId = futureFix.getAwayTeamId();
                        futureFix.setStatus(MatchStatus.RESHUFFLED);
                        fixtureRepository.save(futureFix);
                        break;
                    }
                }

                Fixture reshuffledMatch = Fixture.builder()
                        .leagueId(leagueId)
                        .roundNumber(roundNumber)
                        .leg(leg)
                        .homeTeamId(homeId)
                        .awayTeamId(awayId)
                        .status(MatchStatus.ACTIVE)
                        .timerStartedAt(now)
                        .roundDeadline(deadline)
                        .reshuffled(true)
                        .build();

                fixtureRepository.save(reshuffledMatch);
                paired.add(teamA);
                paired.add(teamB);
                break;
            }
        }
    }

    @Override
    @Transactional
    public void finalizeMatchScore(Long fixtureId, int homeScore, int awayScore, MatchStatus finalStatus) {
        Fixture fixture = fixtureRepository.findById(fixtureId)
                .orElseThrow(() -> new IllegalArgumentException("Fixture not found: " + fixtureId));

        if (fixture.getStatus() == MatchStatus.COMPLETED) {
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        fixture.setHomeScore(homeScore);
        fixture.setAwayScore(awayScore);
        fixture.setStatus(finalStatus);
        fixture.setCompletedAt(now);
        fixtureRepository.save(fixture);

        updateStandingsAfterMatch(fixture);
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

        if (fixture.getStatus() == MatchStatus.COMPLETED) {
            throw new IllegalStateException("This match has already been verified and completed.");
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

                updateStandingsAfterMatch(fixture);
                checkAndCompleteLeagueIfAllFixturesFinished(fixture.getLeagueId());
            } else {
                fixture.setStatus(MatchStatus.DISPUTED);
                fixtureRepository.save(fixture);
            }
        } else {
            fixtureRepository.save(fixture);
        }

        Map<Long, LeagueParticipant> participantMap = getParticipantMap(fixture.getLeagueId());
        return mapFixtureToResponse(fixture, participantMap);
    }

    private void updateStandingsAfterMatch(Fixture fixture) {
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
            if (f.getStatus() == MatchStatus.ACTIVE || f.getStatus() == MatchStatus.PENDING || f.getStatus() == MatchStatus.DISPUTED) {
                if (f.getHomeScore() != null && f.getAwayScore() != null) {
                    f.setStatus(MatchStatus.COMPLETED);
                    if (f.getCompletedAt() == null) {
                        f.setCompletedAt(LocalDateTime.now());
                    }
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
        List<Fixture> upcoming = fixtureRepository.findByLeagueIdAndStatusInOrderByRoundNumberAscIdAsc(
                leagueId,
                List.of(MatchStatus.ACTIVE, MatchStatus.DISPUTED, MatchStatus.PENDING)
        );
        return upcoming.stream()
                .map(f -> mapFixtureToResponse(f, participantMap))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<FixtureResponse> getCompletedResults(Long leagueId) {
        Map<Long, LeagueParticipant> participantMap = getParticipantMap(leagueId);
        List<Fixture> completed = fixtureRepository.findByLeagueIdAndStatusOrderByCompletedAtDescIdDesc(
                leagueId,
                MatchStatus.COMPLETED
        );
        return completed.stream()
                .map(f -> mapFixtureToResponse(f, participantMap))
                .collect(Collectors.toList());
    }

    private Map<Long, LeagueParticipant> getParticipantMap(Long leagueId) {
        return participantRepository.findByLeagueIdOrderByIdAsc(leagueId)
                .stream()
                .collect(Collectors.toMap(LeagueParticipant::getUserId, Function.identity()));
    }

    private FixtureResponse mapFixtureToResponse(Fixture f, Map<Long, LeagueParticipant> participants) {
        LeagueParticipant home = participants.get(f.getHomeTeamId());
        LeagueParticipant away = participants.get(f.getAwayTeamId());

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
                f.getAwayOcrHomeScore() != null
        );
    }
}