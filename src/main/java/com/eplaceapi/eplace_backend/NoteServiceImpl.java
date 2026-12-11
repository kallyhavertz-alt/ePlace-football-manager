package com.eplaceapi.eplace_backend;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class NoteServiceImpl implements NoteService {

    private final UserNoteRepository noteRepository;
    private final FriendshipRepository friendshipRepository;
    private final UserRepository userRepository;
    private final UserProfileRepository userProfileRepository;
    private final ChatService chatService;

    @Override
    @Transactional
    public NoteResponse createOrReplaceNote(Long userId, CreateNoteRequest request) {
        String trimmed = request.getContent().trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Note content cannot be empty.");
        }
        if (trimmed.length() > 60) {
            throw new IllegalArgumentException("Note cannot exceed 60 characters.");
        }


        List<UserNote> existingActive = noteRepository.findActiveNotesByUserId(userId, LocalDateTime.now());
        if (!existingActive.isEmpty()) {
            noteRepository.deleteAll(existingActive);
        }

        UserNote note = new UserNote();
        note.setUserId(userId);
        note.setContent(trimmed);
        note.setCreatedAt(LocalDateTime.now());
        note.setExpiresAt(note.getCreatedAt().plusHours(12));

        UserNote saved = noteRepository.save(note);
        return toResponse(saved, userId, true);
    }

    @Override
    @Transactional(readOnly = true)
    public NoteResponse getActiveNoteForUser(Long viewerId, Long targetUserId) {
        UserNote note = noteRepository
                .findFirstByUserIdAndExpiresAtAfterOrderByCreatedAtDesc(targetUserId, LocalDateTime.now())
                .orElse(null);
        if (note == null) {
            return null;
        }
        boolean isFriend = viewerId.equals(targetUserId) || areFriends(viewerId, targetUserId);
        return toResponse(note, viewerId, isFriend);
    }

    @Override
    @Transactional(readOnly = true)
    public List<NoteResponse> getInboxNotes(Long userId) {
        List<Friendship> friendships = friendshipRepository.findAllAcceptedFriends(userId);
        Set<Long> targetUserIds = new LinkedHashSet<>();
        targetUserIds.add(userId);
        if (friendships != null) {
            for (Friendship f : friendships) {
                if (f.getRequester().getId().equals(userId)) {
                    targetUserIds.add(f.getAddressee().getId());
                } else {
                    targetUserIds.add(f.getRequester().getId());
                }
            }
        }

        List<UserNote> activeNotes = noteRepository.findActiveNotesForUsers(
                new ArrayList<>(targetUserIds),
                LocalDateTime.now()
        );

        return activeNotes.stream()
                .map(n -> toResponse(n, userId, n.getUserId().equals(userId) || areFriends(userId, n.getUserId())))
                .collect(Collectors.toList());
    }

    @Override
    @Transactional
    public NoteResponse reactToNote(Long actorId, UUID noteId, ReactNoteRequest request) {
        UserNote note = noteRepository.findById(noteId)
                .orElseThrow(() -> new NoSuchElementException("Note not found"));

        if (note.isExpired()) {
            throw new IllegalStateException("This note has expired.");
        }
        if (note.getUserId().equals(actorId)) {
            throw new IllegalArgumentException("You cannot react to your own note.");
        }
        if (!areFriends(actorId, note.getUserId())) {
            throw new SecurityException("Only friends can react to this note.");
        }


        if (actorId.equals(note.getReactedByUserId()) && request.getEmoji().equals(note.getReactionEmoji())) {
            note.setReactionEmoji(null);
            note.setReactedByUserId(null);
        } else {
            note.setReactionEmoji(request.getEmoji());
            note.setReactedByUserId(actorId);
        }

        UserNote saved = noteRepository.save(note);
        return toResponse(saved, actorId, true);
    }

    @Override
    @Transactional
    public MessageResponse replyToNote(Long senderId, UUID noteId, ReplyNoteRequest request) {
        UserNote note = noteRepository.findById(noteId)
                .orElseThrow(() -> new NoSuchElementException("Note not found"));

        if (note.isExpired()) {
            throw new IllegalStateException("This note has expired.");
        }
        if (note.getUserId().equals(senderId)) {
            throw new IllegalArgumentException("You cannot reply to your own note.");
        }
        if (!areFriends(senderId, note.getUserId())) {
            throw new SecurityException("Only friends can reply to this note.");
        }

        SendMessageRequest msgReq = new SendMessageRequest();
        msgReq.setRecipientId(note.getUserId());
        msgReq.setSenderId(senderId);
        msgReq.setContent(request.getReplyText().trim());
        msgReq.setReplyToContent("Note: " + note.getContent());
        msgReq.setType(MessageType.TEXT);

        return chatService.sendMessage(senderId, msgReq);
    }

    @Override
    @Transactional
    public void deleteNote(Long userId, UUID noteId) {
        UserNote note = noteRepository.findById(noteId)
                .orElseThrow(() -> new NoSuchElementException("Note not found"));
        if (!note.getUserId().equals(userId)) {
            throw new SecurityException("You can only delete your own note.");
        }
        noteRepository.delete(note);
    }

    private boolean areFriends(Long u1, Long u2) {
        return friendshipRepository.findFriendshipBetween(u1, u2)
                .map(f -> f.getStatus() == FriendshipStatus.ACCEPTED)
                .orElse(false);
    }

    private NoteResponse toResponse(UserNote note, Long viewerId, boolean canInteract) {
        NoteResponse res = new NoteResponse();
        res.setId(note.getId());
        res.setUserId(note.getUserId());
        res.setContent(note.getContent());
        res.setReactionEmoji(note.getReactionEmoji());
        res.setReactedByUserId(note.getReactedByUserId());
        res.setCreatedAt(note.getCreatedAt());
        res.setExpiresAt(note.getExpiresAt());
        res.setCanInteract(canInteract);

        userRepository.findById(note.getUserId()).ifPresent(u -> res.setUsername(u.getUsername()));
        userProfileRepository.findByUserId(note.getUserId()).ifPresent(p -> res.setProfilePictureUrl(p.getProfilePictureUrl()));
        return res;
    }
}
