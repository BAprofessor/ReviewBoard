package com.reviewboard.conflict;

/**
 * 矛盾对（CONTRADICT）的单轮定向质询与最终裁决记录。
 */
public record DebateRecord(
        String roleAResponse,
        String roleBResponse,
        String arbitrationSummary,
        String recommendedAction
) {
}
