package com.reviewboard.api.dto;

import com.reviewboard.conflict.DebateRecord;

import java.time.LocalDateTime;

/**
 * 跨角色冲突与质询收敛明细响应。
 */
public record ReviewConflictResponse(
        Long id,
        String entityId,
        Long findingAId,
        Long findingBId,
        String relation,
        String judgeReason,
        String resStatus,
        DebateRecord debateSummary,
        LocalDateTime createdAt
) {
}
