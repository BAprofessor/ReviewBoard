package com.reviewboard.eval;

import java.util.List;

/**
 * 单份金标评测用例（技术方案原文 + 预期缺陷列表 + 预期冲突列表）。
 */
public record GoldenCase(
        String caseId,
        String title,
        String docName,
        String markdownContent,
        List<GoldenDefect> expectedDefects,
        List<GoldenConflict> expectedConflicts
) {
}
