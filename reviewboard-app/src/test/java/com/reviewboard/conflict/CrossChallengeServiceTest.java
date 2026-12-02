package com.reviewboard.conflict;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.domain.enums.ConflictRelation;
import com.reviewboard.domain.enums.ResolutionStatus;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.RelationVerdict;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.llm.LlmClientFactory;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;
import com.reviewboard.pipeline.s2.ReviewContext;
import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CrossChallengeServiceTest {

    @Test
    void shouldRunStatelessSingleRoundChallengeAndArbitrateContradict() {
        LlmClientFactory llmFactory = mock(LlmClientFactory.class);
        ChatModel archModel = new ChatModel() {
            @Override
            public String chat(String msg) {
                return "架构重申：多实例下场馆上下线必须 1 秒内生效，本地永久缓存必然产生脏读。";
            }
        };
        ChatModel perfModel = new ChatModel() {
            @Override
            public String chat(String msg) {
                return "性能让步：同意取消永久缓存，改为 Redis 集中缓存 + 本地 5 秒短 TTL 并订阅广播刷新。";
            }
        };
        ChatModel judgeModel = new ChatModel() {
            @Override
            public String chat(String msg) {
                return """
                        {"resolutionStatus":"COMPROMISE","arbitrationSummary":"性能方让步为短 TTL 配合广播刷新，兼顾一致性与延迟","recommendedAction":"采用 Redis + 本地 5s 短 TTL + MQ 刷新事件"}
                        """;
            }
        };

        when(llmFactory.createChatModel(eq("arch"), any(), eq("S5_CHALLENGE"), any()))
                .thenReturn(Optional.of(archModel));
        when(llmFactory.createChatModel(eq("perf"), any(), eq("S5_CHALLENGE"), any()))
                .thenReturn(Optional.of(perfModel));
        when(llmFactory.createChatModel(eq("conflict-judge"), any(), eq("S5_CHALLENGE"), any()))
                .thenReturn(Optional.of(judgeModel));

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            CrossChallengeService service = new CrossChallengeService(
                    llmFactory, new ObjectMapper(), new ReviewBoardProperties(), executor);

            ReviewFinding a = new ReviewFinding(1L, ReviewRole.ARCH, "ENT_11",
                    Severity.BLOCKER, Severity.BLOCKER, "多实例强一致要求禁止永久本地缓存",
                    "各节点内存独立会脏读", "改用集中式缓存", null, true, 0.9, null);
            ReviewFinding b = new ReviewFinding(2L, ReviewRole.PERF, "ENT_11",
                    Severity.SUGGESTION, Severity.SUGGESTION, "本地 JVM 缓存可降低读取延迟",
                    "减少网络 RT", "保留本地缓存", null, true, 0.85, null);

            ConflictPairResult contradict = new ConflictPairResult(
                    null, "ENT_11", a, b,
                    new RelationVerdict(ConflictRelation.CONTRADICT, "缓存策略冲突", 0.9),
                    null, null);
            ConflictPairResult complement = new ConflictPairResult(
                    null, "ENT_04", a, b,
                    new RelationVerdict(ConflictRelation.COMPLEMENT, "维度互补", 0.8),
                    null, null);

            ReviewContext ctx = new ReviewContext(
                    1L, RunMode.DOC_ONLY, null, TaskHybridSearchIndex.build(List.of(), null),
                    List.of(), new SoftHardTokenBudget(45_000, 60_000));

            S5ChallengeResult result = service.challenge(List.of(contradict, complement), ctx);

            assertThat(result.challengedCount()).isEqualTo(1);
            assertThat(result.unresolvedCount()).isZero();
            assertThat(result.allRelations()).hasSize(2);
            ConflictPairResult resolved = result.allRelations().get(0);
            assertThat(resolved.resolutionStatus()).isEqualTo(ResolutionStatus.COMPROMISE);
            assertThat(resolved.debateRecord().roleAResponse()).contains("架构重申");
            assertThat(resolved.debateRecord().roleBResponse()).contains("性能让步");
            assertThat(resolved.debateRecord().recommendedAction()).contains("短 TTL");
        }
    }

    @Test
    void shouldMarkUnresolvedWhenHardLimitReached() {
        LlmClientFactory llmFactory = mock(LlmClientFactory.class);
        SoftHardTokenBudget budget = new SoftHardTokenBudget(100, 200);
        budget.recordUsage(200);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            CrossChallengeService service = new CrossChallengeService(
                    llmFactory, new ObjectMapper(), new ReviewBoardProperties(), executor);

            ReviewFinding a = new ReviewFinding(1L, ReviewRole.ARCH, "ENT_11",
                    Severity.BLOCKER, Severity.BLOCKER, "A", "r", "s", null, true, 0.9, null);
            ReviewFinding b = new ReviewFinding(2L, ReviewRole.PERF, "ENT_11",
                    Severity.BLOCKER, Severity.BLOCKER, "B", "r", "s", null, true, 0.9, null);
            ConflictPairResult contradict = new ConflictPairResult(
                    null, "ENT_11", a, b,
                    new RelationVerdict(ConflictRelation.CONTRADICT, "冲突", 0.9),
                    null, null);

            ReviewContext ctx = new ReviewContext(
                    2L, RunMode.DOC_ONLY, null, TaskHybridSearchIndex.build(List.of(), null), List.of(), budget);

            S5ChallengeResult result = service.challenge(List.of(contradict), ctx);

            assertThat(result.unresolvedCount()).isEqualTo(1);
            assertThat(result.degradeNotes()).hasSize(1);
            assertThat(result.allRelations().get(0).resolutionStatus()).isEqualTo(ResolutionStatus.UNRESOLVED);
        }
    }
}
