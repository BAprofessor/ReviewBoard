package com.reviewboard.report;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.model.ReviewFinding;

import java.util.List;

/**
 * 经过 DUPLICATE 共识去重合并后的评审发现条目。
 */
public record MergedFinding(
        ReviewFinding primary,
        List<ReviewRole> supportingRoles,
        boolean crossRoleConsensus
) {
}
