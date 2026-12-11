package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LeagueJoinRequestRepository extends JpaRepository<LeagueJoinRequest, Long> {

    List<LeagueJoinRequest> findByStatusOrderByCreatedAtDesc(JoinRequestStatus status);

    List<LeagueJoinRequest> findByStatusInOrderByCreatedAtDesc(List<JoinRequestStatus> statuses);

    boolean existsByLeagueIdAndUserIdAndStatusIn(
            Long leagueId,
            Long userId,
            List<JoinRequestStatus> statuses
    );
}
