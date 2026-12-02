package com.reviewboard.verifier;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.pipeline.s1.DocumentChunk;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;
import com.reviewboard.pipeline.s2.ReviewContext;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SlidingWindowVerifierTest {

    private final SlidingWindowVerifier verifier = new SlidingWindowVerifier();

    private final String chunk1Text = "## 1.1 下单接口\n对外暴露 `POST /api/bookings` 接口，由 `BookingService` 校验库存后创建订单。";
    private final String chunk2Text = "## 1.2 数据表设计\n核心表为 `booking_order` 与 `table_slot`，高并发下通过 Redis 预扣库存并投递 RocketMQ 异步落单。";

    private ReviewContext buildContext() {
        List<DocumentChunk> chunks = List.of(
                new DocumentChunk(10L, 1, "1.1 下单接口", chunk1Text, 20, 20 + chunk1Text.length()),
                new DocumentChunk(11L, 2, "1.2 数据表设计", chunk2Text, 120, 120 + chunk2Text.length())
        );
        TaskHybridSearchIndex index = TaskHybridSearchIndex.build(chunks, null);
        return new ReviewContext(1L, RunMode.DOC_ONLY, null, index, List.of(), new SoftHardTokenBudget(45_000, 60_000));
    }

    @Test
    void shouldVerifyNormalizedExactMatchAndComputeCharOffsets() {
        ReviewContext ctx = buildContext();
        // 故意去掉反引号并用中文逗号/空格变化测试归一化精确匹配
        Evidence evidence = new Evidence(10L, null, "对外暴露 POST /api/bookings 接口，由 BookingService 校验库存", null, null, null);
        ReviewFinding finding = new ReviewFinding(
                null, ReviewRole.SECURITY, "ENT_01", Severity.BLOCKER, Severity.BLOCKER,
                "未校验用户权限", "缺少鉴权", "加鉴权", evidence, false, 0.9, null);

        S3VerifyResult result = verifier.verifyAll(List.of(finding), ctx);

        assertThat(result.verifiedCount()).isEqualTo(1);
        assertThat(result.downgradedCount()).isZero();
        assertThat(result.keptFindings()).hasSize(1);
        ReviewFinding verified = result.keptFindings().get(0);
        assertThat(verified.evidenceVerified()).isTrue();
        assertThat(verified.finalSeverity()).isEqualTo(Severity.BLOCKER);
        assertThat(verified.evidence().similarityScore()).isEqualTo(1.0);
        assertThat(verified.evidence().charStart()).isGreaterThanOrEqualTo(20);
        assertThat(verified.evidence().charEnd()).isGreaterThan(verified.evidence().charStart());
        assertThat(verified.evidence().quote()).contains("`POST /api/bookings`");
    }

    @Test
    void shouldAutoCorrectSlightlyModifiedQuoteViaSlidingWindowLevenshtein() {
        ReviewContext ctx = buildContext();
        // 高相似度轻微改写（>= 0.85）：将 "高并发下通过" 写成 "高并发时使用"
        Evidence evidence = new Evidence(11L, null, "核心表为 booking_order 与 table_slot，高并发时使用 Redis 预扣库存并投递 RocketMQ 异步落单", null, null, null);
        ReviewFinding finding = new ReviewFinding(
                null, ReviewRole.PERF, "ENT_02", Severity.SUGGESTION, Severity.SUGGESTION,
                "缺少联合索引", "查询慢", "加索引", evidence, false, 0.85, null);

        S3VerifyResult result = verifier.verifyAll(List.of(finding), ctx);

        assertThat(result.verifiedCount()).isEqualTo(1);
        ReviewFinding verified = result.keptFindings().get(0);
        assertThat(verified.evidenceVerified()).isTrue();
        assertThat(verified.evidence().similarityScore()).isGreaterThanOrEqualTo(0.85);
        assertThat(verified.evidence().quote()).contains("高并发下通过");
    }

    @Test
    void shouldDowngradeBlockerAndSuggestionAndDropInfoOnHallucinatedQuotes() {
        ReviewContext ctx = buildContext();

        ReviewFinding blocker = new ReviewFinding(
                null, ReviewRole.SECURITY, "ENT_01", Severity.BLOCKER, Severity.BLOCKER,
                "伪造阻断项", "理由", "建议",
                new Evidence(10L, null, "这里是一段原文完全不存在的伪造引用内容片段", null, null, null),
                false, 0.8, null);

        ReviewFinding suggestion = new ReviewFinding(
                null, ReviewRole.ARCH, "ENT_01", Severity.SUGGESTION, Severity.SUGGESTION,
                "伪造建议项", "理由", "建议",
                new Evidence(10L, null, "同样在文档中根本找不到这段描述信息", null, null, null),
                false, 0.7, null);

        ReviewFinding info = new ReviewFinding(
                null, ReviewRole.TEST, "ENT_01", Severity.INFO, Severity.INFO,
                "伪造提示项", "理由", "建议",
                new Evidence(10L, null, "完全虚构的一句提示引用", null, null, null),
                false, 0.5, null);

        S3VerifyResult result = verifier.verifyAll(List.of(blocker, suggestion, info), ctx);

        assertThat(result.totalInput()).isEqualTo(3);
        assertThat(result.verifiedCount()).isZero();
        assertThat(result.downgradedCount()).isEqualTo(2);
        assertThat(result.droppedCount()).isEqualTo(1);
        assertThat(result.keptFindings()).hasSize(2);

        ReviewFinding downgradedBlocker = result.keptFindings().get(0);
        assertThat(downgradedBlocker.rawSeverity()).isEqualTo(Severity.BLOCKER);
        assertThat(downgradedBlocker.finalSeverity()).isEqualTo(Severity.SUGGESTION);
        assertThat(downgradedBlocker.evidenceVerified()).isFalse();
        assertThat(downgradedBlocker.evidence().quote()).isNull();
        assertThat(downgradedBlocker.verificationNote()).contains("证据回读未通过");

        ReviewFinding downgradedSuggestion = result.keptFindings().get(1);
        assertThat(downgradedSuggestion.rawSeverity()).isEqualTo(Severity.SUGGESTION);
        assertThat(downgradedSuggestion.finalSeverity()).isEqualTo(Severity.INFO);
        assertThat(downgradedSuggestion.evidenceVerified()).isFalse();
    }

    @Test
    void shouldUpdateChunkIdWhenMatchedOnAdjacentChunk() {
        ReviewContext ctx = buildContext();
        // 故意填 chunkId=10L，但 quote 实际在相邻块 chunkId=11L 中
        Evidence evidence = new Evidence(10L, null, "核心表为 `booking_order` 与 `table_slot`", null, null, null);
        ReviewFinding finding = new ReviewFinding(
                null, ReviewRole.PERF, "ENT_02", Severity.BLOCKER, Severity.BLOCKER,
                "表结构索引缺失", "缺少联合索引", "加联合索引", evidence, false, 0.9, null);

        S3VerifyResult result = verifier.verifyAll(List.of(finding), ctx);

        assertThat(result.verifiedCount()).isEqualTo(1);
        ReviewFinding verified = result.keptFindings().get(0);
        assertThat(verified.evidenceVerified()).isTrue();
        assertThat(verified.evidence().chunkId()).isEqualTo(11L);
    }
}
