package com.reviewboard.api.dto;

import java.time.LocalDateTime;

/**
 * LLM 与工具调用可观测埋点响应。
 */
public record LlmTelemetryResponse(
        Long id,
        String role,
        String stage,
        String modelName,
        int promptTokens,
        int outputTokens,
        int toolCallsCount,
        int latencyMs,
        String status,
        LocalDateTime createdAt
) {
}
