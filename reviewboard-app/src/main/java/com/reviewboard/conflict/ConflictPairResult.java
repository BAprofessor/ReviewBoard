package com.reviewboard.conflict;

import com.reviewboard.domain.enums.ResolutionStatus;
import com.reviewboard.domain.model.RelationVerdict;
import com.reviewboard.domain.model.ReviewFinding;

/**
 * 同实体跨角色发现对的三态关系判定及（若互斥）质询收敛结果。
 */
public record ConflictPairResult(
        Long id,
        String entityId,
        ReviewFinding findingA,
        ReviewFinding findingB,
        RelationVerdict verdict,
        ResolutionStatus resolutionStatus,
        DebateRecord debateRecord
) {

    public ConflictPairResult withId(Long newId) {
        return new ConflictPairResult(newId, entityId, findingA, findingB, verdict, resolutionStatus, debateRecord);
    }

    public ConflictPairResult withResolution(ResolutionStatus status, DebateRecord debate) {
        return new ConflictPairResult(id, entityId, findingA, findingB, verdict, status, debate);
    }
}
