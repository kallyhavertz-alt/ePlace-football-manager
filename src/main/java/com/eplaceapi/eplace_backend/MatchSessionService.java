package com.eplaceapi.eplace_backend;

import org.springframework.web.multipart.MultipartFile;

public interface MatchSessionService {

    MatchSessionResponse getSession(Long fixtureId, Long currentUserId);

    MatchSessionResponse initiateToMatch(Long fixtureId, Long userId, ToMatchActionRequest request);

    MatchSessionResponse submitScreenshotsWithOcr(Long fixtureId, Long userId, MultipartFile historyFile, MultipartFile fullTimeFile);

    MatchSessionResponse joinMatch(Long fixtureId, Long opponentUserId);

    MatchSessionResponse submitResults(Long fixtureId, Long userId, SubmitMatchResultRequest request);

    MatchSessionResponse forfeitMatch(Long fixtureId, Long forfeitingUserId, ForfeitMatchRequest request);

    MatchSessionResponse fileComplaint(Long fixtureId, Long complainantUserId, ComplaintRequest request);

    GamingPrerequisitesResponse getGamingPrerequisites();

    void processExpiredTimers();
}