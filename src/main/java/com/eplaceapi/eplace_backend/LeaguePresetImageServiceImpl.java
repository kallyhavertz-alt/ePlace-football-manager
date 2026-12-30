package com.eplaceapi.eplace_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class LeaguePresetImageServiceImpl implements LeaguePresetImageService {

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of(".jpg", ".jpeg", ".png", ".webp");
    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;

    private final LeaguePresetImageRepository presetImageRepository;

    @Value("${app.upload.league-dir:uploads/leagues}")
    private String leagueUploadDir;

    public LeaguePresetImageServiceImpl(LeaguePresetImageRepository presetImageRepository) {
        this.presetImageRepository = presetImageRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaguePresetImage> getActivePresets() {
        return presetImageRepository.findByActiveTrueOrderByIsNewDescSortOrderAscCreatedAtDesc();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LeaguePresetImage> getAllPresets() {
        return presetImageRepository.findAll();
    }

    @Override
    @Transactional
    public LeaguePresetImage createPreset(
            String title,
            String weekLabel,
            boolean isNew,
            int sortOrder,
            MultipartFile file
    ) throws IOException {
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("Preset title is required.");
        }
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Image file is required.");
        }
        if (file.getSize() > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("Image exceeds 10MB limit.");
        }

        String originalName = StringUtils.cleanPath(
                file.getOriginalFilename() != null ? file.getOriginalFilename() : "epic.jpg"
        );
        String extension = ".jpg";
        int dotIndex = originalName.lastIndexOf('.');
        if (dotIndex != -1 && dotIndex < originalName.length() - 1) {
            extension = originalName.substring(dotIndex).toLowerCase();
        }
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            throw new IllegalArgumentException("Unsupported image format: " + extension);
        }

        Path presetRoot = Paths.get(leagueUploadDir, "presets").toAbsolutePath().normalize();
        Files.createDirectories(presetRoot);

        String storedFilename = "epic_" + UUID.randomUUID() + extension;
        Path targetPath = presetRoot.resolve(storedFilename).normalize();
        if (!targetPath.startsWith(presetRoot)) {
            throw new IllegalArgumentException("Invalid file path.");
        }

        Files.copy(file.getInputStream(), targetPath, StandardCopyOption.REPLACE_EXISTING);

        LeaguePresetImage preset = new LeaguePresetImage();
        preset.setTitle(title.trim());
        preset.setWeekLabel(weekLabel != null && !weekLabel.isBlank() ? weekLabel.trim() : null);
        preset.setNew(isNew);
        preset.setActive(true);
        preset.setSortOrder(sortOrder);
        preset.setImageUrl("/uploads/leagues/presets/" + storedFilename);

        return presetImageRepository.save(preset);
    }

    @Override
    @Transactional
    public LeaguePresetImage updatePresetStatus(Long id, Boolean active, Boolean isNew) {
        LeaguePresetImage preset = presetImageRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Preset not found with ID: " + id));
        if (active != null) preset.setActive(active);
        if (isNew != null) preset.setNew(isNew);
        return presetImageRepository.save(preset);
    }

    @Override
    @Transactional
    public void deletePreset(Long id) {
        presetImageRepository.deleteById(id);
    }
}