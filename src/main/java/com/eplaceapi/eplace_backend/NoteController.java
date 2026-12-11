package com.eplaceapi.eplace_backend;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/notes")
@RequiredArgsConstructor
public class NoteController {

    private final NoteService noteService;

    @PostMapping
    public ResponseEntity<NoteResponse> createNote(
            @RequestParam Long userId,
            @Valid @RequestBody CreateNoteRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(noteService.createOrReplaceNote(userId, request));
    }

    @GetMapping("/user/{targetUserId}")
    public ResponseEntity<NoteResponse> getUserNote(
            @PathVariable Long targetUserId,
            @RequestParam Long viewerId) {
        NoteResponse note = noteService.getActiveNoteForUser(viewerId, targetUserId);
        return note != null ? ResponseEntity.ok(note) : ResponseEntity.noContent().build();
    }

    @GetMapping("/inbox")
    public ResponseEntity<List<NoteResponse>> getInboxNotes(@RequestParam Long userId) {
        return ResponseEntity.ok(noteService.getInboxNotes(userId));
    }

    @PostMapping("/{noteId}/react")
    public ResponseEntity<NoteResponse> reactToNote(
            @PathVariable UUID noteId,
            @RequestParam Long userId,
            @Valid @RequestBody ReactNoteRequest request) {
        return ResponseEntity.ok(noteService.reactToNote(userId, noteId, request));
    }

    @PostMapping("/{noteId}/reply")
    public ResponseEntity<MessageResponse> replyToNote(
            @PathVariable UUID noteId,
            @RequestParam Long userId,
            @Valid @RequestBody ReplyNoteRequest request) {
        return ResponseEntity.ok(noteService.replyToNote(userId, noteId, request));
    }

    @DeleteMapping("/{noteId}")
    public ResponseEntity<Void> deleteNote(
            @PathVariable UUID noteId,
            @RequestParam Long userId) {
        noteService.deleteNote(userId, noteId);
        return ResponseEntity.noContent().build();
    }
}
