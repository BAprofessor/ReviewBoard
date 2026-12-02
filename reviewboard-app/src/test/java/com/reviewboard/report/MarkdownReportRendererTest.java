package com.reviewboard.report;

import com.reviewboard.conflict.ConflictPairResult;
import com.reviewboard.conflict.DebateRecord;
import com.reviewboard.domain.enums.ConflictRelation;
import com.reviewboard.domain.enums.ResolutionStatus;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.RelationVerdict;
import com.reviewboard.domain.model.ReviewFinding;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownReportRendererTest {

    private final MarkdownReportRenderer renderer = new MarkdownReportRenderer();

    @Test
    void shouldMergeDuplicatesRenderDebateAndDegradeBanner() {
        ReviewFinding f1 = new ReviewFinding(
                1L, ReviewRole.ARCH, "ENT_05", Severity.BLOCKER, Severity.BLOCKER,
                "缺少超时自动关单状态流转", "PAID_PENDING 无出口", "增加超时关单任务",
                new Evidence(2L, null, "未设计超时未支付自动关单流转", 120, 134, 1.0),
                true, 0.92, null);
        ReviewFinding f2 = new ReviewFinding(
                2L, ReviewRole.TEST, "ENT_05", Severity.SUGGESTION, Severity.SUGGESTION,
                "缺少订单超时关闭逻辑", "无法测试超时回滚", "补充超时关单规则",
                new Evidence(2L, null, "未设计超时未支付自动关单流转", 120, 134, 1.0),
                true, 0.85, null);
        ReviewFinding f3 = new ReviewFinding(
                3L, ReviewRole.PERF, "ENT_11", Severity.BLOCKER, Severity.SUGGESTION,
                "疑似本地缓存内存溢出风险", "未设定上限", "设置 LRU 容量限制",
                new Evidence(4L, null, null, null, null, 0.42),
                false, 0.70, "[⚠️ 证据回读未通过，请人工核实]");

        ConflictPairResult duplicatePair = new ConflictPairResult(
                10L, "ENT_05", f1, f2,
                new RelationVerdict(ConflictRelation.DUPLICATE, "均指缺少超时关单流转", 0.95),
                null, null);
        ConflictPairResult contradictPair = new ConflictPairResult(
                11L, "ENT_11", f1, f3,
                new RelationVerdict(ConflictRelation.CONTRADICT, "本地永久缓存与强一致冲突", 0.91),
                ResolutionStatus.UNRESOLVED,
                new DebateRecord("架构坚持强一致", "性能强调超低延迟", "存在架构权衡", "请架构师拍板"));

        ReportContext ctx = new ReportContext(
                9L,
                "booking-design.md",
                1,
                RunMode.DOC_ONLY,
                null,
                List.of(
                        new CanonicalEntity("ENT_05", "订单状态流转", List.of("PAID_PENDING")),
                        new CanonicalEntity("ENT_11", "JVM 本地缓存", List.of("ConcurrentHashMap"))),
                List.of(f1, f2, f3),
                List.of(duplicatePair, contradictPair),
                24000,
                List.of("测试降级说明"),
                true);

        String markdown = renderer.render(ctx);

        assertThat(markdown).contains("# ReviewBoard 技术方案评审报告");
        assertThat(markdown).contains("原始 3 条 → 共识去重后 2 条");
        assertThat(markdown).contains("已触发预算保护降级：本次报告跳过 S4/S5 冲突质询阶段");
        assertThat(markdown).doesNotContain("估算成本");
        assertThat(markdown).doesNotContain("¥");
        assertThat(markdown).contains("ARCH、TEST（交叉共识）");
        assertThat(markdown).contains("## 1. 核心架构分歧与交叉质询纪要");
        assertThat(markdown).contains("UNRESOLVED");
        assertThat(markdown).contains("请架构师拍板");
        assertThat(markdown).contains("[⚠️ 证据回读未通过，请人工核实]");
    }

    @Test
    void shouldNotDuplicateSoftLimitDegradeNote() {
        ReportContext ctx = new ReportContext(
                10L,
                "soft-limit.md",
                1,
                RunMode.DOC_ONLY,
                null,
                List.of(),
                List.of(),
                List.of(),
                46000,
                List.of("已触发成本保护降级（Soft Limit）：本次报告跳过冲突识别与交叉质询阶段"),
                true);

        String markdown = renderer.render(ctx);

        int count = markdown.split("跳过", -1).length - 1;
        assertThat(count).isEqualTo(1);
    }
}
