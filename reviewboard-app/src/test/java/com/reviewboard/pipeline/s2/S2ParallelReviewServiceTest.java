package com.reviewboard.pipeline.s2;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.agent.ReviewFindingParser;
import com.reviewboard.agent.RolePromptBuilder;
import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.llm.LlmClientFactory;
import com.reviewboard.pipeline.s1.DocumentChunk;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;
import com.reviewboard.tool.RoleToolFactory;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class S2ParallelReviewServiceTest {

    @Test
    void shouldIsolateSingleRoleFailureAndAggregateRemainingRoles() {
        LlmClientFactory llmClientFactory = mock(LlmClientFactory.class);
        ChatModel dummyChatModel = mock(ChatModel.class);
        when(llmClientFactory.resolveRoleConfig(anyString())).thenReturn(new ReviewBoardProperties.RoleModelConfig());
        when(llmClientFactory.createChatModel(anyString(), eq(1L), eq("S2_REVIEW"), any()))
                .thenReturn(Optional.of(dummyChatModel));

        ReviewBoardProperties props = new ReviewBoardProperties();
        props.getBudget().setRoleTimeoutSeconds(10);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            S2ParallelReviewService service = new S2ParallelReviewService(
                    llmClientFactory,
                    new RoleToolFactory(),
                    new RolePromptBuilder(),
                    new ReviewFindingParser(new ObjectMapper()),
                    props,
                    executor) {
                @Override
                protected String invokeRoleAgent(
                        ReviewRole role,
                        ChatModel chatModel,
                        List<Object> tools,
                        String systemPrompt,
                        String userPrompt,
                        int maxToolInvocations) {
                    if (role == ReviewRole.PERF) {
                        throw new RuntimeException("simulated PERF error");
                    }
                    return """
                            [{"entityId":"ENT_01","severity":"BLOCKER","claim":"%s发现问题","evidence":{"chunkId":1,"quote":"示例原文"},"confidence":0.9}]
                            """.formatted(role.name());
                }
            };

            ReviewContext ctx = new ReviewContext(
                    1L,
                    RunMode.DOC_ONLY,
                    null,
                    TaskHybridSearchIndex.build(List.of(new DocumentChunk(1L, 1, "1. 概览", "示例原文片段", 0, 6)), null),
                    List.of(new CanonicalEntity("ENT_01", "示例", List.of())),
                    new SoftHardTokenBudget(45_000, 60_000));

            S2ReviewResult result = service.execute(ctx);

            assertThat(result.findings()).hasSize(3);
            assertThat(result.degradeNotes()).hasSize(1);
            assertThat(result.degradeNotes().get(0)).contains("PERF");
        }
    }

    @Test
    void shouldSkipAllRolesWhenHardLimitReached() {
        LlmClientFactory llmClientFactory = mock(LlmClientFactory.class);
        SoftHardTokenBudget exhaustedBudget = new SoftHardTokenBudget(100, 200);
        exhaustedBudget.recordUsage(200);

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            S2ParallelReviewService service = new S2ParallelReviewService(
                    llmClientFactory,
                    new RoleToolFactory(),
                    new RolePromptBuilder(),
                    new ReviewFindingParser(new ObjectMapper()),
                    new ReviewBoardProperties(),
                    executor);

            ReviewContext ctx = new ReviewContext(
                    2L,
                    RunMode.DOC_ONLY,
                    null,
                    TaskHybridSearchIndex.build(List.of(), null),
                    List.of(),
                    exhaustedBudget);

            S2ReviewResult result = service.execute(ctx);

            assertThat(result.findings()).isEmpty();
            assertThat(result.outcomes()).hasSize(4);
            assertThat(result.outcomes()).allMatch(RoleReviewOutcome::skippedByBudget);
        }
    }

    @Test
    void shouldGracefullyFinalizeWithoutToolsWhenRoundTripsExceeded() {
        LlmClientFactory llmClientFactory = mock(LlmClientFactory.class);
        ReviewBoardProperties.RoleModelConfig roleConfig = new ReviewBoardProperties.RoleModelConfig();
        roleConfig.setMaxToolInvocations(1);
        when(llmClientFactory.resolveRoleConfig(anyString())).thenReturn(roleConfig);

        AtomicInteger callCount = new AtomicInteger(0);
        AtomicInteger finalizeCount = new AtomicInteger(0);
        ChatModel loopingChatModel = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                int seq = callCount.incrementAndGet();
                boolean hasTools = request.toolSpecifications() != null && !request.toolSpecifications().isEmpty();
                if (hasTools) {
                    return ChatResponse.builder()
                            .aiMessage(AiMessage.from(ToolExecutionRequest.builder()
                                    .id("call-" + seq)
                                    .name("listDocOutline")
                                    .arguments("{}")
                                    .build()))
                            .build();
                }
                finalizeCount.incrementAndGet();
                List<ChatMessage> msgs = request.messages();
                assertThat(msgs).isNotEmpty();
                assertThat(msgs.get(msgs.size() - 1)).isInstanceOf(UserMessage.class);
                return ChatResponse.builder()
                        .aiMessage(AiMessage.from("""
                                [{"entityId":"ENT_01","severity":"BLOCKER","claim":"无工具收口成功产出","evidence":{"chunkId":1,"quote":"示例原文片段"},"confidence":0.88}]
                                """))
                        .build();
            }
        };
        when(llmClientFactory.createChatModel(anyString(), eq(3L), eq("S2_REVIEW"), any()))
                .thenReturn(Optional.of(loopingChatModel));

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            S2ParallelReviewService service = new S2ParallelReviewService(
                    llmClientFactory,
                    new RoleToolFactory(),
                    new RolePromptBuilder(),
                    new ReviewFindingParser(new ObjectMapper()),
                    new ReviewBoardProperties(),
                    executor);

            ReviewContext ctx = new ReviewContext(
                    3L,
                    RunMode.DOC_ONLY,
                    null,
                    TaskHybridSearchIndex.build(List.of(new DocumentChunk(1L, 1, "1. 概览", "示例原文片段", 0, 6)), null),
                    List.of(new CanonicalEntity("ENT_01", "示例", List.of())),
                    new SoftHardTokenBudget(45_000, 60_000));

            S2ReviewResult result = service.execute(ctx);

            assertThat(finalizeCount.get()).isEqualTo(4);
            assertThat(result.findings()).hasSize(4);
            assertThat(result.degradeNotes()).isEmpty();
            assertThat(result.outcomes()).allMatch(RoleReviewOutcome::succeeded);
        }
    }
}
