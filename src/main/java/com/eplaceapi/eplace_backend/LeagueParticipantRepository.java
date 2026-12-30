package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface LeagueParticipantRepository extends JpaRepository<LeagueParticipant, Long> {

     List<LeagueParticipant> findByLeagueIdOrderByPointsDescGoalDifferenceDescGoalsForDescTeamNameAsc(Long leagueId);

    List<LeagueParticipant> findByLeagueIdOrderByIdAsc(Long leagueId);

    Optional<LeagueParticipant> findByLeagueIdAndUserId(Long leagueId, Long userId);

    boolean existsByLeagueIdAndUserId(Long leagueId, Long userId);


    List<LeagueParticipant> findByUserIdOrderByJoinedAtDesc(Long userId);

    long countByLeagueId(Long leagueId);

    Optional<List<LeagueParticipant>> findByLeagueId(Long leagueId);

}
