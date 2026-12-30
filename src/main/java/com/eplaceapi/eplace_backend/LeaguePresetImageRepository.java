package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface LeaguePresetImageRepository extends JpaRepository<LeaguePresetImage, Long> {
    List<LeaguePresetImage> findByActiveTrueOrderByIsNewDescSortOrderAscCreatedAtDesc();
}
