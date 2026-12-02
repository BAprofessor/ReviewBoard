package com.reviewboard.conflict;

import java.util.List;

/**
 * S5 单轮定向交叉质询阶段结果。
 */
public record S5ChallengeResult(
        List<ConflictPairResult> allRelations,
        int challengedCount,
        int unresolvedCount,
        List<String> degradeNotes
) {
}
