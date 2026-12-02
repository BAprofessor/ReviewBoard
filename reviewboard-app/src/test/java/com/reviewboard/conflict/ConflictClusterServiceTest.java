package com.reviewboard.conflict;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.domain.enums.ConflictRelation;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.llm.LlmClientFactory;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;
import com.reviewboard.pipeline.s2.ReviewContext;
import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConflictClusterServiceTest {

    @Test
    void shouldSkipWhenSoftLimitReached() {
        LlmClientFactory llmFactory = mock(LlmClientFactory.class);
        ConflictClusterService service = new ConflictClusterService(llmFactory, new ObjectMapper());

        SoftHardTokenBudget budget = new SoftHardTokenBudget(100, 200);
        budget.recordUsage(100);

        ReviewContext ctx = new ReviewContext(
                1L, RunMode.DOC_ONLY, null, TaskHybridSearchIndex.build(List.of(), null), List.of(), budget);

        S4ClusterResult result = service.clusterAndJudge(List.of(
                finding(1L, ReviewRole.ARCH, "ENT_01", "结论A"),
                finding(2L, ReviewRole.PERF, "ENT_01", "结论B")), ctx);

        assertThat(result.skippedBySoftLimit()).isTrue();
        assertThat(result.degradeNote()).contains("Soft Limit");
        assertThat(result.allRelations()).isEmpty();
        verify(llmFactory, never()).createChatModel(anyString(), any(), anyString(), any());
    }

    @Test
    void shouldBucketByEntityIdExcludeGlobalAndSameRoleAndParseVerdicts() {
        LlmClientFactory llmFactory = mock(LlmClientFactory.class);
        ChatModel judgeModel = new ChatModel() {
            @Override
            public String chat(String userMessage) {
                if (userMessage.contains("ENT_01")) {
                    return """
                            ```json
                            {"relation":"CONTRADICT","reason":"本地永久缓存与多实例强一致互斥","confidence":0.93}
                            ```
                            """;
                }
                return "{\"relation\":\"DUPLICATE\",\"reason\":\"同义缺失索引\",\"confidence\":0.88}";
            }
        };
        when(llmFactory.createChatModel(anyString(), any(), anyString(), any()))
                .thenReturn(Optional.of(judgeModel));

        ConflictClusterService service = new ConflictClusterService(llmFactory, new ObjectMapper());
        ReviewContext ctx = new ReviewContext(
                2L, RunMode.DOC_ONLY, null, TaskHybridSearchIndex.build(List.of(), null),
                List.of(), new SoftHardTokenBudget(45_000, 60_000));

        List<ReviewFinding> findings = List.of(
                finding(1L, ReviewRole.ARCH, "ENT_01", "必须多实例强一致实时生效"),
                finding(2L, ReviewRole.PERF, "ENT_01", "建议长期缓存在本地 JVM 内存"),
                // 同角色同实体不参与自比对
                finding(3L, ReviewRole.PERF, "ENT_01", "缓存大小需设上限"),
                // ENT_GLOBAL 忽略
                finding(4L, ReviewRole.SECURITY, "ENT_GLOBAL", "缺少审计日志"),
                finding(5L, ReviewRole.TEST, "ENT_GLOBAL", "缺少异常测试")
        );

        S4ClusterResult result = service.clusterAndJudge(findings, ctx);

        // ENT_01 有 ARCH 与 PERF(x2) -> 2 对跨角色组合
        assertThat(result.totalPairsEvaluated()).isEqualTo(2);
        assertThat(result.contradictCount()).isEqualTo(2);
        assertThat(result.allRelations()).allMatch(r -> r.verdict().relation() == ConflictRelation.CONTRADICT);
    }

    @Test
    void shouldFallbackToHeuristicWhenJudgeModelAbsent() {
        LlmClientFactory llmFactory = mock(LlmClientFactory.class);
        when(llmFactory.createChatModel(anyString(), any(), anyString(), any()))
                .thenReturn(Optional.empty());

        ConflictClusterService service = new ConflictClusterService(llmFactory, new ObjectMapper());
        ReviewContext ctx = new ReviewContext(
                3L, RunMode.DOC_ONLY, null, TaskHybridSearchIndex.build(List.of(), null),
                List.of(), new SoftHardTokenBudget(45_000, 60_000));

        S4ClusterResult result = service.clusterAndJudge(List.of(
                finding(1L, ReviewRole.ARCH, "ENT_02", "booking_order 表缺少联合索引导致慢查询"),
                finding(2L, ReviewRole.PERF, "ENT_02", "booking_order 表缺少联合索引导致慢查询")), ctx);

        assertThat(result.duplicateCount()).isEqualTo(1);
        assertThat(result.degradeNote()).contains("降级");
    }

    private ReviewFinding finding(Long id, ReviewRole role, String entityId, String claim) {
        return new ReviewFinding(
                id, role, entityId, Severity.BLOCKER, Severity.BLOCKER,
                claim, "理由", "建议", null, true, 0.9, null);
    }
}
