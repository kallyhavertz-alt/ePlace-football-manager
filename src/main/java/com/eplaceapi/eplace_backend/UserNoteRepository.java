package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserNoteRepository extends JpaRepository<UserNote, UUID> {

    @Query("SELECT n FROM UserNote n WHERE n.userId = :userId AND n.expiresAt > :now ORDER BY n.createdAt DESC")
    List<UserNote> findActiveNotesByUserId(@Param("userId") Long userId, @Param("now") LocalDateTime now);

    @Query("SELECT n FROM UserNote n WHERE n.userId IN :userIds AND n.expiresAt > :now ORDER BY n.createdAt DESC")
    List<UserNote> findActiveNotesForUsers(@Param("userIds") List<Long> userIds, @Param("now") LocalDateTime now);

    Optional<UserNote> findFirstByUserIdAndExpiresAtAfterOrderByCreatedAtDesc(Long userId, LocalDateTime now);
}