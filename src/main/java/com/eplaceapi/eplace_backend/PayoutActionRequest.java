package com.eplaceapi.eplace_backend;

public record PayoutActionRequest(
        String target,
        String message,
        String paymentReference,
        String adminNote,
        Boolean sendEmail
) {}
