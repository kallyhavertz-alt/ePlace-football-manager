package com.eplaceapi.eplace_backend;

import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.util.List;

public interface LeaguePresetImageService {
    List<LeaguePresetImage> getActivePresets();
    List<LeaguePresetImage> getAllPresets();
    LeaguePresetImage createPreset(String title, String weekLabel, boolean isNew, int sortOrder, MultipartFile file) throws IOException;
    LeaguePresetImage updatePresetStatus(Long id, Boolean active, Boolean isNew);
    void deletePreset(Long id);
}