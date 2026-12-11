package com.eplaceapi.eplace_backend;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

@Service
public class MatchSessionServiceImpl implements MatchSessionService {

    private static final int JOIN_WINDOW_MINUTES = 5;
    private static final int MATCH_WINDOW_MINUTES = 30;
    private static final int OPPONENT_UPLOAD_WINDOW_MINUTES = 2;
    private static final int FORFEIT_LOSER_GOALS = 0;
    private static final int FORFEIT_WINNER_GOALS = 3;
    private static final int RATING_PENALTY_INVALID_PROOF = 50;

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("png", "jpg", "jpeg");

    private final MatchSessionRepository matchSessionRepository;
    private final FixtureRepository fixtureRepository;
    private final OcrVerificationService  ocrVerificationService;
    private final UserRepository userRepository;
    private final LeagueParticipantRepository participantRepository;
    private final UserProfileRepository userProfileRepository;
    private final NotificationService notificationService;
    private final LeagueFixtureService leagueFixtureService;

    public MatchSessionServiceImpl(
            MatchSessionRepository matchSessionRepository,
            FixtureRepository fixtureRepository, OcrVerificationService ocrVerificationService, UserRepository userRepository,
            LeagueParticipantRepository participantRepository,
            UserProfileRepository userProfileRepository,
            NotificationService notificationService,
            LeagueFixtureService leagueFixtureService
    ) {
        this.matchSessionRepository = matchSessionRepository;
        this.fixtureRepository = fixtureRepository;
        this.ocrVerificationService = ocrVerificationService;
        this.userRepository = userRepository;
        this.participantRepository = participantRepository;
        this.userProfileRepository = userProfileRepository;
        this.notificationService = notificationService;
        this.leagueFixtureService = leagueFixtureService;
    }

    @Override
    @Transactional(readOnly = true)
    public MatchSessionResponse getSession(Long fixtureId, Long currentUserId) {
        Fixture fixture = getFixtureOrThrow(fixtureId);
        MatchSession session = matchSessionRepository.findByFixtureId(fixture.getId())
                .orElseGet(() -> MatchSession.builder()
                        .fixtureId(fixture.getId())
                        .leagueId(fixture.getLeagueId())
                        .homeUserId(fixture.getHomeTeamId())
                        .awayUserId(fixture.getAwayTeamId())
                        .status(MatchSessionStatus.IDLE)
                        .build());
        boolean isParticipant = isFixtureParticipant(fixture, currentUserId);
        boolean isActiveFixture = isFixtureActiveForPlay(fixture, session);
        return toResponse(session, isParticipant && isActiveFixture);
    }

    @Override
    @Transactional
    public MatchSessionResponse initiateToMatch(Long fixtureId, Long userId, ToMatchActionRequest request) {
        if (!request.confirmed()) {
            throw new IllegalArgumentException("Match readiness was not confirmed.");
        }

        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, userId);

        MatchSession session = getOrCreateSession(fixture);
        LocalDateTime now = LocalDateTime.now();

        if (session.getStatus() == MatchSessionStatus.WAITING_OPPONENT
                && session.getJoinDeadline() != null
                && now.isAfter(session.getJoinDeadline())) {
            session.setStatus(MatchSessionStatus.IDLE);
            session.setInitiatorUserId(null);
            session.setJoinDeadline(null);
        }

        if (session.getStatus() != MatchSessionStatus.IDLE) {
            throw new IllegalStateException("Cannot start join countdown in current state: " + session.getStatus());
        }

        Long opponentId = getOpponentUserId(fixture, userId);

        session.setStatus(MatchSessionStatus.WAITING_OPPONENT);
        session.setInitiatorUserId(userId);
        session.setReadyStartedAt(now);
        session.setJoinDeadline(now.plusMinutes(JOIN_WINDOW_MINUTES));
        matchSessionRepository.save(session);

        notificationService.sendNotificationToUser(
                opponentId,
                "Opponent Ready to Play!",
                "Your opponent pressed To Match. You have " + JOIN_WINDOW_MINUTES + " minutes to join before the timer resets."
        );

        return toResponse(session, true);
    }

    @Override
    @Transactional
    public MatchSessionResponse submitScreenshotsWithOcr(
            Long fixtureId,
            Long userId,
            org.springframework.web.multipart.MultipartFile historyFile,
            org.springframework.web.multipart.MultipartFile fullTimeFile
    ) {
        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, userId);


        Long leagueId = fixture.getLeagueId();
        if (!participantRepository.existsByLeagueIdAndUserId(leagueId, fixture.getHomeTeamId())
                || !participantRepository.existsByLeagueIdAndUserId(leagueId, fixture.getAwayTeamId())) {
            throw new IllegalStateException("Fixture participants do not match league " + leagueId);
        }

        MatchSession session = getOrCreateSession(fixture);
       // LocalDateTime now = LocalDateTime.now();

        if (session.getStatus() != MatchSessionStatus.IN_MATCH
                && session.getStatus() != MatchSessionStatus.UPLOAD_WINDOW
                && session.getStatus() != MatchSessionStatus.DISPUTED) {
            throw new IllegalStateException("Result uploads are not open in status: " + session.getStatus());
        }

        String homeHandle = userRepository.findById(fixture.getHomeTeamId())
                .map(User::getUsername)
                .orElse("");
        String awayHandle = userRepository.findById(fixture.getAwayTeamId())
                .map(User::getUsername)
                .orElse("");

        OcrVerificationService.VerificationResult ocr = ocrVerificationService.verifyMatchProof(
                historyFile,
                fullTimeFile,
                homeHandle,
                awayHandle,
                session.getOpponentJoinedAt()
        );

        if (!ocr.valid() || ocr.resolvedHomeScore() == null || ocr.resolvedAwayScore() == null) {
            penalizeRating(userId);
            throw new IllegalArgumentException(
                    ocr.rejectionReason() != null
                            ? ocr.rejectionReason() + " Fair-play rating reduced."
                            : "OCR verification failed. Fair-play rating reduced."
            );
        }

        SubmitMatchResultRequest mappedRequest = new SubmitMatchResultRequest(
                ocr.resolvedHomeScore(),
                ocr.resolvedAwayScore(),
                historyFile.getOriginalFilename(),
                ocr.historyWidth(),
                ocr.historyHeight(),
                ocr.historySha256(),
                fullTimeFile != null ? fullTimeFile.getOriginalFilename() : null,
                ocr.fullTimeWidth(),
                ocr.fullTimeHeight(),
                ocr.fullTimeSha256()
        );

         return submitResults(fixtureId, userId, mappedRequest);
    }

    @Override
    @Transactional
    public MatchSessionResponse joinMatch(Long fixtureId, Long opponentUserId) {
        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, opponentUserId);

        MatchSession session = getOrCreateSession(fixture);
        LocalDateTime now = LocalDateTime.now();

        if (session.getStatus() != MatchSessionStatus.WAITING_OPPONENT) {
            throw new IllegalStateException("No active 5-minute join invitation is waiting for this match.");
        }

        if (session.getInitiatorUserId() != null && session.getInitiatorUserId().equals(opponentUserId)) {
            throw new IllegalArgumentException("Waiting for your opponent to join the match.");
        }

        if (session.getJoinDeadline() != null && now.isAfter(session.getJoinDeadline())) {
            session.setStatus(MatchSessionStatus.IDLE);
            session.setInitiatorUserId(null);
            session.setJoinDeadline(null);
            matchSessionRepository.save(session);
            throw new IllegalStateException("The 5-minute join window expired. Press To Match again to notify your opponent.");
        }

        session.setStatus(MatchSessionStatus.IN_MATCH);
        session.setOpponentJoinedAt(now);
        session.setMatchDeadline(now.plusMinutes(MATCH_WINDOW_MINUTES));
        session.setRoomChatChannelId("match_room_" + fixtureId);
        matchSessionRepository.save(session);

        notificationService.sendNotificationToUser(
                session.getInitiatorUserId(),
                "Opponent Joined — 30m Match Timer Started!",
                "Your opponent joined the match. You have 30 minutes to play and upload results. Use the room code chat bubble without leaving eFootball."
        );

        return toResponse(session, true);
    }

    @Override
    @Transactional
    public MatchSessionResponse submitResults(Long fixtureId, Long userId, SubmitMatchResultRequest request) {
        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, userId);

        MatchSession session = getOrCreateSession(fixture);
        LocalDateTime now = LocalDateTime.now();

        if (session.getStatus() != MatchSessionStatus.IN_MATCH
                && session.getStatus() != MatchSessionStatus.UPLOAD_WINDOW
                && session.getStatus() != MatchSessionStatus.DISPUTED) {
            throw new IllegalStateException("Result uploads are not open in status: " + session.getStatus());
        }

        validateScores(request.homeScore(), request.awayScore());

        if (isBlank(request.historyFileName()) || isBlank(request.historySha256())) {
            penalizeRating(userId);
            throw new IllegalArgumentException("Match History screenshot is mandatory to submit results.");
        }

        boolean validHistory = validateForensicImage(
                request.historyFileName(),
                request.historyWidth(),
                request.historyHeight()
        );

        boolean hasFullTime = !isBlank(request.fullTimeFileName()) && !isBlank(request.fullTimeSha256());
        boolean validFullTime = !hasFullTime || validateForensicImage(
                request.fullTimeFileName(),
                request.fullTimeWidth(),
                request.fullTimeHeight()
        );

        if (!validHistory || !validFullTime) {
            penalizeRating(userId);
            session.setStatus(MatchSessionStatus.DISPUTED);
            session.setDisputeReason("Screenshot failed forensic file/dimension checks.");
            matchSessionRepository.save(session);
            throw new IllegalStateException("Uploaded screenshot failed verification checks. Your fair-play rating was reduced.");
        }

        if (session.getFirstUploaderUserId() == null) {
            session.setFirstUploaderUserId(userId);
            session.setFirstUploadAt(now);
            session.setFirstHomeScore(request.homeScore());
            session.setFirstAwayScore(request.awayScore());
            session.setOpponentUploadDeadline(now.plusMinutes(OPPONENT_UPLOAD_WINDOW_MINUTES));
            session.setStatus(MatchSessionStatus.UPLOAD_WINDOW);
            matchSessionRepository.save(session);

            Long opponentId = getOpponentUserId(fixture, userId);
            notificationService.sendNotificationToUser(
                    opponentId,
                    "Opponent Uploaded Result — 2 Minutes Left!",
                    "Your opponent uploaded match screenshots. Upload yours within 2 minutes or their verified screenshot will update the standings."
            );

            return toResponse(session, true);
        }

        if (session.getFirstUploaderUserId().equals(userId)) {
            throw new IllegalStateException("You have already submitted your result for this match.");
        }

        session.setSecondUploaderUserId(userId);
        session.setSecondHomeScore(request.homeScore());
        session.setSecondAwayScore(request.awayScore());

        boolean scoresMatch = session.getFirstHomeScore().equals(request.homeScore())
                && session.getFirstAwayScore().equals(request.awayScore());

        if (scoresMatch) {
            finalizeMatchResult(fixture, session, request.homeScore(), request.awayScore(), MatchSessionStatus.COMPLETED);
        } else {
            session.setStatus(MatchSessionStatus.DISPUTED);
            session.setDisputeReason("Submitted scores conflict between players.");
            matchSessionRepository.save(session);
        }

        return toResponse(session, true);
    }

    @Override
    @Transactional
    public MatchSessionResponse forfeitMatch(Long fixtureId, Long forfeitingUserId, ForfeitMatchRequest request) {
        if (!request.confirmDefeat()) {
            throw new IllegalArgumentException("You must confirm the 3-0 defeat before forfeiting.");
        }

        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, forfeitingUserId);

        MatchSession session = getOrCreateSession(fixture);
        if (session.getStatus() == MatchSessionStatus.COMPLETED || session.getStatus() == MatchSessionStatus.FORFEITED) {
            throw new IllegalStateException("This match is already finalized.");
        }

        Long winnerUserId = getOpponentUserId(fixture, forfeitingUserId);
        boolean forfeiterIsHome = forfeitingUserId.equals(fixture.getHomeTeamId());

        int homeGoals = forfeiterIsHome ? FORFEIT_LOSER_GOALS : FORFEIT_WINNER_GOALS;
        int awayGoals = forfeiterIsHome ? FORFEIT_WINNER_GOALS : FORFEIT_LOSER_GOALS;

        session.setForfeitedByUserId(forfeitingUserId);
        finalizeMatchResult(fixture, session, homeGoals, awayGoals, MatchSessionStatus.FORFEITED);

        notificationService.sendNotificationToUser(
                winnerUserId,
                "Opponent Forfeited — 3-0 Win Recorded",
                "Your opponent forfeited the match. A 3-0 victory has been applied to the standings."
        );

        return toResponse(session, true);
    }

    @Override
    @Transactional
    public MatchSessionResponse fileComplaint(Long fixtureId, Long complainantUserId, ComplaintRequest request) {
        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, complainantUserId);

        MatchSession session = getOrCreateSession(fixture);

        boolean hasBothScreenshots = !isBlank(request.historyFileName())
                && !isBlank(request.historySha256())
                && !isBlank(request.fullTimeFileName())
                && !isBlank(request.fullTimeSha256());

        boolean validHistory = hasBothScreenshots && validateForensicImage(
                request.historyFileName(),
                request.historyWidth(),
                request.historyHeight()
        );

        boolean validFullTime = hasBothScreenshots && validateForensicImage(
                request.fullTimeFileName(),
                request.fullTimeWidth(),
                request.fullTimeHeight()
        );

        if (!hasBothScreenshots || !validHistory || !validFullTime) {
            penalizeRating(complainantUserId);
            throw new IllegalStateException(
                    "Complaint rejected: both valid Match History and Full Time screenshots are required, and failed/AI-altered files reduce your fair-play rating."
            );
        }

        session.setStatus(MatchSessionStatus.DISPUTED);
        session.setDisputeReason(
                isBlank(request.reason())
                        ? "Escalated with verified Match History and Full Time screenshots."
                        : request.reason().trim()
        );
        matchSessionRepository.save(session);

        return toResponse(session, true);
    }

    @Override
    public GamingPrerequisitesResponse getGamingPrerequisites() {
        return new GamingPrerequisitesResponse(
                "ePlace Gaming Prerequisites & Match Rules",
                JOIN_WINDOW_MINUTES,
                MATCH_WINDOW_MINUTES,
                OPPONENT_UPLOAD_WINDOW_MINUTES,
                FORFEIT_WINNER_GOALS,
                List.of(
                        "Only league participants on an active fixture can press To Match; all others have view-only access.",
                        "Once To Match is confirmed, the opponent has 5 minutes to join; if expired, you can redo To Match.",
                        "When both players join, a 30-minute match timer starts and a dedicated room-code chat bubble opens so you never leave eFootball.",
                        "Once one player uploads screenshots, the opponent has 2 minutes to upload theirs before the verified upload updates standings.",
                        "Forfeiting counts as an immediate 3-0 defeat.",
                        "Dispute complaints require BOTH Match History and Full Time screenshots passing dimension and file extension checks.",
                        "Uploading fake/AI-edited screenshots or failing to upload after a loss lowers your fair-play rating."
                )
        );
    }

    @Override
    @Transactional
    public void processExpiredTimers() {
        LocalDateTime now = LocalDateTime.now();

        List<MatchSession> expiredJoins = matchSessionRepository
                .findByStatusAndJoinDeadlineBefore(MatchSessionStatus.WAITING_OPPONENT, now);
        for (MatchSession s : expiredJoins) {
            s.setStatus(MatchSessionStatus.IDLE);
            s.setInitiatorUserId(null);
            s.setJoinDeadline(null);
            matchSessionRepository.save(s);
        }

        List<MatchSession> expiredUploads = matchSessionRepository
                .findByStatusAndOpponentUploadDeadlineBefore(MatchSessionStatus.UPLOAD_WINDOW, now);
        for (MatchSession s : expiredUploads) {
            if (s.getFirstHomeScore() != null && s.getFirstAwayScore() != null) {
                Fixture fixture = getFixtureOrThrow(s.getFixtureId());
                finalizeMatchResult(fixture, s, s.getFirstHomeScore(), s.getFirstAwayScore(), MatchSessionStatus.COMPLETED);
            } else {
                s.setStatus(MatchSessionStatus.IDLE);
                matchSessionRepository.save(s);
            }
        }

        List<MatchSession> expiredMatches = matchSessionRepository
                .findByStatusAndMatchDeadlineBefore(MatchSessionStatus.IN_MATCH, now);
        for (MatchSession s : expiredMatches) {
            if (s.getFirstUploaderUserId() == null) {
                s.setStatus(MatchSessionStatus.IDLE);
                s.setMatchDeadline(null);
                matchSessionRepository.save(s);
            }
        }
    }

    private void finalizeMatchResult(
            Fixture fixture,
            MatchSession session,
            int homeScore,
            int awayScore,
            MatchSessionStatus finalStatus
    ) {
        session.setStatus(finalStatus);
        matchSessionRepository.save(session);

        leagueFixtureService.finalizeMatchScore(fixture.getId(), homeScore, awayScore, MatchStatus.COMPLETED);
    }

    private void penalizeRating(Long userId) {
        userProfileRepository.findByUserId(userId).ifPresent(profile -> {
            int current = profile.getFairPlayRating() != null ? profile.getFairPlayRating() : 1000;
            profile.setFairPlayRating(Math.max(0, current - RATING_PENALTY_INVALID_PROOF));
            userProfileRepository.save(profile);
        });
    }

    private boolean validateForensicImage(String fileName, Integer width, Integer height) {
        if (isBlank(fileName) || width == null || height == null) {
            return false;
        }
        int dotIndex = fileName.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == fileName.length() - 1) {
            return false;
        }
        String ext = fileName.substring(dotIndex + 1).toLowerCase();
        if (!ALLOWED_EXTENSIONS.contains(ext)) {
            return false;
        }
        if (width < 480 || height < 480) {
            return false;
        }
        double ratio = (double) Math.max(width, height) / (double) Math.min(width, height);
        return ratio >= 1.2 && ratio <= 2.8;
    }

    private void validateScores(Integer homeScore, Integer awayScore) {
        if (homeScore == null || awayScore == null || homeScore < 0 || awayScore < 0 || homeScore > 99 || awayScore > 99) {
            throw new IllegalArgumentException("Valid non-negative scores are required.");
        }
    }

    private Fixture getFixtureOrThrow(Long fixtureId) {
        return fixtureRepository.findById(fixtureId)
                .orElseThrow(() -> new IllegalArgumentException("Fixture not found with ID: " + fixtureId));
    }

    private MatchSession getOrCreateSession(Fixture fixture) {
        return matchSessionRepository.findByFixtureId(fixture.getId())
                .orElseGet(() -> matchSessionRepository.save(
                        MatchSession.builder()
                                .fixtureId(fixture.getId())
                                .leagueId(fixture.getLeagueId())
                                .homeUserId(fixture.getHomeTeamId())
                                .awayUserId(fixture.getAwayTeamId())
                                .status(MatchSessionStatus.IDLE)
                                .build()
                ));
    }

    private boolean isFixtureParticipant(Fixture fixture, Long userId) {
        if (userId == null) return false;
        boolean directMatch = userId.equals(fixture.getHomeTeamId()) || userId.equals(fixture.getAwayTeamId());
        if (!directMatch) return false;
        return participantRepository.existsByLeagueIdAndUserId(fixture.getLeagueId(), userId);
    }

    private void ensureParticipant(Fixture fixture, Long userId) {
        if (!isFixtureParticipant(fixture, userId)) {
            throw new SecurityException("Only participants of this fixture can perform this match action.");
        }
    }

    private Long getOpponentUserId(Fixture fixture, Long userId) {
        if (userId.equals(fixture.getHomeTeamId())) return fixture.getAwayTeamId();
        if (userId.equals(fixture.getAwayTeamId())) return fixture.getHomeTeamId();
        throw new IllegalArgumentException("User is not part of this fixture.");
    }

    private boolean isFixtureActiveForPlay(Fixture fixture, MatchSession session) {
        MatchStatus status = fixture.getStatus();
        boolean finalizedFixture = status == MatchStatus.COMPLETED;
        boolean finalizedSession = session.getStatus() == MatchSessionStatus.COMPLETED
                || session.getStatus() == MatchSessionStatus.FORFEITED;
        return !finalizedFixture && !finalizedSession;
    }

    private boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private MatchSessionResponse toResponse(MatchSession session, boolean canSeeToMatchButton) {
        List<String> actions = switch (session.getStatus()) {
            case IDLE -> List.of("TO_MATCH");
            case WAITING_OPPONENT -> List.of("JOIN_MATCH", "POKE_OPPONENT");
            case IN_MATCH, UPLOAD_WINDOW -> List.of("UPLOAD_SCREENSHOTS", "FORFEIT", "GAMING_PREREQUISITES");
            case DISPUTED -> List.of("COMPLAIN", "UPLOAD_SCREENSHOTS", "GAMING_PREREQUISITES");
            case COMPLETED, FORFEITED -> List.of();
        };

        return new MatchSessionResponse(
                session.getFixtureId(),
                session.getLeagueId(),
                canSeeToMatchButton,
                session.getStatus(),
                session.getInitiatorUserId(),
                session.getJoinDeadline(),
                session.getMatchDeadline(),
                session.getOpponentUploadDeadline(),
                session.getRoomChatChannelId(),
                session.getFirstHomeScore(),
                session.getFirstAwayScore(),
                session.getSecondHomeScore(),
                session.getSecondAwayScore(),
                session.getForfeitedByUserId(),
                session.getDisputeReason(),
                actions
        );
    }
}