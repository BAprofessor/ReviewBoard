package com.reviewboard.verifier;

import com.reviewboard.domain.model.ReviewFinding;

import java.util.List;

/**
 * S3 阶段全量证据校验与降级汇总结果。
 */
public record S3VerifyResult(
        List<ReviewFinding> keptFindings,
        int totalInput,
        int verifiedCount,
        int downgradedCount,
        int droppedCount
) {
}
