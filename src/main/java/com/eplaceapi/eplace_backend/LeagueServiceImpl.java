package com.eplaceapi.eplace_backend;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

@Service
public class LeagueServiceImpl implements LeagueService {

    private final LeagueRepository leagueRepository;
    private final UserRepository userRepository;
    private final UserProfileRepository userProfileRepository;
    private final LeagueParticipantRepository participantRepository;
    private final LeagueJoinRequestRepository joinRequestRepository;
    private final LeagueFixtureService leagueFixtureService;
    private final EmailService emailService;
    private final NotificationService notificationService;

    public LeagueServiceImpl(
            LeagueRepository leagueRepository,
            UserRepository userRepository,
            UserProfileRepository userProfileRepository,
            LeagueParticipantRepository participantRepository,
            LeagueJoinRequestRepository joinRequestRepository,
            LeagueFixtureService leagueFixtureService,
            EmailService emailService,
            NotificationService notificationService
    ) {
        this.leagueRepository = leagueRepository;
        this.userRepository = userRepository;
        this.userProfileRepository = userProfileRepository;
        this.participantRepository = participantRepository;
        this.joinRequestRepository = joinRequestRepository;
        this.leagueFixtureService = leagueFixtureService;
        this.emailService = emailService;
        this.notificationService = notificationService;
    }

    @Override
    @Transactional
    public LeagueResponse createLeague(LeagueCreateRequest request, Long creatorId) {
        User creator = userRepository.findById(creatorId)
                .orElseThrow(() -> new IllegalArgumentException("User not found with id: " + creatorId));

        if (!creator.isVerified()) {
            throw new IllegalStateException("You must verify your email before creating a league.");
        }

        League league = new League();
        league.setName(request.name().trim());
        league.setAccountCode(request.accountCode().trim());
        league.setCreatorId(creatorId);
        league.setCreatorUsername(creator.getUsername());
        league.setJoinAmount(request.joinAmount());
        league.setMaxTeams(request.maxTeams());
        league.setCurrentTeams(1);
        league.setAwardType(request.awardType());
        league.setStatus(LeagueStatus.PENDING_APPROVAL);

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

        if (league.getCreatorId() != null && league.getCreatorId().equals(userId)) {
            throw new IllegalArgumentException("You are already the host/participant of this league.");
        }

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
        league.setCurrentTeams((int) participantRepository.countByLeagueId(league.getId()));
        League approvedLeague = leagueRepository.save(league);

        notificationService.sendApprovalNotification(
                approvedLeague.getCreatorId(),
                approvedLeague.getCreatorUsername(),
                approvedLeague.getName(),
                approvedLeague.getJoinAmount(),
                true
        );

        return mapToResponse(approvedLeague);
    }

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

        joinRequest.setStatus(JoinRequestStatus.APPROVED);
        joinRequestRepository.save(joinRequest);

        enrollParticipantIfMissing(league.getId(), joinRequest.getUserId(), joinRequest.getUsername());

        int updatedCount = (int) participantRepository.countByLeagueId(league.getId());
        league.setCurrentTeams(updatedCount);

        if (updatedCount >= league.getMaxTeams()) {
            leagueFixtureService.generateDoubleRoundRobinFixtures(league);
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

    private void enrollParticipantIfMissing(Long leagueId, Long userId, String preferredTeamName) {
        if (participantRepository.existsByLeagueIdAndUserId(leagueId, userId)) {
            return;
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found with ID: " + userId));

        String logoUrl = userProfileRepository.findByUserId(userId)
                .map(UserProfile::getProfilePictureUrl)
                .orElse(null);

        String teamName = (preferredTeamName != null && !preferredTeamName.isBlank())
                ? preferredTeamName.trim()
                : user.getUsername();

        LeagueParticipant participant = LeagueParticipant.builder()
                .leagueId(leagueId)
                .userId(userId)
                .teamName(teamName)
                .logoUrl(logoUrl)
                .build();

        participantRepository.save(participant);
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
                league.getMaxTeams(),
                league.getCurrentTeams(),
                league.getAwardType(),
                league.getStatus() != null ? league.getStatus().name() : LeagueStatus.PENDING_APPROVAL.name(),
                league.getCreatedAt()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public AdminDashboardDto getAdminDashboardData() {
        List<PendingAdminRequestDto> pendingRequests = getPendingAdminRequests();
        List<PendingPayoutDto> pendingPayouts = List.of();

        List<LeagueStatus> historyStatuses = List.of(
                LeagueStatus.ACTIVE,
                LeagueStatus.REJECTED,
                LeagueStatus.ONGOING,
                LeagueStatus.COMPLETED
        );

        List<League> historyLeagues = leagueRepository.findByStatusInOrderByCreatedAtDesc(historyStatuses);

        List<HistoryLogDto> historyLogs = historyLeagues.stream().map(league -> {
            boolean isApproved = league.getStatus() != LeagueStatus.REJECTED;
            String actionType = isApproved ? "ACCEPTED_JOIN" : "REJECTED_JOIN";
            String statusText = isApproved ? "You Accepted" : "You Rejected";

            return new HistoryLogDto(
                    actionType,
                    "Recently",
                    statusText + " " + league.getCreatorUsername() + " -> " + league.getName()
            );
        }).collect(Collectors.toList());

        return new AdminDashboardDto(pendingRequests, pendingPayouts, historyLogs);
    }
}