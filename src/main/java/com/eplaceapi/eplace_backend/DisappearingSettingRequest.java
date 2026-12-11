package com.eplaceapi.eplace_backend;

import lombok.Data;

@Data
public class DisappearingSettingRequest {
    private boolean enabled;
    private Integer durationSeconds;
}
