package com.reviewboard.api.dto;

import com.reviewboard.conflict.DebateRecord;
import java.time.LocalDateTime;

public record ReviewConflictResponse(
        Long id, String entityId, Long findingAId, Long findingBId, String relation,
        String judgeReason, String resStatus, DebateRecord debateSummary, LocalDateTime createdAt) {}
