package com.reviewboard.pipeline.s2;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.model.ReviewFinding;

import java.util.List;

/**
 * 单个评审角色的执行结果记录（含正常完成、预算跳过或超时降级状态）。
 */
public record RoleReviewOutcome(
        ReviewRole role,
        List<ReviewFinding> findings,
        boolean succeeded,
        boolean skippedByBudget,
        String note
) {
}
