package com.eplaceapi.eplace_backend;

import com.eplaceapi.eplace_backend.MessageStatus;
import com.eplaceapi.eplace_backend.MessageType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;
import java.util.UUID;

@Setter
@Getter
@Entity
@Table(name = "messages", indexes = {
        @Index(name = "idx_conversation_created", columnList = "conversation_id, created_at")
})
public class Message {

    public static final String UNSENT_PLACEHOLDER = "This message was unsent";


    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "reply_to_message_id")
    private UUID replyToMessageId;

    @Column(name = "reply_to_content", columnDefinition = "TEXT")
    private String replyToContent;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "conversation_id", nullable = false)
    private Conversation conversation;

    @Column(name = "sender_id", nullable = false)
    private Long senderId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private MessageType type = MessageType.TEXT;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private MessageStatus status = MessageStatus.SENT;

    @Column(name = "reaction_emoji", length = 16)
    private String reactionEmoji;

    @Column(name = "reacted_by_user_id")
    private Long reactedByUserId;

    @Column(name = "is_unsent", nullable = false)
    private boolean unsent = false;

    @Column(name = "unsent_at")
    private LocalDateTime unsentAt;

    @Column(name = "media_url")
    private String mediaUrl;

    @Column(name = "media_type", length = 24)
    private String mediaType;

    @Column(name = "media_duration_seconds")
    private Integer mediaDurationSeconds;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "expires_at")
    private LocalDateTime expiresAt;

    public Message() {}

    public void markAsUnsent() {
        this.unsent = true;
        this.unsentAt = LocalDateTime.now();
        this.content = UNSENT_PLACEHOLDER;
        this.reactionEmoji = null;
        this.reactedByUserId = null;
    }

    public String getEffectiveContent() {
        return this.unsent ? UNSENT_PLACEHOLDER : this.content;
    }
}


