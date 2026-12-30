package com.eplaceapi.eplace_backend;

import java.util.List;

public interface LeagueInviteService {

    List<LeagueInviteResponse> sendInvites(Long leagueId, Long inviterUserId, List<Long> inviteeUserIds);

    List<Long> getAlreadyInvitedOrJoinedUserIds(Long leagueId);
}