package com.reviewboard.pipeline.s2;

import com.reviewboard.domain.enums.ReviewRole;

/**
 * S2 单角色并发执行状态回调载荷。
 */
public record RoleProgressUpdate(
        ReviewRole role,
        String status,
        int findingCount,
        String note
) {
}
