package com.eplaceapi.eplace_backend;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

@Data
public class ReplyNoteRequest {
    @NotBlank(message = "Reply cannot be blank")
    @Size(max = 500)
    private String replyText;
}
