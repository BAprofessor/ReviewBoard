package com.reviewboard.api.dto;

import com.reviewboard.domain.model.CanonicalEntity;

import java.util.List;

/**
 * 提交文档评审任务响应。
 */
public record SubmitReviewResponse(
        Long taskId,
        String docName,
        String docHash,
        int runVersion,
        String runMode,
        String status,
        String currentStage,
        boolean reused,
        boolean vectorEnabled,
        int chunkCount,
        int findingCount,
        int conflictCount,
        int contradictCount,
        int totalTokens,
        List<CanonicalEntity> canonicalEntities,
        String degradeNotes
) {
}
