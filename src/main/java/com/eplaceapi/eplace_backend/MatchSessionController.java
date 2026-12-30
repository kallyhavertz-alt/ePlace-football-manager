package com.eplaceapi.eplace_backend;

import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/fixtures/{fixtureId}/match-session")
@CrossOrigin(origins = "*")
public class MatchSessionController {

    private static final Logger log = LoggerFactory.getLogger(MatchSessionController.class);

    private final MatchSessionService matchSessionService;

    public MatchSessionController(MatchSessionService matchSessionService) {
        this.matchSessionService = matchSessionService;
    }

    @GetMapping
    public ResponseEntity<MatchSessionResponse> getSession(
            @PathVariable Long fixtureId,
            @RequestHeader(value = "X-User-Id", required = false) Long userId
    ) {
        return ResponseEntity.ok(matchSessionService.getSession(fixtureId, userId));
    }

    @PostMapping(value = "/upload-screenshots", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<MatchSessionResponse> uploadScreenshots(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @RequestPart("historyScreenshot") MultipartFile historyScreenshot,
            @RequestPart(value = "fullTimeScreenshot", required = false) MultipartFile fullTimeScreenshot
    ) {
        requireValidUserId(userId);
        log.info("[SESSION_CTRL_AUDIT] endpoint=UPLOAD_SCREENSHOTS fixtureId={} userId={} hasFullTime={}",
                fixtureId, userId, fullTimeScreenshot != null && !fullTimeScreenshot.isEmpty());
        return ResponseEntity.ok(
                matchSessionService.submitScreenshotsWithOcr(fixtureId, userId, historyScreenshot, fullTimeScreenshot)
        );
    }

    @PostMapping("/to-match")
    public ResponseEntity<MatchSessionResponse> initiateToMatch(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @Valid @RequestBody ToMatchActionRequest request
    ) {
        requireValidUserId(userId);
        log.info("[SESSION_CTRL_AUDIT] endpoint=TO_MATCH fixtureId={} userId={}", fixtureId, userId);
        return ResponseEntity.ok(matchSessionService.initiateToMatch(fixtureId, userId, request));
    }

    @PostMapping("/join")
    public ResponseEntity<MatchSessionResponse> joinMatch(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId
    ) {
        requireValidUserId(userId);
        log.info("[SESSION_CTRL_AUDIT] endpoint=JOIN fixtureId={} userId={}", fixtureId, userId);
        return ResponseEntity.ok(matchSessionService.joinMatch(fixtureId, userId));
    }

    @PostMapping("/results")
    public ResponseEntity<MatchSessionResponse> submitResults(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @Valid @RequestBody SubmitMatchResultRequest request
    ) {
        requireValidUserId(userId);
        log.warn("[SESSION_CTRL_AUDIT] endpoint=DIRECT_RESULTS_BYPASS fixtureId={} userId={} score={}-{}",
                fixtureId, userId, request.homeScore(), request.awayScore());
        return ResponseEntity.ok(matchSessionService.submitResults(fixtureId, userId, request));
    }

    @PostMapping("/forfeit")
    public ResponseEntity<MatchSessionResponse> forfeitMatch(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @Valid @RequestBody ForfeitMatchRequest request
    ) {
        requireValidUserId(userId);
        log.warn("[SESSION_CTRL_AUDIT] endpoint=FORFEIT fixtureId={} userId={}", fixtureId, userId);
        return ResponseEntity.ok(matchSessionService.forfeitMatch(fixtureId, userId, request));
    }

    @PostMapping("/complaint")
    public ResponseEntity<MatchSessionResponse> fileComplaint(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @Valid @RequestBody ComplaintRequest request
    ) {
        requireValidUserId(userId);
        log.info("[SESSION_CTRL_AUDIT] endpoint=COMPLAINT fixtureId={} userId={}", fixtureId, userId);
        return ResponseEntity.ok(matchSessionService.fileComplaint(fixtureId, userId, request));
    }

    @GetMapping("/prerequisites")
    public ResponseEntity<GamingPrerequisitesResponse> getPrerequisites() {
        return ResponseEntity.ok(matchSessionService.getGamingPrerequisites());
    }

    private void requireValidUserId(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("Valid X-User-Id header is required.");
        }
    }
}