
package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LeagueInviteRepository extends JpaRepository<LeagueInvite, Long> {
    boolean existsByLeagueIdAndInviteeUserId(Long leagueId, Long inviteeUserId);
    Optional<LeagueInvite> findByLeagueIdAndInviteeUserId(Long leagueId, Long inviteeUserId);
    List<LeagueInvite> findByLeagueId(Long leagueId);
    List<LeagueInvite> findByInviteeUserIdOrderByCreatedAtDesc(Long inviteeUserId);
}