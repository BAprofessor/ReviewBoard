package com.reviewboard.eval;

/**
 * 将评测汇总指标渲染为 Markdown 基准报告。
 */
public class EvalReportFormatter {

    public String formatMarkdown(EvalSummary summary) {
        StringBuilder md = new StringBuilder();
        md.append("# ReviewBoard Golden Dataset 自动化评测报告\n\n");
        md.append("## 1. 核心指标汇总（").append(summary.totalCases()).append(" 份样本）\n\n");
        md.append("| 评测维度 | 实测结果 | 明细统计 |\n");
        md.append("| :--- | :---: | :--- |\n");
        md.append(String.format("| **金标缺陷召回率 (Recall)** | **%.1f%%** | %d / %d 个标准缺陷 |\n",
                summary.recall() * 100.0, summary.totalMatchedDefects(), summary.totalExpectedDefects()));
        md.append(String.format("| **有效结论精确率 (Precision)** | **%.1f%%** | %d / %d 条输出命中金标 |\n",
                summary.precision() * 100.0, summary.totalMatchedFindings(), summary.totalFindings()));
        int totalEvaluated = summary.totalFindings() + summary.totalDroppedHallucinatedFindings();
        md.append(String.format("| **伪造引用幻觉率 (Hallucination)** | **%.1f%%** | %d / %d 条未通过回读（含 S3 丢弃 %d 条） |\n",
                summary.hallucinationRate() * 100.0,
                summary.totalHallucinatedFindings(),
                totalEvaluated,
                summary.totalDroppedHallucinatedFindings()));
        md.append(String.format("| **跨角色冲突检出率** | **%.1f%%** | %d / %d 个预设互斥冲突 |\n",
                summary.conflictDetectionRate() * 100.0, summary.totalDetectedConflicts(), summary.totalExpectedConflicts()));
        md.append(String.format("| **平均单次评审耗时 / Token** | **%.1fs** | 平均 %.0f tokens/次 |\n\n",
                summary.avgLatencyMs() / 1000.0, summary.avgTokens()));

        md.append("## 2. 分用例明细\n\n");
        md.append("| 用例 ID | 标题 | Recall | Precision | 幻觉率 | 冲突检出 | 耗时(s) | Tokens |\n");
        md.append("| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :---: |\n");
        for (EvalCaseOutcome o : summary.caseOutcomes()) {
            md.append(String.format("| `%s` | %s | %.1f%% (%d/%d) | %.1f%% (%d/%d) | %.1f%% | %d/%d | %.1f | %d |\n",
                    o.caseId(),
                    o.title(),
                    o.recall() * 100.0, o.matchedDefectCount(), o.expectedDefectCount(),
                    o.precision() * 100.0, o.matchedFindings(), o.totalFindings(),
                    o.hallucinationRate() * 100.0,
                    o.detectedConflictCount(), o.expectedConflictCount(),
                    o.latencyMs() / 1000.0,
                    o.totalTokens()));
        }
        return md.toString();
    }
}
