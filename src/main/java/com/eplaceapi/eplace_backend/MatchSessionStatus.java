package com.eplaceapi.eplace_backend;

public enum MatchSessionStatus {
    IDLE,
    WAITING_OPPONENT,
    IN_MATCH,
    UPLOAD_WINDOW,
    DISPUTED,
    FORFEITED,
    COMPLETED
}