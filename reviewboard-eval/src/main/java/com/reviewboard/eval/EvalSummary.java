package com.reviewboard.eval;

import java.util.List;

/**
 * 整套金标数据集评测汇总指标。
 */
public record EvalSummary(
        int totalCases,
        int totalExpectedDefects,
        int totalMatchedDefects,
        int totalFindings,
        int totalMatchedFindings,
        int totalHallucinatedFindings,
        int totalDroppedHallucinatedFindings,
        int totalExpectedConflicts,
        int totalDetectedConflicts,
        double recall,
        double precision,
        double hallucinationRate,
        double conflictDetectionRate,
        double avgLatencyMs,
        double avgTokens,
        List<EvalCaseOutcome> caseOutcomes
) {
}
