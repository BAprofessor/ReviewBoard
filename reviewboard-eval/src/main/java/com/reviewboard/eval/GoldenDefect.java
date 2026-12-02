package com.reviewboard.eval;

import java.util.List;

/**
 * 金标数据集中的已知标准缺陷锚点。
 */
public record GoldenDefect(
        String defectId,
        String category,
        String severity,
        String description,
        List<String> matchKeywords,
        int minKeywordHits
) {
}
