package com.reviewboard.domain.model;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.Severity;

/**
 * 单个评审角色的评审发现（含原始/降级后严重度与证据回读校验结果）。
 */
public record ReviewFinding(
        Long id,
        ReviewRole role,
        String entityId,
        Severity rawSeverity,
        Severity finalSeverity,
        String claim,
        String rationale,
        String suggestion,
        Evidence evidence,
        boolean evidenceVerified,
        double confidence,
        String verificationNote
) {

    public ReviewFinding withId(Long newId) {
        return new ReviewFinding(
                newId,
                role,
                entityId,
                rawSeverity,
                finalSeverity,
                claim,
                rationale,
                suggestion,
                evidence,
                evidenceVerified,
                confidence,
                verificationNote);
    }

    public ReviewFinding withVerification(
            Severity updatedFinalSeverity,
            Evidence updatedEvidence,
            boolean verified,
            String note) {
        return new ReviewFinding(
                id,
                role,
                entityId,
                rawSeverity,
                updatedFinalSeverity,
                claim,
                rationale,
                suggestion,
                updatedEvidence,
                verified,
                confidence,
                note);
    }
}
