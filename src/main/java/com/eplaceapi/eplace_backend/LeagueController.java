package com.eplaceapi.eplace_backend;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/leagues")
@CrossOrigin(origins = "*")
public class LeagueController {

    private final LeagueService leagueService;
    private final LeagueFixtureService leagueFixtureService;
    private final LeagueRepository leagueRepository;

    public LeagueController(
            LeagueService leagueService,
            LeagueFixtureService leagueFixtureService,
            LeagueRepository leagueRepository
    ) {
        this.leagueService = leagueService;
        this.leagueFixtureService = leagueFixtureService;
        this.leagueRepository = leagueRepository;
    }

    @PostMapping("/create-request")
    public ResponseEntity<LeagueResponse> createLeague(
            @Valid @RequestBody LeagueCreateRequest request,
            @RequestHeader(value = "X-User-Id", defaultValue = "1") Long creatorId
    ) {
        LeagueResponse response = leagueService.createLeague(request, creatorId);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/{leagueId}/reshuffle-round")
    public ResponseEntity<Void> reshuffleRoundIfExpired(@PathVariable Long leagueId) {
        leagueFixtureService.processExpiredRounds();
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{leagueId}/complete")
    public ResponseEntity<String> completeLeague(@PathVariable Long leagueId) {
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
            Long joinId = Long.parseLong(id.replace("req_join_", ""));
            return ResponseEntity.ok(leagueService.approveJoinRequest(joinId));
        } else {
            Long leagueId = Long.parseLong(id.replace("req_", ""));
            return ResponseEntity.ok(leagueService.approveLeague(leagueId));
        }
    }

    @PostMapping("/requests/{id}/reject")
    public ResponseEntity<Void> rejectRequest(@PathVariable String id) {
        if (id.startsWith("req_join_")) {
            Long joinId = Long.parseLong(id.replace("req_join_", ""));
            leagueService.rejectJoinRequest(joinId);
        } else {
            Long leagueId = Long.parseLong(id.replace("req_", ""));
            leagueService.rejectLeague(leagueId);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/payouts/{id}/confirm")
    public ResponseEntity<Void> confirmPayout(@PathVariable String id) {
        return ResponseEntity.ok().build();
    }

    @GetMapping("/admin/pending")
    public ResponseEntity<List<PendingAdminRequestDto>> getPendingAdminRequests() {
        return ResponseEntity.ok(leagueService.getPendingAdminRequests());
    }

    @PostMapping("/admin/{id}/approve")
    public ResponseEntity<LeagueResponse> approveLeague(@PathVariable Long id) {
        return ResponseEntity.ok(leagueService.approveLeague(id));
    }

    @PostMapping("/admin/{id}/reject")
    public ResponseEntity<Void> rejectLeague(@PathVariable Long id) {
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
}