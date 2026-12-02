package com.reviewboard.api.dto;

import com.reviewboard.domain.model.CanonicalEntity;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 评审任务详情响应。
 */
public record ReviewTaskDetailResponse(
        Long taskId,
        String docName,
        String docHash,
        int runVersion,
        String runMode,
        String repoPath,
        String status,
        String currentStage,
        int chunkCount,
        int findingCount,
        int conflictCount,
        int contradictCount,
        int droppedFindingCount,
        int totalTokens,
        List<CanonicalEntity> canonicalEntities,
        String degradeNotes,
        String reportMarkdown,
        LocalDateTime createdAt,
        LocalDateTime finishedAt
) {
}
