package com.reviewboard.eval;

import com.reviewboard.api.dto.ReviewConflictResponse;
import com.reviewboard.api.dto.ReviewFindingResponse;
import com.reviewboard.conflict.DebateRecord;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class EvalMetricsCalculatorTest {

    private final EvalMetricsCalculator calculator = new EvalMetricsCalculator();
    private final EvalReportFormatter formatter = new EvalReportFormatter();

    @Test
    void shouldCalculateRecallPrecisionHallucinationAndConflictRate() {
        GoldenCase goldenCase = new GoldenCase(
                "CASE_T1",
                "测试方案",
                "t1.md",
                "# doc",
                List.of(
                        new GoldenDefect("D1", "SECURITY", "BLOCKER", "越权漏洞", List.of("越权", "归属"), 1),
                        new GoldenDefect("D2", "PERF", "BLOCKER", "缺少联合索引", List.of("索引", "全表"), 2)
                ),
                List.of(
                        new GoldenConflict("C1", "本地缓存与强一致冲突", List.of("缓存", "强一致"))
                ));

        List<ReviewFindingResponse> findings = List.of(
                new ReviewFindingResponse(1L, "SECURITY", "ENT_01", "BLOCKER", "BLOCKER",
                        "接口未校验订单归属导致越权", "分析", "加校验", null, true, BigDecimal.valueOf(0.9), LocalDateTime.now()),
                new ReviewFindingResponse(2L, "PERF", "ENT_02", "BLOCKER", "SUGGESTION",
                        "建议优化接口文案", "无依据", "改文案", null, false, BigDecimal.valueOf(0.6), LocalDateTime.now())
        );

        List<ReviewConflictResponse> conflicts = List.of(
                new ReviewConflictResponse(10L, "ENT_03", 1L, 2L, "CONTRADICT",
                        "本地永久缓存与多实例强一致存在互斥", "COMPROMISE",
                        new DebateRecord("A", "B", "改为短TTL", "落地建议"), LocalDateTime.now())
        );

        EvalCaseOutcome outcome = calculator.evaluate(
                goldenCase, findings, conflicts, 2, 12000L, 18000);

        assertThat(outcome.matchedDefectCount()).isEqualTo(1);
        assertThat(outcome.recall()).isCloseTo(0.5, within(1e-6));
        assertThat(outcome.precision()).isCloseTo(0.5, within(1e-6));
        // 1 unverified kept + 2 dropped INFO hallucinations = 3 / (2 + 2) = 0.75
        assertThat(outcome.hallucinatedFindings()).isEqualTo(3);
        assertThat(outcome.droppedHallucinatedFindings()).isEqualTo(2);
        assertThat(outcome.hallucinationRate()).isCloseTo(0.75, within(1e-6));
        assertThat(outcome.conflictDetectionRate()).isCloseTo(1.0, within(1e-6));

        EvalSummary summary = calculator.summarize(List.of(outcome));
        String markdown = formatter.formatMarkdown(summary);
        assertThat(markdown).contains("# ReviewBoard Golden Dataset 自动化评测报告");
        assertThat(markdown).contains("75.0%");
        assertThat(markdown).contains("含 S3 丢弃 2 条");
        assertThat(markdown).contains("100.0%");
        assertThat(markdown).contains("CASE_T1");
        assertThat(markdown).doesNotContain("¥");
    }
}
