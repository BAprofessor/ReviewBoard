package com.reviewboard.api.dto;

import java.time.LocalDateTime;

/**
 * 评审任务列表摘要响应。
 */
public record ReviewTaskSummaryResponse(
        Long taskId,
        String docName,
        int runVersion,
        String runMode,
        String status,
        String currentStage,
        int totalTokens,
        LocalDateTime createdAt,
        LocalDateTime finishedAt
) {
}
