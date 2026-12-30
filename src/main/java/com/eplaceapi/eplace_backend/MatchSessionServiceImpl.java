package com.eplaceapi.eplace_backend;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
public class MatchSessionServiceImpl implements MatchSessionService {

    private static final int JOIN_WINDOW_MINUTES = 5;
    private static final int MATCH_WINDOW_MINUTES = 30;
    private static final int OPPONENT_UPLOAD_WINDOW_MINUTES = 2;
    private static final int FORFEIT_LOSER_GOALS = 0;
    private static final int FORFEIT_WINNER_GOALS = 3;
    private static final int AUTO_DISPUTE_PENALTY_PERCENT = -25;
    private static final Set<String> AUTO_DISQUALIFY_CODES = Set.of(
            "EXT_INVALID",
            "FT_EXT_INVALID",
            "SUSPICIOUS_FILENAME",
            "NEGATIVE_PLAY_TIME"
    );

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("png", "jpg", "jpeg");
    private static final DateTimeFormatter AUDIT_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final MatchSessionRepository matchSessionRepository;
    private final FixtureRepository fixtureRepository;
    private final OcrVerificationService ocrVerificationService;
    private final UserRepository userRepository;
    private final LeagueParticipantRepository participantRepository;
    private final RatingService ratingService;
    private final NotificationService notificationService;
    private final LeagueFixtureService leagueFixtureService;
    private final MatchDisputeRepository matchDisputeRepository;
    private final LeagueRepository leagueRepository;
    private final Long adminUserId;

    public MatchSessionServiceImpl(
            MatchSessionRepository matchSessionRepository,
            FixtureRepository fixtureRepository,
            OcrVerificationService ocrVerificationService,
            UserRepository userRepository,
            LeagueParticipantRepository participantRepository,
            RatingService ratingService,
            NotificationService notificationService,
            LeagueFixtureService leagueFixtureService,
            MatchDisputeRepository matchDisputeRepository,
            LeagueRepository leagueRepository,
            @Value("${eplace.admin.user-id:1}") Long adminUserId
    ) {
        this.matchSessionRepository = matchSessionRepository;
        this.fixtureRepository = fixtureRepository;
        this.ocrVerificationService = ocrVerificationService;
        this.userRepository = userRepository;
        this.participantRepository = participantRepository;
        this.ratingService = ratingService;
        this.notificationService = notificationService;
        this.leagueFixtureService = leagueFixtureService;
        this.matchDisputeRepository = matchDisputeRepository;
        this.leagueRepository = leagueRepository;
        this.adminUserId = adminUserId;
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
        if (request == null || !request.confirmed()) {
            throw new IllegalArgumentException("Match readiness was not confirmed.");
        }

        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, userId);
        ratingService.ensureActiveParticipantAllowedToPlay(userId, fixture.getLeagueId());

        MatchSession session = getOrCreateSession(fixture);
        ensureNotFinalized(fixture, session);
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

        log.info("[SESSION_AUDIT] stage=TO_MATCH fixtureId={} userId={} opponentId={} sessionStatus={}",
                fixtureId, userId, opponentId, session.getStatus());

        notificationService.sendNotificationToUser(
                opponentId,
                userId,
                "Opponent Ready to Play!",
                "Your opponent pressed To Match. You have " + JOIN_WINDOW_MINUTES + " minutes to join before the timer resets."
        );

        return toResponse(session, true);
    }

    private void penalizeAutoDispute(Long userId, Long fixtureId, String code) {
        if (userId == null) return;
        ratingService.applyRatingChange(
                userId,
                AUTO_DISPUTE_PENALTY_PERCENT,
                "AUTO_DISPUTE_PENALTY:" + code,
                "AUTO_DISPUTE_25:" + fixtureId + ":" + userId
        );
    }

    private void autoResolveInFavorOfHonestPlayer(
            Fixture fixture,
            MatchSession session,
            MatchDispute dispute,
            Long cheaterUserId,
            int honestHomeScore,
            int honestAwayScore,
            String causeCode,
            String causeReason,
            LocalDateTime now
    ) {
        String cheaterName = getUsername(cheaterUserId);
        Long honestUserId = getOpponentUserId(fixture, cheaterUserId);
        String honestName = getUsername(honestUserId);

        String summary = String.format(
                "Auto-resolved: %s penalized 25%% (%s: %s). Accepted %s's score (%d-%d).",
                cheaterName, causeCode, causeReason, honestName, honestHomeScore, honestAwayScore
        );

        dispute.setStatus(MatchDispute.DisputeStatus.AUTO_RESOLVED);
        dispute.setAutoResolved(true);
        dispute.setPenalizedUserId(cheaterUserId);
        dispute.setPenalizedUsername(cheaterName);
        dispute.setPenaltyPercent(AUTO_DISPUTE_PENALTY_PERCENT);
        dispute.setDisputeCauseCode("AUTO_RESOLVED:" + causeCode);
        dispute.setDisputeSummary(summary);
        dispute.setResolvedHomeScore(honestHomeScore);
        dispute.setResolvedAwayScore(honestAwayScore);
        dispute.setResolutionNote(summary);
        dispute.setResolvedAt(now);
        matchDisputeRepository.saveAndFlush(dispute);

        finalizeMatchResult(fixture, session, honestHomeScore, honestAwayScore, MatchSessionStatus.COMPLETED, cheaterUserId);
        notificationService.sendMatchDisputedAdminNotification(
                adminUserId,
                dispute.getFixtureId(),
                dispute.getLeagueName(),
                "AUTO_RESOLVED:" + causeCode,
                buildAdminDisputeDetails(dispute, now)
        );
    }

    private void autoResolveBothInvalid(
            Fixture fixture,
            MatchSession session,
            MatchDispute dispute,
            String thisCode,
            String thisReason,
            String oppCode,
            LocalDateTime now
    ) {
        Long homeId = fixture.getHomeTeamId();
        Long awayId = fixture.getAwayTeamId();
        String homeName = getUsername(homeId);
        String awayName = getUsername(awayId);

        penalizeAutoDispute(homeId, fixture.getId(), "BOTH_INVALID:" + thisCode);
        penalizeAutoDispute(awayId, fixture.getId(), "BOTH_INVALID:" + oppCode);

        String summary = String.format(
                "Auto-resolved (BOTH_INVALID): Both %s and %s uploaded invalid proofs (%s vs %s). "
                        + "Both players penalized -25%% rating. Sent to admin for further review.",
                homeName, awayName, thisCode, oppCode
        );

        dispute.setStatus(MatchDispute.DisputeStatus.AUTO_RESOLVED);
        dispute.setAutoResolved(true);
        dispute.setPenalizedUserId(homeId);
        dispute.setPenalizedUsername(homeName);
        dispute.setSecondPenalizedUserId(awayId);
        dispute.setSecondPenalizedUsername(awayName);
        dispute.setPenaltyPercent(AUTO_DISPUTE_PENALTY_PERCENT);
        dispute.setDisputeCauseCode("AUTO_RESOLVED:BOTH_INVALID");
        dispute.setDisputeSummary(summary);
        dispute.setResolutionNote(summary);
        dispute.setResolvedAt(now);
        matchDisputeRepository.saveAndFlush(dispute);

        session.setStatus(MatchSessionStatus.DISPUTED);
        session.setDisputeReason(summary);
        matchSessionRepository.save(session);

        notificationService.sendMatchDisputedAdminNotification(
                adminUserId,
                dispute.getFixtureId(),
                dispute.getLeagueName(),
                "AUTO_RESOLVED:BOTH_INVALID",
                buildAdminDisputeDetails(dispute, now)
        );
    }

    @Override
    @Transactional(noRollbackFor = {IllegalArgumentException.class, IllegalStateException.class})
    public MatchSessionResponse submitScreenshotsWithOcr(
            Long fixtureId,
            Long userId,
            MultipartFile historyFile,
            MultipartFile fullTimeFile
    ) {
        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, userId);

        Long leagueId = fixture.getLeagueId();
        if (!participantRepository.existsByLeagueIdAndUserId(leagueId, fixture.getHomeTeamId())
                || !participantRepository.existsByLeagueIdAndUserId(leagueId, fixture.getAwayTeamId())) {
            throw new IllegalStateException("Fixture participants do not match league " + leagueId);
        }

        ratingService.ensureActiveParticipantAllowedToPlay(userId, leagueId);

        MatchSession session = getOrCreateSession(fixture);
        ensureNotFinalized(fixture, session);
        LocalDateTime now = LocalDateTime.now();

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

        log.info("[SESSION_AUDIT] stage=OCR_START fixtureId={} userId={} sessionStatus={} homeHandle={} awayHandle={} opponentJoinedAt={}",
                fixtureId, userId, session.getStatus(), homeHandle, awayHandle, session.getOpponentJoinedAt());

        OcrVerificationService.VerificationResult ocr = ocrVerificationService.verifyMatchProof(
                historyFile,
                fullTimeFile,
                homeHandle,
                awayHandle,
                session.getOpponentJoinedAt()
        );

        MatchDispute dispute = saveOcrProofSnapshot(
                fixture, session, homeHandle, awayHandle, userId, now, ocr, historyFile, fullTimeFile
        );

        boolean isHome = userId.equals(fixture.getHomeTeamId());
        String oppFailCode = isHome ? dispute.getAwayFailureCode() : dispute.getHomeFailureCode();
        String oppOcrScore = isHome ? dispute.getAwayOcrScore() : dispute.getHomeOcrScore();
        boolean oppAlreadyAutoDisqualified = !isBlank(oppFailCode) && AUTO_DISQUALIFY_CODES.contains(oppFailCode);
        boolean thisAutoDisqualified = !isBlank(ocr.failureCode()) && AUTO_DISQUALIFY_CODES.contains(ocr.failureCode());

        boolean oppAlreadyFailed = !isBlank(oppFailCode);

        if (!ocr.valid() || ocr.resolvedHomeScore() == null || ocr.resolvedAwayScore() == null) {
            String causeCode = !isBlank(ocr.failureCode()) ? ocr.failureCode() : "OCR_VERIFICATION_FAILED";
            String causeSummary = !isBlank(ocr.rejectionReason())
                    ? ocr.rejectionReason()
                    : "OCR verification failed for uploaded screenshot.";

            // Rule #3: BOTH players submitted invalid screenshots -> AUTO_RESOLVED, -25% each, notify admin for review
            if (oppAlreadyFailed) {
                autoResolveBothInvalid(fixture, session, dispute, causeCode, causeSummary, oppFailCode, now);
                throw new IllegalArgumentException(
                        "Both players submitted invalid proofs. Both ratings reduced by 25% and sent to admin for review."
                );
            }

            // Rule #2: This player triggered auto-disqualification (wrong ext/path/filename or negative play time)
            if (thisAutoDisqualified) {
                penalizeAutoDispute(userId, fixtureId, causeCode);

                // Honest opponent already uploaded valid proof -> AUTO-RESOLVE immediately!
                if (!isBlank(oppOcrScore) && session.getFirstUploaderUserId() != null
                        && !session.getFirstUploaderUserId().equals(userId)
                        && session.getFirstHomeScore() != null && session.getFirstAwayScore() != null) {
                    autoResolveInFavorOfHonestPlayer(
                            fixture, session, dispute, userId,
                            session.getFirstHomeScore(), session.getFirstAwayScore(),
                            causeCode, causeSummary, now
                    );
                    return toResponse(session, true);
                }

                // First uploader failed ext/path/filename -> penalize -25%, notify admin, keep open for opponent
                dispute.setStatus(MatchDispute.DisputeStatus.CAPTURING);
                dispute.setPenalizedUserId(userId);
                dispute.setPenalizedUsername(getUsername(userId));
                dispute.setPenaltyPercent(AUTO_DISPUTE_PENALTY_PERCENT);
                dispute.setDisputeCauseCode("AUTO_DISQUALIFIED_AWAITING_OPPONENT:" + causeCode);
                dispute.setDisputeSummary(causeSummary + " Waiting for opponent's valid screenshot to auto-complete.");
                matchDisputeRepository.saveAndFlush(dispute);

                notificationService.sendMatchDisputedAdminNotification(
                        adminUserId,
                        dispute.getFixtureId(),
                        dispute.getLeagueName(),
                        "AUTO_RESOLVED_PENDING_OPP:" + causeCode,
                        buildAdminDisputeDetails(dispute, now)
                );
                throw new IllegalArgumentException(causeSummary + " Rating reduced by 25%.");
            }

            log.warn("[SESSION_AUDIT] stage=OCR_FAIL fixtureId={} userId={} hash={} code={} reason={}",
                    fixtureId, userId, shortHash(ocr.historySha256()), causeCode, causeSummary);
            escalateDisputeAndNotifyAdmin(dispute, causeCode, causeSummary, now);
            penalizeFakeOrDisputedProof(userId, fixtureId, now, causeCode);
            throw new IllegalArgumentException(causeSummary + " Rating reduced by 20%.");
        }

         if (oppAlreadyAutoDisqualified) {
            Long cheaterId = getOpponentUserId(fixture, userId);
            String oppReason = isHome ? dispute.getAwayFailureReason() : dispute.getHomeFailureReason();
            autoResolveInFavorOfHonestPlayer(
                    fixture, session, dispute, cheaterId,
                    ocr.resolvedHomeScore(), ocr.resolvedAwayScore(),
                    oppFailCode,
                    !isBlank(oppReason) ? oppReason : "Opponent failed integrity checks (" + oppFailCode + ").",
                    now
            );
            return toResponse(session, true);
        }

        log.info("[SESSION_AUDIT] stage=OCR_OK fixtureId={} userId={} hash={} scores={}-{}",
                fixtureId, userId, shortHash(ocr.historySha256()), ocr.resolvedHomeScore(), ocr.resolvedAwayScore());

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
        ratingService.ensureActiveParticipantAllowedToPlay(opponentUserId, fixture.getLeagueId());

        MatchSession session = getOrCreateSession(fixture);
        ensureNotFinalized(fixture, session);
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

        log.info("[SESSION_AUDIT] stage=JOIN fixtureId={} opponentId={} sessionStatus={} deadline={}",
                fixtureId, opponentUserId, session.getStatus(), session.getMatchDeadline());

        notificationService.sendNotificationToUser(
                session.getInitiatorUserId(),
                opponentUserId,
                "Opponent Joined — 30m Match Timer Started!",
                "Your opponent joined the match. You have 30 minutes to play and upload results. Use the room code chat bubble without leaving eFootball."
        );

        return toResponse(session, true);
    }

    @Override
    @Transactional(noRollbackFor = {IllegalArgumentException.class, IllegalStateException.class})
    public MatchSessionResponse submitResults(Long fixtureId, Long userId, SubmitMatchResultRequest request) {
        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, userId);
        ratingService.ensureActiveParticipantAllowedToPlay(userId, fixture.getLeagueId());

        MatchSession session = getOrCreateSession(fixture);
        ensureNotFinalized(fixture, session);
        LocalDateTime now = LocalDateTime.now();

        if (session.getStatus() != MatchSessionStatus.IN_MATCH
                && session.getStatus() != MatchSessionStatus.UPLOAD_WINDOW
                && session.getStatus() != MatchSessionStatus.DISPUTED) {
            throw new IllegalStateException("Result uploads are not open in status: " + session.getStatus());
        }

        validateScores(request.homeScore(), request.awayScore());

        if (isBlank(request.historyFileName()) || isBlank(request.historySha256())) {
            log.warn("[SESSION_AUDIT] stage=MISSING_PROOF fixtureId={} userId={}", fixtureId, userId);
            penalizeFakeOrDisputedProof(userId, fixtureId, now, "MISSING_HISTORY_PROOF");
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
            log.warn("[SESSION_AUDIT] stage=FORENSIC_FAIL fixtureId={} userId={} histHash={} ftHash={}",
                    fixtureId, userId, shortHash(request.historySha256()), shortHash(request.fullTimeSha256()));
            penalizeFakeOrDisputedProof(userId, fixtureId, now, "FORENSIC_PROOF_FAILED");
            session.setStatus(MatchSessionStatus.DISPUTED);
            session.setDisputeReason("Screenshot failed forensic file/dimension checks.");
            matchSessionRepository.save(session);

            MatchDispute dispute = saveRequestProofSnapshot(
                    fixture,
                    session,
                    userId,
                    now,
                    request,
                    "FORENSIC_PROOF_FAILED",
                    "Screenshot failed forensic file/dimension checks."
            );
            escalateDisputeAndNotifyAdmin(
                    dispute,
                    "FORENSIC_PROOF_FAILED",
                    "User " + getUsername(userId) + " uploaded a screenshot failing extension/dimension checks ("
                            + request.historyFileName() + ", "
                            + formatDims(request.historyWidth(), request.historyHeight()) + ").",
                    now
            );

            throw new IllegalStateException("Uploaded screenshot failed verification checks. Your rating was reduced by 20%.");
        }

        if (session.getFirstUploaderUserId() == null) {
            session.setFirstUploaderUserId(userId);
            session.setFirstUploadAt(now);
            session.setFirstHomeScore(request.homeScore());
            session.setFirstAwayScore(request.awayScore());
            session.setOpponentUploadDeadline(now.plusMinutes(OPPONENT_UPLOAD_WINDOW_MINUTES));
            session.setStatus(MatchSessionStatus.UPLOAD_WINDOW);
            matchSessionRepository.save(session);

            log.info("[SESSION_AUDIT] stage=FIRST_UPLOAD fixtureId={} userId={} hash={} scores={}-{} deadline={}",
                    fixtureId, userId, shortHash(request.historySha256()),
                    request.homeScore(), request.awayScore(), session.getOpponentUploadDeadline());

            Long opponentId = getOpponentUserId(fixture, userId);
            notificationService.sendNotificationToUser(
                    opponentId,
                    userId,
                    "Opponent Uploaded Result — 2 Minutes Left!",
                    "Your opponent uploaded match screenshots. Upload yours within 2 minutes or you will face a 15% rating penalty."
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

        log.info("[SESSION_AUDIT] stage=SECOND_UPLOAD fixtureId={} firstUser={} secondUser={} firstScores={}-{} secondScores={}-{} match={} hash={}",
                fixtureId, session.getFirstUploaderUserId(), userId,
                session.getFirstHomeScore(), session.getFirstAwayScore(),
                request.homeScore(), request.awayScore(), scoresMatch, shortHash(request.historySha256()));

        if (scoresMatch) {
            Long[] penalizedHolder = new Long[1];
            matchDisputeRepository.findByFixtureId(fixtureId).ifPresent(d -> {
                penalizedHolder[0] = d.getPenalizedUserId();
                if (d.getStatus() == MatchDispute.DisputeStatus.CAPTURING
                        || d.getStatus() == MatchDispute.DisputeStatus.PENDING) {
                    boolean wasPending = (d.getStatus() == MatchDispute.DisputeStatus.PENDING);
                    boolean hasPenalty = d.getPenalizedUserId() != null
                            || d.getSecondPenalizedUserId() != null
                            || d.isAutoResolved();

                    d.setStatus(hasPenalty
                            ? MatchDispute.DisputeStatus.AUTO_RESOLVED
                            : MatchDispute.DisputeStatus.COMPLETED_VERIFIED);
                    d.setAutoResolved(hasPenalty || wasPending);
                    d.setResolvedHomeScore(request.homeScore());
                    d.setResolvedAwayScore(request.awayScore());
                    d.setResolutionNote(wasPending
                            ? "Auto-closed: both players subsequently uploaded valid matching OCR proofs ("
                            + request.homeScore() + "-" + request.awayScore() + ")."
                            : "Both players' OCR proofs matched.");
                    d.setResolvedAt(now);
                    matchDisputeRepository.saveAndFlush(d);

                    if (wasPending) {
                        notificationService.sendMatchDisputedAdminNotification(
                                adminUserId,
                                d.getFixtureId(),
                                d.getLeagueName(),
                                "DISPUTE_AUTO_CLOSED_MATCHED",
                                "Previously PENDING dispute #" + d.getId()
                                        + " was auto-closed because valid matching OCR proofs were uploaded ("
                                        + request.homeScore() + "-" + request.awayScore() + ").\n\n"
                                        + buildAdminDisputeDetails(d, now)
                        );
                    }
                }
            });

            session.setDisputeReason(null);
            finalizeMatchResult(fixture, session, request.homeScore(), request.awayScore(),
                    MatchSessionStatus.COMPLETED, penalizedHolder[0]);
             } else {
            penalizeFakeOrDisputedProof(userId, fixtureId, now, "SCORE_CONFLICT_DISPUTE");
            session.setStatus(MatchSessionStatus.DISPUTED);
            session.setDisputeReason("Submitted scores conflict between players.");
            matchSessionRepository.save(session);

            String firstUser = getUsername(session.getFirstUploaderUserId());
            String secondUser = getUsername(userId);
            String summary = String.format(
                    "Score mismatch: %s submitted %d-%d, while %s submitted %d-%d.",
                    firstUser, session.getFirstHomeScore(), session.getFirstAwayScore(),
                    secondUser, request.homeScore(), request.awayScore()
            );

            MatchDispute dispute = getOrCreateDispute(
                    fixture,
                    session,
                    getUsername(fixture.getHomeTeamId()),
                    getUsername(fixture.getAwayTeamId()),
                    now
            );
            if (dispute.getFirstUploaderUserId() == null) {
                dispute.setFirstUploaderUserId(session.getFirstUploaderUserId());
                dispute.setFirstUploaderUsername(firstUser);
                dispute.setFirstUploadedAt(session.getFirstUploadAt());
            }
            escalateDisputeAndNotifyAdmin(dispute, "SCORE_MISMATCH", summary, now);
        }

        return toResponse(session, true);
    }

    @Override
    @Transactional
    public MatchSessionResponse forfeitMatch(Long fixtureId, Long forfeitingUserId, ForfeitMatchRequest request) {
        if (request == null || !request.confirmDefeat()) {
            throw new IllegalArgumentException("You must confirm the 3-0 defeat before forfeiting.");
        }

        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, forfeitingUserId);
        ratingService.ensureActiveParticipantAllowedToPlay(forfeitingUserId, fixture.getLeagueId());

        MatchSession session = getOrCreateSession(fixture);
        ensureNotFinalized(fixture, session);

        Long winnerUserId = getOpponentUserId(fixture, forfeitingUserId);
        boolean forfeiterIsHome = forfeitingUserId.equals(fixture.getHomeTeamId());

        int homeGoals = forfeiterIsHome ? FORFEIT_LOSER_GOALS : FORFEIT_WINNER_GOALS;
        int awayGoals = forfeiterIsHome ? FORFEIT_WINNER_GOALS : FORFEIT_LOSER_GOALS;

        session.setForfeitedByUserId(forfeitingUserId);
        finalizeMatchResult(fixture, session, homeGoals, awayGoals, MatchSessionStatus.FORFEITED);

        log.info("[SESSION_AUDIT] stage=FORFEIT fixtureId={} forfeiterId={} winnerId={} score={}-{}",
                fixtureId, forfeitingUserId, winnerUserId, homeGoals, awayGoals);

        notificationService.sendNotificationToUser(
                winnerUserId,
                forfeitingUserId,
                "Opponent Forfeited — 3-0 Win Recorded",
                "Your opponent forfeited the match. A 3-0 victory has been applied to the standings."
        );

        return toResponse(session, true);
    }

    @Override
    @Transactional(noRollbackFor = {IllegalArgumentException.class, IllegalStateException.class})
    public MatchSessionResponse fileComplaint(Long fixtureId, Long complainantUserId, ComplaintRequest request) {
        Fixture fixture = getFixtureOrThrow(fixtureId);
        ensureParticipant(fixture, complainantUserId);
        ratingService.ensureActiveParticipantAllowedToPlay(complainantUserId, fixture.getLeagueId());

        MatchSession session = getOrCreateSession(fixture);
        ensureNotFinalized(fixture, session);
        LocalDateTime now = LocalDateTime.now();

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
            log.warn("[SESSION_AUDIT] stage=COMPLAINT_REJECTED fixtureId={} userId={} histHash={} ftHash={}",
                    fixtureId, complainantUserId, shortHash(request.historySha256()), shortHash(request.fullTimeSha256()));
            penalizeFakeOrDisputedProof(complainantUserId, fixtureId, now, "INVALID_COMPLAINT_PROOF");
            throw new IllegalStateException(
                    "Complaint rejected: both valid Match History and Full Time screenshots are required, and failed/AI-altered files reduce your rating by 20%."
            );
        }

        String complaintReason = isBlank(request.reason())
                ? "Escalated with verified Match History and Full Time screenshots."
                : request.reason().trim();

        session.setStatus(MatchSessionStatus.DISPUTED);
        session.setDisputeReason(complaintReason);
        matchSessionRepository.save(session);

        String complainantName = getUsername(complainantUserId);
        MatchDispute dispute = getOrCreateDispute(
                fixture,
                session,
                getUsername(fixture.getHomeTeamId()),
                getUsername(fixture.getAwayTeamId()),
                now
        );
        applyFileSnapshot(
                dispute,
                complainantUserId.equals(fixture.getHomeTeamId()),
                request.historyFileName(),
                extractExt(request.historyFileName()),
                request.historyWidth(),
                request.historyHeight(),
                request.fullTimeFileName(),
                extractExt(request.fullTimeFileName()),
                request.fullTimeWidth(),
                request.fullTimeHeight(),
                now
        );
        if (dispute.getFirstUploaderUserId() == null) {
            dispute.setFirstUploaderUserId(complainantUserId);
            dispute.setFirstUploaderUsername(complainantName);
            dispute.setFirstUploadedAt(now);
        }
        escalateDisputeAndNotifyAdmin(
                dispute,
                "PLAYER_COMPLAINT",
                "Complaint by " + complainantName + ": " + complaintReason,
                now
        );

        log.info("[SESSION_AUDIT] stage=COMPLAINT_FILED fixtureId={} userId={} histHash={} ftHash={}",
                fixtureId, complainantUserId, shortHash(request.historySha256()), shortHash(request.fullTimeSha256()));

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
                        "Once one player uploads screenshots, the opponent has 2 minutes to upload theirs before the 15% missed-upload penalty applies.",
                        "Forfeiting counts as an immediate 3-0 defeat.",
                        "Dispute complaints require BOTH Match History and Full Time screenshots passing dimension and file extension checks.",
                        "Uploading fake/AI-edited screenshots or disputed proof lowers your rating by 20%."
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
            log.info("[SESSION_AUDIT] stage=EXPIRED_JOIN fixtureId={}", s.getFixtureId());
        }

        List<MatchSession> expiredUploads = matchSessionRepository
                .findByStatusAndOpponentUploadDeadlineBefore(MatchSessionStatus.UPLOAD_WINDOW, now);
        for (MatchSession s : expiredUploads) {
            if (isTerminalSessionStatus(s.getStatus())) {
                continue;
            }
            Fixture fixture = getFixtureOrThrow(s.getFixtureId());
            if (fixture.getStatus() == MatchStatus.COMPLETED) {
                s.setStatus(MatchSessionStatus.COMPLETED);
                matchSessionRepository.save(s);
                continue;
            }
            if (s.getFirstUploaderUserId() != null && s.getSecondUploaderUserId() == null) {
                Long missingOpponentId = getOpponentUserId(fixture, s.getFirstUploaderUserId());
                ratingService.applyRatingChange(
                        missingOpponentId,
                        RatingService.MISSED_2MIN_UPLOAD_PENALTY,
                        "MISSED_2MIN_UPLOAD_PENALTY",
                        "MISSED_2MIN_UPLOAD:" + s.getFixtureId() + ":" + missingOpponentId
                );
            }

            if (s.getFirstHomeScore() != null && s.getFirstAwayScore() != null) {
                log.info("[SESSION_AUDIT] stage=EXPIRED_UPLOAD_FINALIZE fixtureId={} scores={}-{}",
                        s.getFixtureId(), s.getFirstHomeScore(), s.getFirstAwayScore());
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
                log.info("[SESSION_AUDIT] stage=EXPIRED_MATCH fixtureId={}", s.getFixtureId());
            }
        }
    }


    // ---- Dispute capture & admin notification helpers ----

    private MatchDispute getOrCreateDispute(
            Fixture fixture,
            MatchSession session,
            String homeUsername,
            String awayUsername,
            LocalDateTime now
    ) {
        String leagueName = leagueRepository.findById(fixture.getLeagueId())
                .map(League::getName)
                .orElse("League #" + fixture.getLeagueId());
        String matchName = homeUsername + " vs " + awayUsername
                + " (R" + fixture.getRoundNumber() + " • Fixture #" + fixture.getId() + ")";

        MatchDispute dispute = matchDisputeRepository.findByFixtureId(fixture.getId())
                .orElseGet(() -> MatchDispute.builder()
                        .fixtureId(fixture.getId())
                        .leagueId(fixture.getLeagueId())
                        .leagueName(leagueName)
                        .matchName(matchName)
                        .roundNumber(fixture.getRoundNumber())
                        .matchStartedAt(session != null ? session.getOpponentJoinedAt() : null)
                        .homeUserId(fixture.getHomeTeamId())
                        .homeUsername(homeUsername)
                        .awayUserId(fixture.getAwayTeamId())
                        .awayUsername(awayUsername)
                        .status(MatchDispute.DisputeStatus.CAPTURING)
                        .createdAt(now)
                        .build());

        if (dispute.getMatchStartedAt() == null && session != null && session.getOpponentJoinedAt() != null) {
            dispute.setMatchStartedAt(session.getOpponentJoinedAt());
        }
        if (isBlank(dispute.getMatchName())) {
            dispute.setMatchName(matchName);
        }
        return dispute;
    }

    private MatchDispute saveOcrProofSnapshot(
            Fixture fixture,
            MatchSession session,
            String homeHandle,
            String awayHandle,
            Long uploaderId,
            LocalDateTime now,
            OcrVerificationService.VerificationResult ocr,
            MultipartFile historyFile,
            MultipartFile fullTimeFile
    ) {
        MatchDispute d = getOrCreateDispute(fixture, session, homeHandle, awayHandle, now);
        boolean isHome = uploaderId.equals(fixture.getHomeTeamId());
        String uploaderName = isHome ? homeHandle : awayHandle;

        if (d.getFirstUploaderUserId() == null) {
            d.setFirstUploaderUserId(uploaderId);
            d.setFirstUploaderUsername(uploaderName);
            d.setFirstUploadedAt(now);
        }

        if (ocr.matchedPlayedAt() != null && d.getPlayedAt() == null) {
            d.setPlayedAt(ocr.matchedPlayedAt());
        }

        String histName = !isBlank(ocr.historyFilename())
                ? ocr.historyFilename()
                : (historyFile != null ? historyFile.getOriginalFilename() : null);
        String histExt = !isBlank(ocr.historyExtension()) ? ocr.historyExtension() : extractExt(histName);

        String ftName = !isBlank(ocr.fullTimeFilename())
                ? ocr.fullTimeFilename()
                : (fullTimeFile != null ? fullTimeFile.getOriginalFilename() : null);
        String ftExt = !isBlank(ocr.fullTimeExtension()) ? ocr.fullTimeExtension() : extractExt(ftName);

        String combinedFilename = combinePair("hist", histName, "ft", ftName);
        String combinedExt = combinePair("hist", histExt, "ft", ftExt);
        String combinedDims = combinePair(
                "hist", formatDims(ocr.historyWidth(), ocr.historyHeight()),
                "ft", (ocr.fullTimeWidth() != null && ocr.fullTimeHeight() != null)
                        ? formatDims(ocr.fullTimeWidth(), ocr.fullTimeHeight())
                        : null
        );
        String ocrScore = (ocr.resolvedHomeScore() != null && ocr.resolvedAwayScore() != null)
                ? ocr.resolvedHomeScore() + "-" + ocr.resolvedAwayScore()
                : null;
        String warnings = mergeWarnings(ocr.warningFlags(), histName, ftName);

        if (isHome) {
            d.setHomeResultDots(ocr.matchedDots());
            d.setHomeExtractedTeams(ocr.matchedTeams());
            d.setHomeFilename(combinedFilename);
            d.setHomeExtension(combinedExt);
            d.setHomeDimensions(combinedDims);
            d.setHomeOcrScore(ocrScore);
            d.setHomeFailureCode(ocr.failureCode());
            d.setHomeFailureReason(ocr.rejectionReason());
            d.setHomeWarningFlags(warnings);
            d.setHomeTsvExtract(ocr.tsvExtract());
            d.setHomeUploadedAt(now);
        } else {
            d.setAwayResultDots(ocr.matchedDots());
            d.setAwayExtractedTeams(ocr.matchedTeams());
            d.setAwayFilename(combinedFilename);
            d.setAwayExtension(combinedExt);
            d.setAwayDimensions(combinedDims);
            d.setAwayOcrScore(ocrScore);
            d.setAwayFailureCode(ocr.failureCode());
            d.setAwayFailureReason(ocr.rejectionReason());
            d.setAwayWarningFlags(warnings);
            d.setAwayTsvExtract(ocr.tsvExtract());
            d.setAwayUploadedAt(now);
        }

        return matchDisputeRepository.save(d);
    }

    private MatchDispute saveRequestProofSnapshot(
            Fixture fixture,
            MatchSession session,
            Long uploaderId,
            LocalDateTime now,
            SubmitMatchResultRequest request,
            String failureCode,
            String failureReason
    ) {
        String homeHandle = getUsername(fixture.getHomeTeamId());
        String awayHandle = getUsername(fixture.getAwayTeamId());
        MatchDispute d = getOrCreateDispute(fixture, session, homeHandle, awayHandle, now);
        boolean isHome = uploaderId.equals(fixture.getHomeTeamId());

        if (d.getFirstUploaderUserId() == null) {
            d.setFirstUploaderUserId(uploaderId);
            d.setFirstUploaderUsername(isHome ? homeHandle : awayHandle);
            d.setFirstUploadedAt(now);
        }

        applyFileSnapshot(
                d,
                isHome,
                request.historyFileName(),
                extractExt(request.historyFileName()),
                request.historyWidth(),
                request.historyHeight(),
                request.fullTimeFileName(),
                extractExt(request.fullTimeFileName()),
                request.fullTimeWidth(),
                request.fullTimeHeight(),
                now
        );

        String scoreText = (request.homeScore() != null && request.awayScore() != null)
                ? request.homeScore() + "-" + request.awayScore()
                : null;
        if (isHome) {
            if (isBlank(d.getHomeOcrScore())) d.setHomeOcrScore(scoreText);
            d.setHomeFailureCode(failureCode);
            d.setHomeFailureReason(failureReason);
        } else {
            if (isBlank(d.getAwayOcrScore())) d.setAwayOcrScore(scoreText);
            d.setAwayFailureCode(failureCode);
            d.setAwayFailureReason(failureReason);
        }

        return matchDisputeRepository.save(d);
    }

    private void applyFileSnapshot(
            MatchDispute d,
            boolean isHome,
            String histName,
            String histExt,
            Integer histW,
            Integer histH,
            String ftName,
            String ftExt,
            Integer ftW,
            Integer ftH,
            LocalDateTime now
    ) {
        String combinedFilename = combinePair("hist", histName, "ft", ftName);
        String combinedExt = combinePair("hist", histExt, "ft", ftExt);
        String combinedDims = combinePair(
                "hist", (histW != null && histH != null) ? formatDims(histW, histH) : null,
                "ft", (ftW != null && ftH != null) ? formatDims(ftW, ftH) : null
        );
        String warnings = mergeWarnings(isHome ? d.getHomeWarningFlags() : d.getAwayWarningFlags(), histName, ftName);

        if (isHome) {
            d.setHomeFilename(combinedFilename);
            d.setHomeExtension(combinedExt);
            d.setHomeDimensions(combinedDims);
            d.setHomeWarningFlags(warnings);
            d.setHomeUploadedAt(now);
        } else {
            d.setAwayFilename(combinedFilename);
            d.setAwayExtension(combinedExt);
            d.setAwayDimensions(combinedDims);
            d.setAwayWarningFlags(warnings);
            d.setAwayUploadedAt(now);
        }
    }

    private void escalateDisputeAndNotifyAdmin(
            MatchDispute dispute,
            String causeCode,
            String causeSummary,
            LocalDateTime now
    ) {
        if (dispute.getCreatedAt() == null) {
            dispute.setCreatedAt(now);
        }
        dispute.setStatus(MatchDispute.DisputeStatus.PENDING);
        dispute.setDisputeCauseCode(causeCode);
        dispute.setDisputeSummary(causeSummary);
        matchDisputeRepository.save(dispute);

        notificationService.sendMatchDisputedAdminNotification(
                adminUserId,
                dispute.getFixtureId(),
                dispute.getLeagueName(),
                causeCode,
                buildAdminDisputeDetails(dispute, now)
        );
    }

    private String buildAdminDisputeDetails(MatchDispute d, LocalDateTime now) {
        String dateStr = now.format(AUDIT_DATE_FMT);
        String firstAt = d.getFirstUploadedAt() != null ? d.getFirstUploadedAt().format(AUDIT_DATE_FMT) : "N/A";
        String startedAt = d.getMatchStartedAt() != null ? d.getMatchStartedAt().format(AUDIT_DATE_FMT) : "N/A";
        String playedStr = d.getPlayedAt() != null ? d.getPlayedAt().format(AUDIT_DATE_FMT) : "N/A";


        StringBuilder sb = new StringBuilder();
        sb.append("Match Name: ").append(safe(d.getMatchName())).append('\n');
        sb.append("Played Time (TSV): ").append(playedStr).append('\n');
        sb.append("Date: ").append(dateStr).append('\n');
        sb.append("League: ").append(safe(d.getLeagueName()))
                .append(" | Round ").append(d.getRoundNumber() != null ? d.getRoundNumber() : "?")
                .append(" | Fixture #").append(d.getFixtureId()).append('\n');
        sb.append("Match Started: ").append(startedAt).append('\n');
        sb.append("Players: ").append(safe(d.getHomeUsername())).append(" (HOME) vs ")
                .append(safe(d.getAwayUsername())).append(" (AWAY)").append('\n');
        sb.append("First Uploader: ").append(safe(d.getFirstUploaderUsername()))
                .append(" at ").append(firstAt).append('\n');
        sb.append("Cause: ").append(safe(d.getDisputeCauseCode()))
                .append(" — ").append(safe(d.getDisputeSummary())).append("\n\n");
        if (!isBlank(d.getPenalizedUsername())) {
            sb.append("Penalized: ").append(d.getPenalizedUsername());
            if (!isBlank(d.getSecondPenalizedUsername())) {
                sb.append(" & ").append(d.getSecondPenalizedUsername());
            }
            sb.append(" (").append(d.getPenaltyPercent() != null ? d.getPenaltyPercent() : 0).append("%)\n");
        }

        appendSideDetails(
                sb, "HOME", d.getHomeUsername(), d.getHomeResultDots(),
                d.getHomeFilename(), d.getHomeExtension(), d.getHomeDimensions(),
                d.getHomeOcrScore(), d.getHomeFailureCode(), d.getHomeFailureReason(),
                d.getHomeWarningFlags(), d.getHomeTsvExtract(), d.getHomeUploadedAt()
        );

        sb.append('\n');

        appendSideDetails(
                sb, "AWAY", d.getAwayUsername(), d.getAwayResultDots(),
                d.getAwayFilename(), d.getAwayExtension(), d.getAwayDimensions(),
                d.getAwayOcrScore(), d.getAwayFailureCode(), d.getAwayFailureReason(),
                d.getAwayWarningFlags(), d.getAwayTsvExtract(), d.getAwayUploadedAt()
        );

        return sb.toString().trim();
    }

    private void appendSideDetails(
            StringBuilder sb, String side, String username,
            String filename, String ext, String dims, String resultDots,
            String ocrScore, String failCode, String failReason,
            String warnings, String tsv, LocalDateTime uploadedAt
    ) {
        sb.append("[").append(side).append("] ").append(safe(username))
                .append(uploadedAt != null ? " (uploaded " + uploadedAt.format(AUDIT_DATE_FMT) + ")" : "")
                .append('\n');
        sb.append("  Files: ").append(safe(filename)).append('\n');
        sb.append("  Extensions: ").append(safe(ext)).append('\n');
        sb.append("  Dimensions: ").append(safe(dims)).append('\n');
        sb.append("  OCR Score: ").append(safe(ocrScore)).append('\n');
        sb.append("  Result Dots: ").append(safe(resultDots)).append('\n');
        if (!isBlank(failCode) || !isBlank(failReason)) {
            sb.append("  Failure: ").append(safe(failCode)).append(" — ").append(safe(failReason)).append('\n');
        }
        if (!isBlank(warnings)) {
            sb.append("  Warnings: ").append(warnings).append('\n');
        }
        if (!isBlank(tsv)) {
            sb.append("  TSV Extract:\n").append(tsv).append('\n');
        }
    }

    private String combinePair(String labelA, String valA, String labelB, String valB) {
        boolean hasA = !isBlank(valA);
        boolean hasB = !isBlank(valB);
        if (hasA && hasB) return labelA + ": " + valA + " | " + labelB + ": " + valB;
        if (hasA) return labelA + ": " + valA;
        if (hasB) return labelB + ": " + valB;
        return null;
    }

    private String mergeWarnings(String existing, String histName, String ftName) {
        Set<String> set = new LinkedHashSet<>();
        if (!isBlank(existing)) {
            for (String s : existing.split(",")) {
                if (!s.isBlank()) set.add(s.trim());
            }
        }
        scanFilename(set, histName);
        scanFilename(set, ftName);
        return String.join(",", set);
    }

    private void scanFilename(Set<String> flags, String filename) {
        if (isBlank(filename)) return;
        String lower = filename.toLowerCase();
        if (lower.contains("download")) flags.add("FILENAME_CONTAINS_DOWNLOAD");
        if (lower.contains("whatsapp")) flags.add("FILENAME_FROM_WHATSAPP");
        if (lower.contains("edit") || lower.contains("photoshop") || lower.contains("canva")) {
            flags.add("FILENAME_SUGGESTS_EDIT");
        }
    }

    private String extractExt(String filename) {
        if (isBlank(filename)) return "";
        int dot = filename.lastIndexOf('.');
        return (dot >= 0 && dot < filename.length() - 1) ? filename.substring(dot + 1).toLowerCase() : "";
    }

    private String formatDims(Integer w, Integer h) {
        return (w != null && h != null) ? w + "x" + h : "N/A";
    }

    private String getUsername(Long userId) {
        if (userId == null) return "Unknown";
        return userRepository.findById(userId).map(User::getUsername).orElse("User #" + userId);
    }

    private String safe(String s) {
        return isBlank(s) ? "N/A" : s;
    }

    private void finalizeMatchResult(
            Fixture fixture,
            MatchSession session,
            int homeScore,
            int awayScore,
            MatchSessionStatus finalStatus
    ) {
        finalizeMatchResult(fixture, session, homeScore, awayScore, finalStatus, null);
    }

    private void finalizeMatchResult(
            Fixture fixture,
            MatchSession session,
            int homeScore,
            int awayScore,
            MatchSessionStatus finalStatus,
            Long penalizedUserId
    ) {
        session.setStatus(finalStatus);
        matchSessionRepository.save(session);

        leagueFixtureService.finalizeMatchScore(
                fixture.getId(), homeScore, awayScore, MatchStatus.COMPLETED, penalizedUserId
        );
    }

    private boolean isTerminalSessionStatus(MatchSessionStatus status) {
        return status == MatchSessionStatus.COMPLETED || status == MatchSessionStatus.FORFEITED;
    }

    private void ensureNotFinalized(Fixture fixture, MatchSession session) {
        if (fixture.getStatus() == MatchStatus.COMPLETED) {
            throw new IllegalStateException("This match is already finalized.");
        }
        if (session != null && isTerminalSessionStatus(session.getStatus())) {
            throw new IllegalStateException("This match session is already finalized (" + session.getStatus() + ").");
        }
    }

    private void penalizeFakeOrDisputedProof(Long userId, Long fixtureId, LocalDateTime at, String tag) {
        if (userId == null) return;
        ratingService.applyRatingChange(
                userId,
                RatingService.DISPUTE_FAKE_PROOF_PENALTY,
                "DISPUTE_FAKE_PROOF_PENALTY",
                "FAKE_PROOF:" + fixtureId + ":" + userId + ":" + tag + ":" + at.toLocalDate() + ":" + at.getHour() + ":" + at.getMinute()
        );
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

    private String shortHash(String hash) {
        if (hash == null || hash.length() < 8) return "none";
        return hash.substring(0, 8);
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
        return fixture.getStatus() != MatchStatus.COMPLETED && !isTerminalSessionStatus(session.getStatus());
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