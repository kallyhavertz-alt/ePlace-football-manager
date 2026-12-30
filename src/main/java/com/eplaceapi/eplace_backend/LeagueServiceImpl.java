package com.eplaceapi.eplace_backend;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class LeagueServiceImpl implements LeagueService {

    private static final DateTimeFormatter DASHBOARD_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final LeagueRepository leagueRepository;
    private final UserRepository userRepository;
    private final UserProfileRepository userProfileRepository;
    private final MatchDisputeRepository matchDisputeRepository;
    private final LeagueParticipantRepository participantRepository;
    private final LeagueJoinRequestRepository joinRequestRepository;
    private final LeagueFixtureService leagueFixtureService;
    private final FixtureRepository fixtureRepository;
    private final MatchSessionRepository matchSessionRepository;
    private final LeaguePayoutRepository leaguePayoutRepository;
    private final RatingService ratingService;
    private final EmailService emailService;
    private final NotificationService notificationService;

    public LeagueServiceImpl(
            LeagueRepository leagueRepository,
            UserRepository userRepository,
            UserProfileRepository userProfileRepository,
            MatchDisputeRepository matchDisputeRepository,
            LeagueParticipantRepository participantRepository,
            LeagueJoinRequestRepository joinRequestRepository,
            LeagueFixtureService leagueFixtureService,
            FixtureRepository fixtureRepository,
            MatchSessionRepository matchSessionRepository,
            LeaguePayoutRepository leaguePayoutRepository,
            RatingService ratingService,
            EmailService emailService,
            NotificationService notificationService
    ) {
        this.leagueRepository = leagueRepository;
        this.userRepository = userRepository;
        this.userProfileRepository = userProfileRepository;
        this.matchDisputeRepository = matchDisputeRepository;
        this.participantRepository = participantRepository;
        this.joinRequestRepository = joinRequestRepository;
        this.leagueFixtureService = leagueFixtureService;
        this.fixtureRepository = fixtureRepository;
        this.matchSessionRepository = matchSessionRepository;
        this.leaguePayoutRepository = leaguePayoutRepository;
        this.ratingService = ratingService;
        this.emailService = emailService;
        this.notificationService = notificationService;
    }

    private boolean isAllowedLeagueImageUrl(String url) {
        if (url.contains("..")) return false;
        if (url.startsWith("/uploads/")) return true;
        return url.startsWith("https://") || url.startsWith("http://");
    }

    @Override
    @Transactional
    public LeagueResponse createLeague(LeagueCreateRequest request, Long creatorId) {
        User creator = userRepository.findById(creatorId)
                .orElseThrow(() -> new IllegalArgumentException("User not found with id: " + creatorId));

        if (!creator.isVerified()) {
            throw new IllegalStateException("You must verify your email before creating a league.");
        }

        ratingService.validateCanCreateLeague(creatorId);

        Integer minRating = request.minimumRating();
        if (minRating != null && (minRating < 0 || minRating > 100)) {
            throw new IllegalArgumentException("Minimum rating must be between 0 and 100.");
        }

        League league = new League();
        league.setName(request.name().trim());
        league.setAccountCode(request.accountCode().trim());
        league.setCreatorId(creatorId);
        league.setCreatorUsername(creator.getUsername());
        league.setJoinAmount(request.joinAmount());
        league.setMinimumRating(minRating);
        league.setMaxTeams(request.maxTeams());
        league.setCurrentTeams(1);
        league.setAwardType(request.awardType());
        league.setStatus(LeagueStatus.PENDING_APPROVAL);

        String leagueImageUrl = request.leagueImageUrl();
        if (leagueImageUrl != null && !leagueImageUrl.isBlank()) {
            String normalizedUrl = leagueImageUrl.trim();
            if (!isAllowedLeagueImageUrl(normalizedUrl)) {
                throw new IllegalArgumentException("Invalid league image URL.");
            }
            league.setLeagueImageUrl(normalizedUrl);
        }

        League savedLeague = leagueRepository.save(league);

        emailService.sendAdminLeagueNotification(
                savedLeague.getCreatorUsername(),
                savedLeague.getName(),
                savedLeague.getJoinAmount().toString(),
                savedLeague.getAccountCode()
        );

        return mapToResponse(savedLeague);
    }

    @Override
    @Transactional
    public LeagueResponse joinLeague(Long leagueId, JoinLeagueRequest request, Long userId) {
        League league = leagueRepository.findById(leagueId)
                .orElseThrow(() -> new IllegalArgumentException("League not found with ID: " + leagueId));

        if (league.getCurrentTeams() >= league.getMaxTeams()) {
            throw new IllegalStateException("League is full!");
        }

        if (league.getCreatorId() != null && league.getCreatorId().equals(userId)) {
            throw new IllegalArgumentException("You cannot join a league that you created.");
        }

        if (participantRepository.existsByLeagueIdAndUserId(leagueId, userId)) {
            throw new IllegalStateException("You are already a participant in this league.");
        }

        boolean alreadyRequested = joinRequestRepository.existsByLeagueIdAndUserIdAndStatusIn(
                leagueId,
                userId,
                List.of(JoinRequestStatus.PENDING, JoinRequestStatus.APPROVED)
        );
        if (alreadyRequested) {
            throw new IllegalStateException("You already have a pending or approved join request for this league.");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found with ID: " + userId));

        if (!user.isVerified()) {
            throw new IllegalStateException("You must verify your email before joining a league.");
        }

        ratingService.validateCanJoinLeague(userId, league);

        String teamName = (request.username() != null && !request.username().isBlank())
                ? request.username().trim()
                : user.getUsername();

        LeagueJoinRequest joinRequest = LeagueJoinRequest.builder()
                .leagueId(leagueId)
                .userId(userId)
                .username(teamName)
                .accountCode(request.accountCode().trim())
                .status(JoinRequestStatus.PENDING)
                .build();
        joinRequestRepository.save(joinRequest);

        emailService.sendAdminJoinNotification(
                teamName,
                league.getName(),
                league.getJoinAmount().toString(),
                request.accountCode().trim()
        );

        return mapToResponse(league);
    }

    @Override
    @Transactional(readOnly = true)
    public LeagueResponse getLeagueById(Long id) {
        League league = leagueRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("League not found with ID: " + id));
        return mapToResponse(league);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeagueResponse> searchLeaguesByName(String name) {
        return leagueRepository.findByNameContainingIgnoreCase(name)
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeagueResponse> getAllLeagues() {
        return leagueRepository.findAll()
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeagueResponse> getActiveLeagues() {
        return leagueRepository.findByStatusInOrderByCreatedAtDesc(
                        List.of(LeagueStatus.ACTIVE, LeagueStatus.ONGOING)
                )
                .stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<PendingAdminRequestDto> getPendingAdminRequests() {
        List<PendingAdminRequestDto> result = leagueRepository
                .findByStatusOrderByCreatedAtDesc(LeagueStatus.PENDING_APPROVAL)
                .stream()
                .map(league -> new PendingAdminRequestDto(
                        "req_" + league.getId(),
                        "CREATE",
                        initials(league.getCreatorUsername()),
                        league.getCreatorUsername(),
                        league.getName(),
                        league.getJoinAmount()
                ))
                .collect(Collectors.toList());

        List<LeagueJoinRequest> pendingJoins = joinRequestRepository
                .findByStatusOrderByCreatedAtDesc(JoinRequestStatus.PENDING);

        for (LeagueJoinRequest jr : pendingJoins) {
            leagueRepository.findById(jr.getLeagueId()).ifPresent(league -> result.add(
                    new PendingAdminRequestDto(
                            "req_join_" + jr.getId(),
                            "JOIN",
                            initials(jr.getUsername()),
                            jr.getUsername(),
                            league.getName(),
                            league.getJoinAmount()
                    )
            ));
        }

        return result;
    }

    @Override
    @Transactional
    public LeagueResponse approveLeague(Long id) {
        League league = leagueRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("League not found with ID: " + id));

        enrollParticipantIfMissing(league.getId(), league.getCreatorId(), league.getCreatorUsername());
        participantRepository.flush();

        league.setStatus(LeagueStatus.ACTIVE);
        int currentCount = (int) participantRepository.countByLeagueId(league.getId());
        league.setCurrentTeams(currentCount);
        League approvedLeague = leagueRepository.save(league);

        if (approvedLeague.getMaxTeams() != null && currentCount >= approvedLeague.getMaxTeams()) {
            rewardCreatorForFullLeague(approvedLeague);
        }

        notificationService.sendApprovalNotification(
                approvedLeague.getCreatorId(),
                approvedLeague.getCreatorUsername(),
                approvedLeague.getName(),
                approvedLeague.getJoinAmount(),
                true
        );

        return mapToResponse(approvedLeague);
    }

    @Override
    public void rejectLeague(Long id) {
        League league = leagueRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("League not found with ID: " + id));

        league.setStatus(LeagueStatus.REJECTED);
        leagueRepository.save(league);

        notificationService.sendRejectionNotification(
                league.getCreatorId(),
                league.getCreatorUsername(),
                league.getName(),
                league.getJoinAmount(),
                true
        );
    }

    @Override
    @Transactional
    public LeagueResponse approveJoinRequest(Long joinRequestId) {
        LeagueJoinRequest joinRequest = joinRequestRepository.findById(joinRequestId)
                .orElseThrow(() -> new IllegalArgumentException("Join request not found with ID: " + joinRequestId));

        if (joinRequest.getStatus() == JoinRequestStatus.APPROVED) {
            League existingLeague = leagueRepository.findById(joinRequest.getLeagueId())
                    .orElseThrow(() -> new IllegalArgumentException("League not found with ID: " + joinRequest.getLeagueId()));
            return mapToResponse(existingLeague);
        }

        League league = leagueRepository.findById(joinRequest.getLeagueId())
                .orElseThrow(() -> new IllegalArgumentException("League not found with ID: " + joinRequest.getLeagueId()));

        if (league.getCurrentTeams() >= league.getMaxTeams()) {
            throw new IllegalStateException("League has already reached maximum capacity.");
        }

        ratingService.validateCanJoinLeague(joinRequest.getUserId(), league);

        joinRequest.setStatus(JoinRequestStatus.APPROVED);
        joinRequestRepository.save(joinRequest);

        enrollParticipantIfMissing(league.getId(), joinRequest.getUserId(), joinRequest.getUsername());

        int updatedCount = (int) participantRepository.countByLeagueId(league.getId());
        league.setCurrentTeams(updatedCount);

        if (updatedCount >= league.getMaxTeams()) {
            rewardCreatorForFullLeague(league);
            leagueFixtureService.generateDoubleRoundRobinFixtures(league);

            int totalTeams = league.getMaxTeams();
            int totalRounds = totalTeams > 1 ? (totalTeams - 1) * 2 : 0;

            if (league.getCreatorId() != null) {
                notificationService.sendLeagueFullHostNotification(
                        league.getCreatorId(),
                        league.getCreatorUsername(),
                        league.getName(),
                        totalTeams,
                        totalRounds
                );
            }

            participantRepository.findByLeagueId(league.getId())
                    .orElseGet(List::of)
                    .stream()
                    .map(LeagueParticipant::getUserId)
                    .filter(uid -> uid != null && !uid.equals(league.getCreatorId()))
                    .distinct()
                    .forEach(participantUserId ->
                            notificationService.sendLeagueStartedParticipantNotification(
                                    participantUserId,
                                    league.getName(),
                                    totalTeams,
                                    totalRounds
                            )
                    );
        } else {
            leagueRepository.save(league);
        }

        notificationService.sendApprovalNotification(
                joinRequest.getUserId(),
                joinRequest.getUsername(),
                league.getName(),
                league.getJoinAmount(),
                false
        );

        return mapToResponse(leagueRepository.findById(league.getId()).orElse(league));
    }

    @Override
    @Transactional
    public void rejectJoinRequest(Long joinRequestId) {
        LeagueJoinRequest joinRequest = joinRequestRepository.findById(joinRequestId)
                .orElseThrow(() -> new IllegalArgumentException("Join request not found with ID: " + joinRequestId));

        joinRequest.setStatus(JoinRequestStatus.REJECTED);
        joinRequestRepository.save(joinRequest);

        League league = leagueRepository.findById(joinRequest.getLeagueId())
                .orElseThrow(() -> new IllegalArgumentException("League not found with ID: " + joinRequest.getLeagueId()));

        notificationService.sendRejectionNotification(
                joinRequest.getUserId(),
                joinRequest.getUsername(),
                league.getName(),
                league.getJoinAmount(),
                false
        );
    }

    private void rewardCreatorForFullLeague(League league) {
        if (league.getCreatorId() == null) return;
        ratingService.applyRatingChange(
                league.getCreatorId(),
                RatingService.LEAGUE_FULL_CREATOR_BONUS,
                "LEAGUE_FULL_CREATOR_BONUS",
                "LEAGUE_FULL:" + league.getId() + ":CREATOR:" + league.getCreatorId()
        );
    }

    private void enrollParticipantIfMissing(Long leagueId, Long userId, String preferredTeamName) {
        if (participantRepository.existsByLeagueIdAndUserId(leagueId, userId)) return;

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found with ID: " + userId));

        String logoUrl = userProfileRepository.findByUserId(userId)
                .map(UserProfile::getProfilePictureUrl)
                .orElse(null);

        String teamName = (preferredTeamName != null && !preferredTeamName.isBlank())
                ? preferredTeamName.trim()
                : user.getUsername();

        participantRepository.save(LeagueParticipant.builder()
                .leagueId(leagueId)
                .userId(userId)
                .teamName(teamName)
                .logoUrl(logoUrl)
                .build());
    }

    private String initials(String username) {
        return (username != null && !username.isBlank())
                ? String.valueOf(username.charAt(0)).toUpperCase()
                : "U";
    }

    private LeagueResponse mapToResponse(League league) {
        return new LeagueResponse(
                league.getId(),
                league.getName(),
                league.getAccountCode(),
                league.getCreatorId(),
                league.getCreatorUsername(),
                league.getJoinAmount(),
                league.getLeagueImageUrl(),
                league.getMinimumRating(),
                league.getMaxTeams(),
                league.getCurrentTeams(),
                league.getAwardType(),
                league.getStatus() != null ? league.getStatus().name() : LeagueStatus.PENDING_APPROVAL.name(),
                league.getCreatedAt()
        );
    }

    private PendingPayoutDto mapToPendingPayoutDto(LeaguePayout p) {
        List<PendingPayoutDto.WinnerPayoutDto> winners = p.getWinners().stream()
                .sorted(Comparator.comparingInt(LeaguePayoutWinner::getRank))
                .map(w -> new PendingPayoutDto.WinnerPayoutDto(
                        w.getRank(),
                        w.getUserId(),
                        w.getUsername(),
                        w.getUsername(),
                        w.getTeamName(),
                        w.getEmail(),
                        w.getPhoneNumber(),
                        w.getGrossAwardAmount(),
                        w.getExpectedPayoutAmount(),
                        "KES " + w.getExpectedPayoutAmount().toPlainString(),
                        w.getMatchesPlayed(),
                        w.getWon(),
                        w.getDrawn(),
                        w.getLost(),
                        w.getPoints(),
                        w.getGoalsFor(),
                        w.getGoalsAgainst(),
                        w.getGoalDifference(),
                        w.getDisputedMatches(),
                        w.getSuccessfulMatches(),
                        w.isWasPenalizedInLeague()
                ))
                .toList();

        PendingPayoutDto.WinnerPayoutDto first = winners.isEmpty() ? null : winners.get(0);
        String timeAgo = p.getLeagueEndedAt() != null ? p.getLeagueEndedAt().format(DASHBOARD_DATE_FMT) : "";

        return new PendingPayoutDto(
                String.valueOf(p.getId()),
                p.getLeagueName(),
                winners.size() > 1,
                timeAgo,
                first != null ? first.username() : "N/A",
                first != null ? first.expectedPayoutAmount().toPlainString() : "0.00",
                first != null ? first.phone() : "N/A",
                winners,
                p.getLeagueId(),
                p.getLeagueName(),
                p.getCreatorId(),
                p.getCreatorUsername(),
                p.getAccountCode(),
                p.getParticipantsCount(),
                p.getJoinAmount(),
                p.getAwardType(),
                p.getAwardDistribution(),
                p.getGrossPool(),
                p.getNetPoolAfterEntryCut(),
                p.getPlatformCutTotal(),
                p.getTotalRounds(),
                p.getTotalFixtures(),
                p.getSuccessfulFixtures(),
                p.getDisputedAndSolvedFixtures(),
                p.getUnresolvedDisputedFixtures(),
                p.getReshuffledFixtures(),
                p.getTotalGoalsScored(),
                p.getTotalDisputesConfirmed(),
                p.getTotalCheatersPenalized(),
                p.getLeagueStartedAt(),
                p.getLeagueEndedAt(),
                p.getStatus().name(),
                p.isLeagueMarkedEnded(),
                p.getMarkedEndedAt(),
                p.getPayoutConfirmedAt(),
                p.getPaymentReference(),
                p.getAdminNote()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public AdminDashboardDto getAdminDashboardData() {
        List<MatchDispute> pendingDisputes = matchDisputeRepository
                .findByStatusOrderByCreatedAtDesc(MatchDispute.DisputeStatus.PENDING);

        List<MatchDispute> disputeHistory = new ArrayList<>();
        disputeHistory.addAll(matchDisputeRepository
                .findByStatusOrderByCreatedAtDesc(MatchDispute.DisputeStatus.AUTO_RESOLVED));
        disputeHistory.addAll(matchDisputeRepository
                .findByStatusOrderByCreatedAtDesc(MatchDispute.DisputeStatus.RESOLVED));
        disputeHistory.addAll(matchDisputeRepository
                .findByStatusOrderByCreatedAtDesc(MatchDispute.DisputeStatus.WAITING_RESHUFFLE));
        disputeHistory.sort(Comparator.comparing(
                MatchDispute::getCreatedAt,
                Comparator.nullsLast(Comparator.reverseOrder())
        ));

        List<MatchDispute> completedMatches = matchDisputeRepository
                .findByStatusOrderByCreatedAtDesc(MatchDispute.DisputeStatus.COMPLETED_VERIFIED);

        List<PendingAdminRequestDto> pendingRequests = getPendingAdminRequests();

        List<PendingPayoutDto> pendingPayouts = leaguePayoutRepository
                .findByStatusOrderByLeagueEndedAtDesc(LeaguePayout.PayoutStatus.PENDING_PAYMENT)
                .stream()
                .map(this::mapToPendingPayoutDto)
                .toList();

        List<PendingPayoutDto> payoutHistory = leaguePayoutRepository
                .findByStatusOrderByLeagueEndedAtDesc(LeaguePayout.PayoutStatus.PAYMENT_CONFIRMED)
                .stream()
                .map(this::mapToPendingPayoutDto)
                .toList();

        Map<Long, String> leagueNameCache = new HashMap<>();

        record TimedLog(LocalDateTime at, HistoryLogDto dto) {}
        List<TimedLog> combined = new ArrayList<>();

        List<LeagueStatus> historyStatuses = List.of(
                LeagueStatus.ACTIVE,
                LeagueStatus.REJECTED,
                LeagueStatus.ONGOING,
                LeagueStatus.COMPLETED
        );
        for (League league : leagueRepository.findByStatusInOrderByCreatedAtDesc(historyStatuses)) {
            leagueNameCache.put(league.getId(), league.getName());
            boolean isApproved = league.getStatus() != LeagueStatus.REJECTED;
            String actionType = isApproved ? "ACCEPTED_CREATE" : "REJECTED_CREATE";
            String statusText = isApproved ? "You Accepted" : "You Rejected";
            String dateText = league.getCreatedAt() != null ? league.getCreatedAt().format(DASHBOARD_DATE_FMT) : "Unknown";

            combined.add(new TimedLog(
                    league.getCreatedAt(),
                    new HistoryLogDto(
                            actionType,
                            dateText,
                            statusText + " " + league.getCreatorUsername() + " -> " + league.getName()
                    )
            ));
        }

        List<LeagueJoinRequest> joinHistory = new ArrayList<>();
        joinHistory.addAll(joinRequestRepository.findByStatusOrderByCreatedAtDesc(JoinRequestStatus.APPROVED));
        joinHistory.addAll(joinRequestRepository.findByStatusOrderByCreatedAtDesc(JoinRequestStatus.REJECTED));

        for (LeagueJoinRequest jr : joinHistory) {
            String leagueName = leagueNameCache.computeIfAbsent(
                    jr.getLeagueId(),
                    id -> leagueRepository.findById(id).map(League::getName).orElse("League #" + id)
            );
            boolean isApproved = jr.getStatus() == JoinRequestStatus.APPROVED;
            String actionType = isApproved ? "ACCEPTED_JOIN" : "REJECTED_JOIN";
            String statusText = isApproved ? "You Accepted" : "You Rejected";
            String dateText = jr.getCreatedAt() != null ? jr.getCreatedAt().format(DASHBOARD_DATE_FMT) : "Unknown";

            combined.add(new TimedLog(
                    jr.getCreatedAt(),
                    new HistoryLogDto(
                            actionType,
                            dateText,
                            statusText + " " + jr.getUsername() + " -> " + leagueName
                    )
            ));
        }

        combined.sort(Comparator.comparing(
                TimedLog::at,
                Comparator.nullsLast(Comparator.reverseOrder())
        ));

        List<HistoryLogDto> historyLogs = combined.stream()
                .map(TimedLog::dto)
                .collect(Collectors.toList());

        return new AdminDashboardDto(
                pendingDisputes,
                disputeHistory,
                completedMatches,
                pendingRequests,
                pendingPayouts,
                payoutHistory,
                historyLogs
        );
    }

    @Override
    @Transactional
    public PendingPayoutDto confirmPayout(Long payoutId, PayoutActionRequest request, Long adminActorId) {
        LeaguePayout payout = leaguePayoutRepository.findById(payoutId)
                .orElseThrow(() -> new IllegalArgumentException("Payout record not found: " + payoutId));

        if (payout.getStatus() == LeaguePayout.PayoutStatus.PAYMENT_CONFIRMED) {
            throw new IllegalStateException("Payout for '" + payout.getLeagueName() + "' is already confirmed.");
        }

        LocalDateTime now = LocalDateTime.now();
        Long senderId = adminActorId != null ? adminActorId : 1L;
        String paymentRef = (request != null && request.paymentReference() != null && !request.paymentReference().isBlank())
                ? request.paymentReference().trim()
                : null;
        String customMsg = (request != null && request.message() != null && !request.message().isBlank())
                ? request.message().trim()
                : "";
        String note = (request != null && request.adminNote() != null && !request.adminNote().isBlank())
                ? request.adminNote().trim()
                : null;
        boolean sendEmail = request == null || !Boolean.FALSE.equals(request.sendEmail());

        payout.setStatus(LeaguePayout.PayoutStatus.PAYMENT_CONFIRMED);
        payout.setPayoutConfirmedAt(now);
        if (paymentRef != null) payout.setPaymentReference(paymentRef);
        if (note != null) payout.setAdminNote(note);
        leaguePayoutRepository.save(payout);

        for (LeaguePayoutWinner w : payout.getWinners()) {
            String amountText = w.getExpectedPayoutAmount().toPlainString();
            String body = "Congratulations " + w.getUsername() + "! Your prize payout of KES " + amountText
                    + " for finishing #" + w.getRank() + " in '" + payout.getLeagueName() + "' has been sent to "
                    + (w.getPhoneNumber() != null ? w.getPhoneNumber() : "your registered phone") + "."
                    + (paymentRef != null ? "\nPayment Reference: " + paymentRef : "")
                    + (!customMsg.isEmpty() ? "\n\n" + customMsg : "")
                    + "\n\nPlease confirm receipt.";

            notificationService.sendNotificationToUser(
                    w.getUserId(),
                    senderId,
                    "💰 Prize Paid: " + payout.getLeagueName() + " (KES " + amountText + ")",
                    body
            );

            if (sendEmail && w.getEmail() != null && !w.getEmail().isBlank()) {
                emailService.sendWinnerPaymentConfirmationEmail(
                        w.getEmail(),
                        w.getUsername(),
                        payout.getLeagueName(),
                        w.getRank(),
                        amountText,
                        w.getPhoneNumber(),
                        paymentRef,
                        customMsg
                );
            }
        }

        return mapToPendingPayoutDto(payout);
    }

    @Override
    @Transactional
    public PendingPayoutDto markLeagueEnded(Long payoutId, PayoutActionRequest request, Long adminActorId) {
        LeaguePayout payout = leaguePayoutRepository.findById(payoutId)
                .orElseThrow(() -> new IllegalArgumentException("Payout record not found: " + payoutId));

        LocalDateTime now = LocalDateTime.now();
        Long senderId = adminActorId != null ? adminActorId : 1L;
        boolean sendEmail = request == null || !Boolean.FALSE.equals(request.sendEmail());
        String customMsg = (request != null && request.message() != null && !request.message().isBlank())
                ? request.message().trim()
                : "";

        payout.setLeagueMarkedEnded(true);
        payout.setMarkedEndedAt(now);
        if (request != null && request.adminNote() != null && !request.adminNote().isBlank()) {
            payout.setAdminNote(request.adminNote().trim());
        }
        leaguePayoutRepository.save(payout);

        String message = !customMsg.isEmpty()
                ? customMsg
                : "Admin has officially closed '" + payout.getLeagueName() + "'. "
                + "Fixtures: " + payout.getTotalFixtures()
                + " (Clean: " + payout.getSuccessfulFixtures()
                + ", Disputed & Solved: " + payout.getDisputedAndSolvedFixtures() + "). "
                + "Thank you for playing on ePlace!";

        String title = "🏁 Official Close: " + payout.getLeagueName();
        notifyLeagueParticipants(payout.getLeagueId(), senderId, title, message, payout.getLeagueName(), sendEmail);

        return mapToPendingPayoutDto(payout);
    }

    @Override
    @Transactional
    public PendingPayoutDto messagePayoutParticipants(Long payoutId, PayoutActionRequest request, Long adminActorId) {
        if (request == null || request.message() == null || request.message().isBlank()) {
            throw new IllegalArgumentException("Message text is required.");
        }

        LeaguePayout payout = leaguePayoutRepository.findById(payoutId)
                .orElseThrow(() -> new IllegalArgumentException("Payout record not found: " + payoutId));

        Long senderId = adminActorId != null ? adminActorId : 1L;
        String target = request.target() != null ? request.target().trim().toUpperCase() : "ALL_PARTICIPANTS";
        String msg = request.message().trim();
        boolean sendEmail = !Boolean.FALSE.equals(request.sendEmail());

        if ("WINNERS_ONLY".equals(target)) {
            String title = "💰 Payout Update: " + payout.getLeagueName();
            for (LeaguePayoutWinner w : payout.getWinners()) {
                notificationService.sendNotificationToUser(w.getUserId(), senderId, title, msg);
                if (sendEmail && w.getEmail() != null && !w.getEmail().isBlank()) {
                    emailService.sendLeagueAnnouncementEmail(w.getEmail(), w.getUsername(), payout.getLeagueName(), title, msg);
                }
            }
        } else {
            String title = "📢 Admin Message: " + payout.getLeagueName();
            notifyLeagueParticipants(payout.getLeagueId(), senderId, title, msg, payout.getLeagueName(), sendEmail);
        }

        return mapToPendingPayoutDto(payout);
    }

    private void notifyLeagueParticipants(
            Long leagueId,
            Long senderId,
            String title,
            String message,
            String leagueName,
            boolean sendEmail
    ) {
        List<LeagueParticipant> participants = participantRepository.findByLeagueIdOrderByIdAsc(leagueId);
        Set<Long> seen = new HashSet<>();
        for (LeagueParticipant p : participants) {
            if (p.getUserId() == null || !seen.add(p.getUserId())) continue;
            notificationService.sendNotificationToUser(p.getUserId(), senderId, title, message);
            if (sendEmail) {
                userRepository.findById(p.getUserId()).ifPresent(u -> {
                    if (u.getEmail() != null && !u.getEmail().isBlank()) {
                        emailService.sendLeagueAnnouncementEmail(u.getEmail(), u.getUsername(), leagueName, title, message);
                    }
                });
            }
        }
    }

    @Override
    @Transactional
    public MatchDispute resolveDispute(Long disputeId, ResolveDisputeRequest request, Long adminActorId) {
        if (request == null || request.action() == null) {
            throw new IllegalArgumentException("Resolution action is required.");
        }

        MatchDispute dispute = matchDisputeRepository.findById(disputeId)
                .orElseThrow(() -> new IllegalArgumentException("Dispute not found: " + disputeId));

        ResolveDisputeRequest.DisputeResolutionAction action = request.action();
        boolean isBroadcastOnly = (action == ResolveDisputeRequest.DisputeResolutionAction.BROADCAST_ONLY);

        boolean canEscalateAutoResolved =
                dispute.getStatus() == MatchDispute.DisputeStatus.AUTO_RESOLVED
                        && Boolean.TRUE.equals(request.zeroCheaterRating());

        if (!isBroadcastOnly && !canEscalateAutoResolved && isAlreadyResolvedDispute(dispute.getStatus())) {
            throw new IllegalStateException("Dispute #" + disputeId + " is already finalized (" + dispute.getStatus() + ").");
        }

        Fixture fixture = fixtureRepository.findById(dispute.getFixtureId())
                .orElseThrow(() -> new IllegalArgumentException("Fixture not found: " + dispute.getFixtureId()));

        LocalDateTime now = LocalDateTime.now();
        Long senderId = adminActorId != null ? adminActorId : 1L;
        String leagueName = dispute.getLeagueName() != null ? dispute.getLeagueName() : "League #" + dispute.getLeagueId();
        String matchLabel = dispute.getHomeUsername() + " vs " + dispute.getAwayUsername();
        String note = (request.resolutionNote() != null && !request.resolutionNote().isBlank())
                ? request.resolutionNote().trim()
                : "";

        boolean zeroedCheater = false;
        String penalizedName = null;
        long confirmedDisputeCount = 0;

        if (Boolean.TRUE.equals(request.zeroCheaterRating())) {
            Long cheaterId = request.cheaterUserId();
            if (cheaterId == null) {
                throw new IllegalArgumentException("cheaterUserId is required when zeroCheaterRating is enabled.");
            }
            boolean isHome = cheaterId.equals(dispute.getHomeUserId());
            boolean isAway = cheaterId.equals(dispute.getAwayUserId());
            if (!isHome && !isAway) {
                throw new IllegalArgumentException("Selected user " + cheaterId + " is not a participant in this dispute.");
            }

            ratingService.setRatingToZero(
                    cheaterId,
                    "ADMIN_DISPUTE_CHEAT_ZERO_RATING",
                    "DISPUTE_ZERO_RATING:" + disputeId + ":" + cheaterId
            );

            penalizedName = isHome ? dispute.getHomeUsername() : dispute.getAwayUsername();

            if (dispute.getPenalizedUserId() == null || cheaterId.equals(dispute.getPenalizedUserId())) {
                dispute.setPenalizedUserId(cheaterId);
                dispute.setPenalizedUsername(penalizedName);
            } else {
                dispute.setSecondPenalizedUserId(cheaterId);
                dispute.setSecondPenalizedUsername(penalizedName);
            }
            dispute.setPenaltyPercent(-100);
            dispute.setAdminConfirmedDisputer(true);
            matchDisputeRepository.saveAndFlush(dispute);

            confirmedDisputeCount = matchDisputeRepository.countConfirmedDisputesForUser(cheaterId);
            zeroedCheater = true;

            notificationService.sendNotificationToUser(
                    cheaterId,
                    senderId,
                    "Dispute Warning — Total Confirmed Disputes: " + confirmedDisputeCount,
                    "Admin confirmed you as the disputer in " + matchLabel + " (" + leagueName + ").\n\n"
                            + "Total confirmed disputed matches on your record: " + confirmedDisputeCount + ".\n"
                            + "Your rating is being set to 0%. You are not permanently banned and can rebuild it via ads or upgrades, "
                            + "but every confirmed dispute is permanently tracked on your account."
            );
        }

        String defaultSummary;
        switch (action) {
            case AWARD_HOME -> {
                validateOutcomeScores(request.homeScore(), request.awayScore(), action);
                applyAdminScoredResolution(fixture, dispute, request.homeScore(), request.awayScore(), MatchSessionStatus.COMPLETED, note, now);
                defaultSummary = "Admin awarded " + dispute.getHomeUsername() + " the win (" + request.homeScore() + "-" + request.awayScore() + ").";
            }
            case AWARD_AWAY -> {
                validateOutcomeScores(request.homeScore(), request.awayScore(), action);
                applyAdminScoredResolution(fixture, dispute, request.homeScore(), request.awayScore(), MatchSessionStatus.COMPLETED, note, now);
                defaultSummary = "Admin awarded " + dispute.getAwayUsername() + " the win (" + request.homeScore() + "-" + request.awayScore() + ").";
            }
            case DRAW -> {
                validateOutcomeScores(request.homeScore(), request.awayScore(), action);
                applyAdminScoredResolution(fixture, dispute, request.homeScore(), request.awayScore(), MatchSessionStatus.COMPLETED, note, now);
                defaultSummary = "Admin ruled the match a draw (" + request.homeScore() + "-" + request.awayScore() + ").";
            }
            case WALKOVER_HOME -> {
                applyAdminScoredResolution(fixture, dispute, 3, 0, MatchSessionStatus.FORFEITED, note, now);
                defaultSummary = "Admin gave a 3-0 walkover to " + dispute.getHomeUsername() + ".";
            }
            case WALKOVER_AWAY -> {
                applyAdminScoredResolution(fixture, dispute, 0, 3, MatchSessionStatus.FORFEITED, note, now);
                defaultSummary = "Admin gave a 3-0 walkover to " + dispute.getAwayUsername() + ".";
            }
            case WAITING_RESHUFFLE -> {
                if (fixture.getStatus() == MatchStatus.COMPLETED) {
                    throw new IllegalStateException("Cannot mark an already completed fixture as waiting for reshuffle.");
                }
                fixture.setHomeScore(null);
                fixture.setAwayScore(null);
                fixture.setHomeOcrHomeScore(null);
                fixture.setHomeOcrAwayScore(null);
                fixture.setHomeOcrSubmittedAt(null);
                fixture.setAwayOcrHomeScore(null);
                fixture.setAwayOcrAwayScore(null);
                fixture.setAwayOcrSubmittedAt(null);
                fixture.setTimerStartedAt(null);
                fixture.setRoundDeadline(null);
                fixture.setCompletedAt(null);
                fixture.setStatus(MatchStatus.PENDING);
                fixtureRepository.save(fixture);

                matchSessionRepository.findByFixtureId(fixture.getId()).ifPresent(session -> {
                    session.setStatus(MatchSessionStatus.IDLE);
                    session.setInitiatorUserId(null);
                    session.setReadyStartedAt(null);
                    session.setJoinDeadline(null);
                    session.setOpponentJoinedAt(null);
                    session.setMatchDeadline(null);
                    session.setFirstUploaderUserId(null);
                    session.setFirstUploadAt(null);
                    session.setFirstHomeScore(null);
                    session.setFirstAwayScore(null);
                    session.setOpponentUploadDeadline(null);
                    session.setSecondUploaderUserId(null);
                    session.setSecondHomeScore(null);
                    session.setSecondAwayScore(null);
                    session.setForfeitedByUserId(null);
                    session.setDisputeReason(null);
                    matchSessionRepository.save(session);
                });

                dispute.setStatus(MatchDispute.DisputeStatus.WAITING_RESHUFFLE);
                dispute.setResolutionNote(note.isEmpty() ? "Marked unresolved and queued for next round reshuffle." : note);
                dispute.setResolvedAt(now);
                defaultSummary = "Admin marked this match unresolved and waiting for the next reshuffle.";
            }
            case BROADCAST_ONLY -> {
                if (request.broadcastMessage() == null || request.broadcastMessage().isBlank()) {
                    throw new IllegalArgumentException("broadcastMessage is required for BROADCAST_ONLY.");
                }
                defaultSummary = "";
            }
            default -> throw new IllegalArgumentException("Unsupported action: " + action);
        }

        if (zeroedCheater) {
            String cheatNote = penalizedName + "'s rating was set to 0% by admin (confirmed disputes: "
                    + confirmedDisputeCount + ").";
            defaultSummary = defaultSummary.isEmpty() ? cheatNote : defaultSummary + " " + cheatNote;
        }

        matchDisputeRepository.save(dispute);

        String customMsg = (request.broadcastMessage() != null && !request.broadcastMessage().isBlank())
                ? request.broadcastMessage().trim()
                : "";
        String finalMessage = buildResolutionBroadcastMessage(defaultSummary, note, customMsg);

        if (!finalMessage.isEmpty()) {
            String title = isBroadcastOnly
                    ? "Admin Message: " + leagueName
                    : "Dispute Update: " + matchLabel;

            Set<Long> recipients = new LinkedHashSet<>();
            if (Boolean.TRUE.equals(request.broadcastToLeague())) {
                participantRepository.findByLeagueIdOrderByIdAsc(dispute.getLeagueId())
                        .forEach(p -> {
                            if (p.getUserId() != null) recipients.add(p.getUserId());
                        });
            } else {
                if (dispute.getHomeUserId() != null) recipients.add(dispute.getHomeUserId());
                if (dispute.getAwayUserId() != null) recipients.add(dispute.getAwayUserId());
            }

            for (Long uid : recipients) {
                notificationService.sendNotificationToUser(uid, senderId, title, finalMessage);
            }
        }

        return dispute;
    }

    private boolean isAlreadyResolvedDispute(MatchDispute.DisputeStatus status) {
        return status == MatchDispute.DisputeStatus.RESOLVED
                || status == MatchDispute.DisputeStatus.AUTO_RESOLVED
                || status == MatchDispute.DisputeStatus.WAITING_RESHUFFLE
                || status == MatchDispute.DisputeStatus.COMPLETED_VERIFIED;
    }

    private void validateOutcomeScores(
            Integer homeScore,
            Integer awayScore,
            ResolveDisputeRequest.DisputeResolutionAction action
    ) {
        if (homeScore == null || awayScore == null || homeScore < 0 || awayScore < 0) {
            throw new IllegalArgumentException("Valid non-negative homeScore and awayScore are required.");
        }
        if (action == ResolveDisputeRequest.DisputeResolutionAction.AWARD_HOME && homeScore <= awayScore) {
            throw new IllegalArgumentException("AWARD_HOME requires homeScore > awayScore.");
        }
        if (action == ResolveDisputeRequest.DisputeResolutionAction.AWARD_AWAY && awayScore <= homeScore) {
            throw new IllegalArgumentException("AWARD_AWAY requires awayScore > homeScore.");
        }
        if (action == ResolveDisputeRequest.DisputeResolutionAction.DRAW && !homeScore.equals(awayScore)) {
            throw new IllegalArgumentException("DRAW requires homeScore == awayScore.");
        }
    }

    private void applyAdminScoredResolution(
            Fixture fixture,
            MatchDispute dispute,
            int homeScore,
            int awayScore,
            MatchSessionStatus sessionStatus,
            String note,
            LocalDateTime now
    ) {
        boolean alreadyCompleted = (fixture.getStatus() == MatchStatus.COMPLETED);

        matchSessionRepository.findByFixtureId(fixture.getId()).ifPresent(session -> {
            session.setStatus(sessionStatus);
            session.setDisputeReason(note.isEmpty() ? null : note);
            matchSessionRepository.save(session);
        });

        if (alreadyCompleted) {
            String existingScore = fixture.getHomeScore() + "-" + fixture.getAwayScore();
            String requestedScore = homeScore + "-" + awayScore;
            String extra = existingScore.equals(requestedScore)
                    ? "Standings unchanged (fixture was already COMPLETED as " + existingScore + ")."
                    : "Standings unchanged (fixture was already COMPLETED as " + existingScore
                    + "; requested " + requestedScore + " was not re-applied).";
            dispute.setResolvedHomeScore(fixture.getHomeScore());
            dispute.setResolvedAwayScore(fixture.getAwayScore());
            dispute.setResolutionNote(note.isEmpty() ? extra : note + " | " + extra);
        } else {
            leagueFixtureService.finalizeMatchScore(
                    fixture.getId(), homeScore, awayScore, MatchStatus.COMPLETED, dispute.getPenalizedUserId()
            );
            dispute.setResolvedHomeScore(homeScore);
            dispute.setResolvedAwayScore(awayScore);
            dispute.setResolutionNote(note.isEmpty() ? null : note);
        }

        dispute.setResolvedAt(now);
        dispute.setStatus(MatchDispute.DisputeStatus.RESOLVED);
    }

    private String buildResolutionBroadcastMessage(String defaultSummary, String note, String customMsg) {
        StringBuilder sb = new StringBuilder();
        if (!customMsg.isEmpty()) {
            sb.append(customMsg);
        }
        if (!defaultSummary.isEmpty()) {
            if (!sb.isEmpty()) sb.append("\n\n");
            sb.append(defaultSummary);
        }
        if (!note.isEmpty() && !note.equals(customMsg)) {
            if (!sb.isEmpty()) sb.append("\n");
            sb.append("Note: ").append(note);
        }
        return sb.toString().trim();
    }
}