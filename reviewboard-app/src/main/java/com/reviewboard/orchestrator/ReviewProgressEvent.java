package com.reviewboard.orchestrator;

import java.util.Map;

/**
 * 评审任务实时进度 SSE 事件载荷。
 */
public record ReviewProgressEvent(
        Long taskId,
        String eventType,
        String stage,
        String role,
        String status,
        String message,
        int usedTokens,
        int softLimit,
        int hardLimit,
        Map<String, Object> data,
        long timestamp
) {
}
