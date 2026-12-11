package com.eplaceapi.eplace_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@CrossOrigin(origins = "*")
@RequestMapping("/api/chat/media")
public class ChatMediaController {

    private static final Set<String> ALLOWED_TYPES = Set.of("IMAGE", "VIDEO", "AUDIO");
    private static final long MAX_FILE_BYTES = 25L * 1024 * 1024;

    @Value("${app.upload.chat-dir:uploads/chat}")
    private String chatUploadDir;

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> uploadChatMedia(
            @RequestParam Long userId,
            @RequestParam(defaultValue = "IMAGE") String type,
            @RequestParam(required = false) Integer durationSeconds,
            @RequestParam("file") MultipartFile file
    ) throws IOException {
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("message", "File is required"));
        }
        if (file.getSize() > MAX_FILE_BYTES) {
            return ResponseEntity.badRequest().body(Map.of("message", "File exceeds 25MB limit"));
        }

        String normalizedType = type.trim().toUpperCase();
        if (!ALLOWED_TYPES.contains(normalizedType)) {
            return ResponseEntity.badRequest().body(Map.of("message", "Unsupported media type: " + type));
        }

        String originalName = StringUtils.cleanPath(
                file.getOriginalFilename() != null ? file.getOriginalFilename() : "media"
        );
        String extension = "";
        int dotIndex = originalName.lastIndexOf('.');
        if (dotIndex != -1 && dotIndex < originalName.length() - 1) {
            extension = originalName.substring(dotIndex).toLowerCase();
        }
        if (extension.isBlank()) {
            extension = switch (normalizedType) {
                case "VIDEO" -> ".mp4";
                case "AUDIO" -> ".m4a";
                default -> ".jpg";
            };
        }

        Path uploadRoot = Paths.get(chatUploadDir).toAbsolutePath().normalize();
        Files.createDirectories(uploadRoot);

        String storedFilename = userId + "_" + UUID.randomUUID() + extension;
        Path targetPath = uploadRoot.resolve(storedFilename).normalize();
        if (!targetPath.startsWith(uploadRoot)) {
            return ResponseEntity.badRequest().body(Map.of("message", "Invalid file path"));
        }

        Files.copy(file.getInputStream(), targetPath, StandardCopyOption.REPLACE_EXISTING);

        String mediaUrl = "/uploads/chat/" + storedFilename;
        return ResponseEntity.ok(Map.of(
                "mediaUrl", mediaUrl,
                "mediaType", normalizedType,
                "durationSeconds", durationSeconds != null ? durationSeconds : 0
        ));
    }
}
