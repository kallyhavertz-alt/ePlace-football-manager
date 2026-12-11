package com.eplaceapi.eplace_backend;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record OcrResultRequest(
        @NotNull(message = "Home score from OCR is required")
        @Min(value = 0, message = "Home score cannot be negative")
        Integer homeScore,

        @NotNull(message = "Away score from OCR is required")
        @Min(value = 0, message = "Away score cannot be negative")
        Integer awayScore
) {}