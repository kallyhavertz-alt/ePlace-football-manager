package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface LeaguePayoutRepository extends JpaRepository<LeaguePayout, Long> {

    Optional<LeaguePayout> findByLeagueId(Long leagueId);

    List<LeaguePayout> findByStatusOrderByLeagueEndedAtDesc(LeaguePayout.PayoutStatus status);
}
