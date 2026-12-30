package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface MatchDisputeRepository extends JpaRepository<MatchDispute, Long> {

    Optional<MatchDispute> findByFixtureId(Long fixtureId);

    List<MatchDispute> findByLeagueId(Long leagueId);

    boolean existsByFixtureIdAndPenalizedUserId(Long fixtureId, Long penalizedUserId);

    boolean existsByLeagueIdAndPenalizedUserId(Long leagueId, Long penalizedUserId);

    List<MatchDispute> findByStatusOrderByCreatedAtDesc(MatchDispute.DisputeStatus status);

    @Query("""
        SELECT COUNT(d) > 0 FROM MatchDispute d
        WHERE d.fixtureId = :fixtureId
          AND (d.penalizedUserId = :userId OR d.secondPenalizedUserId = :userId)
    """)
    boolean existsByFixtureIdAndAnyPenalizedUserId(
            @Param("fixtureId") Long fixtureId,
            @Param("userId") Long userId
    );

    @Query("""
        SELECT COUNT(d) > 0 FROM MatchDispute d
        WHERE d.leagueId = :leagueId
          AND (d.penalizedUserId = :userId OR d.secondPenalizedUserId = :userId)
    """)
    boolean existsByLeagueIdAndAnyPenalizedUserId(
            @Param("leagueId") Long leagueId,
            @Param("userId") Long userId
    );

    @Query("""
        SELECT COUNT(d) FROM MatchDispute d
        WHERE d.adminConfirmedDisputer = true
          AND (d.penalizedUserId = :userId OR d.secondPenalizedUserId = :userId)
    """)
    long countConfirmedDisputesForUser(@Param("userId") Long userId);
}