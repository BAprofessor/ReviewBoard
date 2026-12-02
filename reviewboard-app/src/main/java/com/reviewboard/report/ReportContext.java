package com.reviewboard.report;

import com.reviewboard.conflict.ConflictPairResult;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.domain.model.ReviewFinding;

import java.util.List;

/**
 * S6 报告渲染输入上下文。
 */
public record ReportContext(
        Long taskId,
        String docName,
        int runVersion,
        RunMode runMode,
        String repoPath,
        List<CanonicalEntity> entities,
        List<ReviewFinding> findings,
        List<ConflictPairResult> conflicts,
        int totalTokens,
        List<String> degradeNotes,
        boolean challengeSkipped
) {
}
