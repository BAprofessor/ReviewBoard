package com.reviewboard.api.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.List;

public final class ReviewDtos {

    private ReviewDtos() {}

    public record BatchDeleteTasksRequest(
            @NotEmpty(message = "taskIds 不能为空")
            @Size(max = 100, message = "单次最多删除 100 条任务")
            List<Long> taskIds) {}

    public record BatchDeleteTasksResponse(int deletedCount, List<Long> deletedIds) {}
    public record CancelReviewResponse(Long taskId, String status, String message) {}

    public record DocChunkResponse(
            Long chunkId, int seq, String headingPath, String content,
            int charStart, int charEnd, boolean hasEmbedding) {}

    public record LlmTelemetryResponse(
            Long id, String role, String stage, String modelName, int promptTokens,
            int outputTokens, int toolCallsCount, int latencyMs, String status, LocalDateTime createdAt) {}

    public record ReviewTaskSummaryResponse(
            Long taskId, String docName, int runVersion, String runMode, String status,
            String currentStage, int totalTokens, LocalDateTime createdAt, LocalDateTime finishedAt) {}
}
