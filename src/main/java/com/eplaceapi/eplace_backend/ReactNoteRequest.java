package com.eplaceapi.eplace_backend;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ReactNoteRequest {
    @NotBlank
    @Size(max = 16)
    private String emoji;
}
