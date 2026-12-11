package com.eplaceapi.eplace_backend;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface DeletedMessageForUserRepository extends JpaRepository<DeletedMessageForUser, UUID> {

    @Query("""
            SELECT d.messageId FROM DeletedMessageForUser d
            WHERE d.userId = :userId AND d.conversationId = :conversationId
            """)
    List<UUID> findDeletedMessageIdsByUserAndConversation(
            @Param("userId") Long userId,
            @Param("conversationId") UUID conversationId
    );

    boolean existsByUserIdAndMessageId(Long userId, UUID messageId);
}