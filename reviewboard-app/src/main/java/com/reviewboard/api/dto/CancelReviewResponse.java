package com.reviewboard.api.dto;

/**
 * 中止运行中评审任务响应。
 */
public record CancelReviewResponse(
        Long taskId,
        String status,
        String message
) {
}
