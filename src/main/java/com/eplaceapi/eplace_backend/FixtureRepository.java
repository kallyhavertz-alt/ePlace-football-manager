package com.eplaceapi.eplace_backend;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface FixtureRepository extends JpaRepository<Fixture, Long> {

    List<Fixture> findByLeagueIdOrderByRoundNumberAscIdAsc(Long leagueId);

    List<Fixture> findByLeagueIdAndStatusInOrderByRoundNumberAscIdAsc(
            Long leagueId,
            List<MatchStatus> statuses
    );

    List<Fixture> findByLeagueIdAndStatusOrderByCompletedAtDescIdDesc(
            Long leagueId,
            MatchStatus status
    );

    List<Fixture> findByLeagueIdAndRoundNumber(Long leagueId, Integer roundNumber);

    List<Fixture> findByStatusAndRoundDeadlineBefore(MatchStatus status, LocalDateTime now);

    @Query("""
        SELECT f FROM Fixture f
        WHERE f.leagueId = :leagueId
          AND f.roundNumber = :roundNumber
          AND f.status <> :excludedStatus
          AND (f.homeTeamId = :teamId OR f.awayTeamId = :teamId)
    """)
    Optional<Fixture> findTeamFixtureInRoundExcludingStatus(
            @Param("leagueId") Long leagueId,
            @Param("roundNumber") Integer roundNumber,
            @Param("teamId") Long teamId,
            @Param("excludedStatus") MatchStatus excludedStatus
    );

    default Optional<Fixture> findTeamFixtureInRound(
            Long leagueId,
            Integer roundNumber,
            Long teamId
    ) {
        return findTeamFixtureInRoundExcludingStatus(
                leagueId, roundNumber, teamId, MatchStatus.RESHUFFLED
        );
    }

    @Query("""
        SELECT COUNT(f) > 0 FROM Fixture f
        WHERE f.leagueId = :leagueId
          AND f.leg = :leg
          AND f.status IN :statuses
          AND ((f.homeTeamId = :teamA AND f.awayTeamId = :teamB)
            OR (f.homeTeamId = :teamB AND f.awayTeamId = :teamA))
    """)
    boolean existsFixtureBetweenTeamsInLegWithStatuses(
            @Param("leagueId") Long leagueId,
            @Param("leg") Integer leg,
            @Param("teamA") Long teamA,
            @Param("teamB") Long teamB,
            @Param("statuses") Collection<MatchStatus> statuses
    );

    default boolean haveTeamsPlayedInLeg(
            Long leagueId,
            Integer leg,
            Long teamA,
            Long teamB
    ) {
        return existsFixtureBetweenTeamsInLegWithStatuses(
                leagueId,
                leg,
                teamA,
                teamB,
                List.of(MatchStatus.COMPLETED, MatchStatus.ACTIVE, MatchStatus.DISPUTED)
        );
    }

    @Query("""
        SELECT f FROM Fixture f
        WHERE f.leagueId = :leagueId
          AND f.status = :status
          AND (f.homeTeamId = :teamId OR f.awayTeamId = :teamId)
        ORDER BY f.completedAt DESC, f.id DESC
    """)
    List<Fixture> findRecentByTeamAndStatus(
            @Param("leagueId") Long leagueId,
            @Param("teamId") Long teamId,
            @Param("status") MatchStatus status,
            Pageable pageable
    );

    default List<Fixture> findRecentCompletedByTeam(
            Long leagueId,
            Long teamId,
            Pageable pageable
    ) {
        return findRecentByTeamAndStatus(leagueId, teamId, MatchStatus.COMPLETED, pageable);
    }
}