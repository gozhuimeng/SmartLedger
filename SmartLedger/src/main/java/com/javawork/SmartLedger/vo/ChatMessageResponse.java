package com.javawork.SmartLedger.vo;

import java.time.LocalDateTime;

public record ChatMessageResponse(Long id, String role, String content, LocalDateTime createdAt) {
}
