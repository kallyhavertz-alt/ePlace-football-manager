package com.eplaceapi.eplace_backend;

import java.util.List;

public record AdminDashboardDto(
        List<MatchDispute> pendingDisputes,
        List<MatchDispute> disputeHistory,
        List<MatchDispute> completedMatches,
        List<PendingAdminRequestDto> pendingRequests,
        List<PendingPayoutDto> pendingPayouts,
        List<PendingPayoutDto> payoutHistory,
        List<HistoryLogDto> historyLogs
) {}