package com.reviewboard.domain.model;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.Severity;

public record ReviewFinding(
        Long id, ReviewRole role, String entityId, Severity rawSeverity, Severity finalSeverity,
        String claim, String rationale, String suggestion, Evidence evidence,
        boolean evidenceVerified, double confidence, String verificationNote
) {
    public ReviewFinding withId(Long newId) {
        return new ReviewFinding(newId, role, entityId, rawSeverity, finalSeverity, claim,
                rationale, suggestion, evidence, evidenceVerified, confidence, verificationNote);
    }

    public ReviewFinding withVerification(Severity updatedSev, Evidence updatedEvidence, boolean verified, String note) {
        return new ReviewFinding(id, role, entityId, rawSeverity, updatedSev, claim,
                rationale, suggestion, updatedEvidence, verified, confidence, note);
    }
}
