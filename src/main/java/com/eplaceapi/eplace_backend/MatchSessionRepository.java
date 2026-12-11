package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface MatchSessionRepository extends JpaRepository<MatchSession, Long> {

    Optional<MatchSession> findByFixtureId(Long fixtureId);

    List<MatchSession> findByStatusAndJoinDeadlineBefore(MatchSessionStatus status, LocalDateTime cutoff);

    List<MatchSession> findByStatusAndMatchDeadlineBefore(MatchSessionStatus status, LocalDateTime cutoff);

    List<MatchSession> findByStatusAndOpponentUploadDeadlineBefore(MatchSessionStatus status, LocalDateTime cutoff);
}