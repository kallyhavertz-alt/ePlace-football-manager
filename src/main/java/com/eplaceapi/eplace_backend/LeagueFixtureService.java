
package com.eplaceapi.eplace_backend;

import java.util.List;

public interface LeagueFixtureService {


    void generateDoubleRoundRobinFixtures(League league);

    void forceCompleteLeague(Long leagueId);

    void finalizeMatchScore(Long fixtureId, int homeScore, int awayScore, MatchStatus finalStatus);

    void finalizeMatchScore(
            Long fixtureId,
            int homeScore,
            int awayScore,
            MatchStatus finalStatus,
            Long penalizedUserId
    );


    void processExpiredRounds();


    void advanceLeagueRound(Long leagueId);


    FixtureResponse submitOcrResult(Long fixtureId, Long userId, Integer homeScore, Integer awayScore);


    List<StandingRowDto> getLeagueStandings(Long leagueId);


    List<FixtureResponse> getUpcomingFixtures(Long leagueId);


    List<FixtureResponse> getCompletedResults(Long leagueId);
}