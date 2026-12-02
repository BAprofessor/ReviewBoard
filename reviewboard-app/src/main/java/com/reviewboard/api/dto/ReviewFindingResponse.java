package com.reviewboard.api.dto;

import com.reviewboard.domain.model.Evidence;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 评审发现明细响应。
 */
public record ReviewFindingResponse(
        Long id,
        String role,
        String entityId,
        String rawSeverity,
        String finalSeverity,
        String claim,
        String rationale,
        String suggestion,
        Evidence evidence,
        boolean evidenceVerified,
        BigDecimal confidence,
        LocalDateTime createdAt
) {
}
