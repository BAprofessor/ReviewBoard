package com.reviewboard.eval;

/**
 * 单个金标用例的评测结果明细。
 */
public record EvalCaseOutcome(
        String caseId,
        String title,
        int expectedDefectCount,
        int matchedDefectCount,
        int totalFindings,
        int matchedFindings,
        int hallucinatedFindings,
        int droppedHallucinatedFindings,
        int expectedConflictCount,
        int detectedConflictCount,
        long latencyMs,
        int totalTokens
) {

    public double recall() {
        return expectedDefectCount == 0 ? 1.0 : (double) matchedDefectCount / expectedDefectCount;
    }

    public double precision() {
        return totalFindings == 0 ? 0.0 : (double) matchedFindings / totalFindings;
    }

    public double hallucinationRate() {
        int totalEvaluated = totalFindings + Math.max(0, droppedHallucinatedFindings);
        return totalEvaluated == 0 ? 0.0 : (double) hallucinatedFindings / totalEvaluated;
    }

    public double conflictDetectionRate() {
        return expectedConflictCount == 0 ? 1.0 : (double) detectedConflictCount / expectedConflictCount;
    }
}
