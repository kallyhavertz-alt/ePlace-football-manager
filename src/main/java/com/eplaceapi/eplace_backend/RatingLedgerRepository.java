package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RatingLedgerRepository extends JpaRepository<RatingLedgerEntry, Long> {
    boolean existsByEventKey(String eventKey);
    List<RatingLedgerEntry> findTop20ByUserIdOrderByCreatedAtDesc(Long userId);
}