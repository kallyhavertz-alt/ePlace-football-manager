package com.eplaceapi.eplace_backend;

import java.util.List;

public interface LeagueService {

    LeagueResponse createLeague(LeagueCreateRequest request, Long creatorId);

    LeagueResponse joinLeague(Long leagueId, JoinLeagueRequest request, Long userId);

    LeagueResponse getLeagueById(Long id);
    PendingPayoutDto confirmPayout(Long payoutId, PayoutActionRequest request, Long adminActorId);

    PendingPayoutDto markLeagueEnded(Long payoutId, PayoutActionRequest request, Long adminActorId);

    PendingPayoutDto messagePayoutParticipants(Long payoutId, PayoutActionRequest request, Long adminActorId);
    List<LeagueResponse> searchLeaguesByName(String name);
    List<LeagueResponse> getAllLeagues();
    List<LeagueResponse> getActiveLeagues();



     List<PendingAdminRequestDto> getPendingAdminRequests();

    LeagueResponse approveLeague(Long id);
    void rejectLeague(Long id);
    AdminDashboardDto getAdminDashboardData();
    MatchDispute resolveDispute(Long disputeId, ResolveDisputeRequest request, Long adminActorId);

    LeagueResponse approveJoinRequest(Long joinRequestId);
    void rejectJoinRequest(Long joinRequestId);
}