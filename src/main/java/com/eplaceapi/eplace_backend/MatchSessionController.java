package com.eplaceapi.eplace_backend;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/fixtures/{fixtureId}/match-session")
public class MatchSessionController {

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

    @PostMapping(value = "/upload-screenshots", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<MatchSessionResponse> uploadScreenshots(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @RequestPart("historyScreenshot") org.springframework.web.multipart.MultipartFile historyScreenshot,
            @RequestPart(value = "fullTimeScreenshot", required = false) org.springframework.web.multipart.MultipartFile fullTimeScreenshot
    ) {
        return ResponseEntity.ok(
                matchSessionService.submitScreenshotsWithOcr(fixtureId, userId, historyScreenshot, fullTimeScreenshot)
        );
    }

    @PostMapping("/to-match")
    public ResponseEntity<MatchSessionResponse> initiateToMatch(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @RequestBody ToMatchActionRequest request
    ) {
        return ResponseEntity.ok(matchSessionService.initiateToMatch(fixtureId, userId, request));
    }

    @PostMapping("/join")
    public ResponseEntity<MatchSessionResponse> joinMatch(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId
    ) {
        return ResponseEntity.ok(matchSessionService.joinMatch(fixtureId, userId));
    }

    @PostMapping("/results")
    public ResponseEntity<MatchSessionResponse> submitResults(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @RequestBody SubmitMatchResultRequest request
    ) {
        return ResponseEntity.ok(matchSessionService.submitResults(fixtureId, userId, request));
    }

    @PostMapping("/forfeit")
    public ResponseEntity<MatchSessionResponse> forfeitMatch(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @RequestBody ForfeitMatchRequest request
    ) {
        return ResponseEntity.ok(matchSessionService.forfeitMatch(fixtureId, userId, request));
    }

    @PostMapping("/complaint")
    public ResponseEntity<MatchSessionResponse> fileComplaint(
            @PathVariable Long fixtureId,
            @RequestHeader("X-User-Id") Long userId,
            @RequestBody ComplaintRequest request
    ) {
        return ResponseEntity.ok(matchSessionService.fileComplaint(fixtureId, userId, request));
    }

    @GetMapping("/prerequisites")
    public ResponseEntity<GamingPrerequisitesResponse> getPrerequisites() {
        return ResponseEntity.ok(matchSessionService.getGamingPrerequisites());
    }
}