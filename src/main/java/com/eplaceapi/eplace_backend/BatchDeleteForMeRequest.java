package com.eplaceapi.eplace_backend;

import lombok.Data;

import java.util.List;
import java.util.UUID;

@Data
public class BatchDeleteForMeRequest {
    private UUID conversationId;
    private List<UUID> messageIds;
}
