package com.eplaceapi.eplace_backend;

import java.util.List;
import java.util.UUID;

public interface NoteService {
    NoteResponse createOrReplaceNote(Long userId, CreateNoteRequest request);
    NoteResponse getActiveNoteForUser(Long viewerId, Long targetUserId);
    List<NoteResponse> getInboxNotes(Long userId);
    NoteResponse reactToNote(Long actorId, UUID noteId, ReactNoteRequest request);
    MessageResponse replyToNote(Long senderId, UUID noteId, ReplyNoteRequest request);
    void deleteNote(Long userId, UUID noteId);
}
