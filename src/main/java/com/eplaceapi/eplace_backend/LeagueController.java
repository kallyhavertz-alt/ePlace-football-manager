package com.eplaceapi.eplace_backend;

import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/leagues")
@CrossOrigin(origins = "*")
public class LeagueController {

    private static final Logger log = LoggerFactory.getLogger(LeagueController.class);

    private final LeagueService leagueService;
    private final LeagueFixtureService leagueFixtureService;
    private final LeagueRepository leagueRepository;
    private final LeagueInviteService leagueInviteService;
    private final LeaguePresetImageService presetImageService;

    public LeagueController(
            LeagueService leagueService,
            LeagueFixtureService leagueFixtureService,
            LeagueRepository leagueRepository,
            LeagueInviteService leagueInviteService,
            LeaguePresetImageService presetImageService
    ) {
        this.leagueService = leagueService;
        this.leagueFixtureService = leagueFixtureService;
        this.leagueRepository = leagueRepository;
        this.leagueInviteService = leagueInviteService;
        this.presetImageService = presetImageService;
    }

    @PostMapping("/create-request")
    public ResponseEntity<LeagueResponse> createLeague(
            @Valid @RequestBody LeagueCreateRequest request,
            @RequestHeader(value = "X-User-Id", defaultValue = "1") Long creatorId
    ) {
        LeagueResponse response = leagueService.createLeague(request, creatorId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/disputes/{id}/resolve")
    public ResponseEntity<MatchDispute> resolveDispute(
            @PathVariable Long id,
            @Valid @RequestBody ResolveDisputeRequest request,
            @RequestHeader(value = "X-User-Id", defaultValue = "1") Long adminId
    ) {
        log.info("[LEAGUE_AUDIT] stage=DISPUTE_RESOLVE disputeId={} action={} zeroCheater={} adminId={}",
                id, request.action(), request.zeroCheaterRating(), adminId);
        return ResponseEntity.ok(leagueService.resolveDispute(id, request, adminId));
    }

    @PostMapping("/{leagueId}/reshuffle-round")
    public ResponseEntity<Void> reshuffleRoundIfExpired(
            @PathVariable Long leagueId,
            @RequestHeader(value = "X-User-Id", required = false) Long actorId
    ) {
        log.info("[LEAGUE_AUDIT] stage=RESHUFFLE_TRIGGER leagueId={} actorId={}", leagueId, actorId);
        leagueFixtureService.processExpiredRounds();
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{leagueId}/invite")
    public ResponseEntity<List<LeagueInviteResponse>> invitePlayersToLeague(
            @PathVariable Long leagueId,
            @RequestHeader("X-User-Id") Long inviterUserId,
            @Valid @RequestBody LeagueInviteRequest request
    ) {
        return ResponseEntity.ok(
                leagueInviteService.sendInvites(leagueId, inviterUserId, request.inviteeUserIds())
        );
    }

    @GetMapping("/{leagueId}/invite-excluded-users")
    public ResponseEntity<List<Long>> getInviteExcludedUsers(@PathVariable Long leagueId) {
        return ResponseEntity.ok(leagueInviteService.getAlreadyInvitedOrJoinedUserIds(leagueId));
    }

    @GetMapping("/presets")
    public ResponseEntity<List<LeaguePresetImage>> getPresetImages() {
        return ResponseEntity.ok(presetImageService.getActivePresets());
    }

    @GetMapping("/presets/all")
    public ResponseEntity<List<LeaguePresetImage>> getAllPresets() {
        return ResponseEntity.ok(presetImageService.getAllPresets());
    }

    @PostMapping(value = "/presets", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> uploadPreset(
            @RequestParam("title") String title,
            @RequestParam(value = "weekLabel", required = false) String weekLabel,
            @RequestParam(value = "isNew", defaultValue = "true") boolean isNew,
            @RequestParam(value = "sortOrder", defaultValue = "0") int sortOrder,
            @RequestParam("file") MultipartFile file
    ) throws IOException {
        LeaguePresetImage created = presetImageService.createPreset(
                title, weekLabel, isNew, sortOrder, file
        );
        return ResponseEntity.ok(created);
    }

    @PatchMapping("/presets/{id}")
    public ResponseEntity<LeaguePresetImage> updatePresetStatus(
            @PathVariable Long id,
            @RequestParam(value = "active", required = false) Boolean active,
            @RequestParam(value = "isNew", required = false) Boolean isNew
    ) {
        return ResponseEntity.ok(presetImageService.updatePresetStatus(id, active, isNew));
    }

    @DeleteMapping("/presets/{id}")
    public ResponseEntity<Void> deletePreset(@PathVariable Long id) {
        presetImageService.deletePreset(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{leagueId}/complete")
    public ResponseEntity<String> completeLeague(
            @PathVariable Long leagueId,
            @RequestHeader(value = "X-User-Id", required = false) Long actorId
    ) {
        log.warn("[LEAGUE_AUDIT] stage=FORCE_COMPLETE leagueId={} actorId={}", leagueId, actorId);
        leagueFixtureService.forceCompleteLeague(leagueId);
        return ResponseEntity.ok("League " + leagueId + " marked as COMPLETED.");
    }

    @GetMapping("/active")
    public ResponseEntity<List<LeagueResponse>> getActiveLeagues() {
        return ResponseEntity.ok(leagueService.getActiveLeagues());
    }

    @GetMapping("/{id}")
    public ResponseEntity<LeagueResponse> getLeagueById(@PathVariable Long id) {
        return ResponseEntity.ok(leagueService.getLeagueById(id));
    }

    @GetMapping("/{id}/hub")
    public ResponseEntity<LeagueHubResponse> getLeagueHub(@PathVariable Long id) {
        League league = leagueRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("League not found with ID: " + id));

        return ResponseEntity.ok(new LeagueHubResponse(
                league.getId(),
                league.getName(),
                league.getLeagueImageUrl(),
                league.getStatus() != null ? league.getStatus().name() : LeagueStatus.PENDING_APPROVAL.name(),
                league.getCurrentRound(),
                league.getTotalRounds(),
                league.getCurrentRoundDeadline(),
                league.getCurrentTeams(),
                league.getMaxTeams(),
                league.getJoinAmount(),
                league.getAwardType() != null ? league.getAwardType().name() : "FIRST_SECOND_AND_THIRD",
                leagueFixtureService.getLeagueStandings(id),
                leagueFixtureService.getUpcomingFixtures(id),
                leagueFixtureService.getCompletedResults(id)
        ));
    }

    @GetMapping("/{id}/standings")
    public ResponseEntity<List<StandingRowDto>> getLeagueStandings(@PathVariable Long id) {
        return ResponseEntity.ok(leagueFixtureService.getLeagueStandings(id));
    }

    @GetMapping("/{id}/fixtures")
    public ResponseEntity<List<FixtureResponse>> getLeagueFixtures(@PathVariable Long id) {
        return ResponseEntity.ok(leagueFixtureService.getUpcomingFixtures(id));
    }

    @GetMapping("/{id}/results")
    public ResponseEntity<List<FixtureResponse>> getLeagueResults(@PathVariable Long id) {
        return ResponseEntity.ok(leagueFixtureService.getCompletedResults(id));
    }

    @GetMapping
    public ResponseEntity<List<LeagueResponse>> getAllLeagues() {
        return ResponseEntity.ok(leagueService.getAllLeagues());
    }

    @GetMapping("/dashboard")
    public ResponseEntity<AdminDashboardDto> getAdminDashboard() {
        return ResponseEntity.ok(leagueService.getAdminDashboardData());
    }

    @PostMapping("/requests/{id}/accept")
    public ResponseEntity<LeagueResponse> acceptRequest(@PathVariable String id) {
        if (id.startsWith("req_join_")) {
            Long joinId = parseNumericSuffix(id, "req_join_");
            log.info("[LEAGUE_AUDIT] stage=APPROVE_JOIN joinId={}", joinId);
            return ResponseEntity.ok(leagueService.approveJoinRequest(joinId));
        }
        Long leagueId = parseNumericSuffix(id, "req_");
        log.info("[LEAGUE_AUDIT] stage=APPROVE_LEAGUE leagueId={}", leagueId);
        return ResponseEntity.ok(leagueService.approveLeague(leagueId));
    }

    @PostMapping("/requests/{id}/reject")
    public ResponseEntity<Void> rejectRequest(@PathVariable String id) {
        if (id.startsWith("req_join_")) {
            Long joinId = parseNumericSuffix(id, "req_join_");
            log.info("[LEAGUE_AUDIT] stage=REJECT_JOIN joinId={}", joinId);
            leagueService.rejectJoinRequest(joinId);
        } else {
            Long leagueId = parseNumericSuffix(id, "req_");
            log.info("[LEAGUE_AUDIT] stage=REJECT_LEAGUE leagueId={}", leagueId);
            leagueService.rejectLeague(leagueId);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/payouts/{id}/confirm")
    public ResponseEntity<PendingPayoutDto> confirmPayout(
            @PathVariable Long id,
            @RequestBody(required = false) PayoutActionRequest request,
            @RequestHeader(value = "X-User-Id", required = false) Long adminActorId
    ) {
        return ResponseEntity.ok(leagueService.confirmPayout(id, request, adminActorId));
    }

    @PostMapping("/payouts/{id}/mark-ended")
    public ResponseEntity<PendingPayoutDto> markLeagueEnded(
            @PathVariable Long id,
            @RequestBody(required = false) PayoutActionRequest request,
            @RequestHeader(value = "X-User-Id", required = false) Long adminActorId
    ) {
        return ResponseEntity.ok(leagueService.markLeagueEnded(id, request, adminActorId));
    }

    @PostMapping("/payouts/{id}/message")
    public ResponseEntity<PendingPayoutDto> messagePayoutParticipants(
            @PathVariable Long id,
            @RequestBody PayoutActionRequest request,
            @RequestHeader(value = "X-User-Id", required = false) Long adminActorId
    ) {
        return ResponseEntity.ok(leagueService.messagePayoutParticipants(id, request, adminActorId));
    }

    @GetMapping("/admin/pending")
    public ResponseEntity<List<PendingAdminRequestDto>> getPendingAdminRequests() {
        return ResponseEntity.ok(leagueService.getPendingAdminRequests());
    }

    @PostMapping("/admin/{id}/approve")
    public ResponseEntity<LeagueResponse> approveLeague(@PathVariable Long id) {
        log.info("[LEAGUE_AUDIT] stage=ADMIN_APPROVE leagueId={}", id);
        return ResponseEntity.ok(leagueService.approveLeague(id));
    }

    @PostMapping("/admin/{id}/reject")
    public ResponseEntity<Void> rejectLeague(@PathVariable Long id) {
        log.info("[LEAGUE_AUDIT] stage=ADMIN_REJECT leagueId={}", id);
        leagueService.rejectLeague(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/join")
    public ResponseEntity<LeagueResponse> joinLeague(
            @PathVariable Long id,
            @Valid @RequestBody JoinLeagueRequest request,
            @RequestHeader(value = "X-User-Id") Long userId
    ) {
        LeagueResponse response = leagueService.joinLeague(id, request, userId);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/search")
    public ResponseEntity<List<LeagueResponse>> searchLeagues(
            @RequestParam(required = false) String name,
            @RequestParam(required = false) Double maxAmount
    ) {
        List<LeagueResponse> matches = leagueService.searchLeaguesByName(name != null ? name : "");
        if (maxAmount != null) {
            BigDecimal cap = BigDecimal.valueOf(maxAmount);
            matches = matches.stream()
                    .filter(l -> l.joinAmount() != null && l.joinAmount().compareTo(cap) <= 0)
                    .toList();
        }
        return ResponseEntity.ok(matches);
    }

    private Long parseNumericSuffix(String rawId, String prefix) {
        if (rawId == null || !rawId.startsWith(prefix)) {
            throw new IllegalArgumentException("Invalid request ID format: " + rawId);
        }
        String suffix = rawId.substring(prefix.length());
        try {
            return Long.parseLong(suffix);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid numeric ID in request: " + rawId, ex);
        }
    }
}