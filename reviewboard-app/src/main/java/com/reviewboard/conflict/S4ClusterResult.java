package com.reviewboard.conflict;

import java.util.List;

/**
 * S4 冲突聚类阶段汇总结果。
 */
public record S4ClusterResult(
        List<ConflictPairResult> allRelations,
        int totalPairsEvaluated,
        int duplicateCount,
        int complementCount,
        int contradictCount,
        boolean skippedBySoftLimit,
        String degradeNote
) {
}
