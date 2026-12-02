package com.reviewboard.pipeline.s2;

import com.reviewboard.domain.model.ReviewFinding;

import java.util.List;

/**
 * S2 四角色并行评审汇总结果。
 */
public record S2ReviewResult(
        List<ReviewFinding> findings,
        List<RoleReviewOutcome> outcomes,
        List<String> degradeNotes
) {
}
