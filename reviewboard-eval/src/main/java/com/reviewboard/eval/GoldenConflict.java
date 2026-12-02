package com.reviewboard.eval;

import java.util.List;

/**
 * 金标数据集中的预期跨角色互斥冲突锚点。
 */
public record GoldenConflict(
        String conflictId,
        String description,
        List<String> matchKeywords
) {
}
