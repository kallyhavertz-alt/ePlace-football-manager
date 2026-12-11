package com.eplaceapi.eplace_backend;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class CreateNoteRequest {
    @NotBlank(message = "Note cannot be blank")
    @Size(max = 60, message = "Note must be 60 characters or fewer")
    private String content;
}
