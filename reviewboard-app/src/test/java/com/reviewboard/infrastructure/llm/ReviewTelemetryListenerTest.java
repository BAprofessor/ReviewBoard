package com.reviewboard.infrastructure.llm;

import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.persistence.entity.LlmTelemetryLogEntity;
import com.reviewboard.infrastructure.persistence.mapper.LlmTelemetryLogMapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ReviewTelemetryListenerTest {

    @Test
    void shouldUpdateBudgetAndInsertSuccessTelemetryOnResponse() {
        LlmTelemetryLogMapper mapper = mock(LlmTelemetryLogMapper.class);
        SoftHardTokenBudget budget = new SoftHardTokenBudget(45_000, 60_000);
        ReviewTelemetryListener listener = new ReviewTelemetryListener(
                10L, "entity-extractor", "S1_ENTITY", "qwen-turbo", budget, mapper);

        Map<Object, Object> attrs = new HashMap<>();
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("ping")).build();
        listener.onRequest(new ChatModelRequestContext(request, ModelProvider.OPEN_AI, attrs));

        AiMessage aiMessage = AiMessage.builder()
                .toolExecutionRequests(List.of(
                        ToolExecutionRequest.builder().id("1").name("searchDoc").arguments("{}").build()))
                .build();
        ChatResponse response = ChatResponse.builder()
                .aiMessage(aiMessage)
                .modelName("qwen-turbo")
                .tokenUsage(new TokenUsage(120, 45, 165))
                .build();

        listener.onResponse(new ChatModelResponseContext(response, request, ModelProvider.OPEN_AI, attrs));

        assertThat(budget.getUsedTokens()).isEqualTo(165);
        ArgumentCaptor<LlmTelemetryLogEntity> captor = ArgumentCaptor.forClass(LlmTelemetryLogEntity.class);
        verify(mapper).insert(captor.capture());

        LlmTelemetryLogEntity logEntity = captor.getValue();
        assertThat(logEntity.getTaskId()).isEqualTo(10L);
        assertThat(logEntity.getRole()).isEqualTo("entity-extractor");
        assertThat(logEntity.getStage()).isEqualTo("S1_ENTITY");
        assertThat(logEntity.getPromptTokens()).isEqualTo(120);
        assertThat(logEntity.getOutputTokens()).isEqualTo(45);
        assertThat(logEntity.getToolCallsCount()).isEqualTo(1);
        assertThat(logEntity.getStatus()).isEqualTo("SUCCESS");
    }

    @Test
    void shouldRecordTimeoutAndErrorStatusesCorrectly() {
        LlmTelemetryLogMapper mapper = mock(LlmTelemetryLogMapper.class);
        ReviewTelemetryListener listener = new ReviewTelemetryListener(
                11L, "arch", "S2_REVIEW", "deepseek-v3", null, mapper);

        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("ping")).build();
        listener.onError(new ChatModelErrorContext(
                new RuntimeException("read failed", new SocketTimeoutException("Read timed out")),
                request,
                ModelProvider.OPEN_AI,
                new HashMap<>()));
        listener.onError(new ChatModelErrorContext(
                new IllegalStateException("HTTP 401 unauthorized"),
                request,
                ModelProvider.OPEN_AI,
                new HashMap<>()));

        ArgumentCaptor<LlmTelemetryLogEntity> captor = ArgumentCaptor.forClass(LlmTelemetryLogEntity.class);
        verify(mapper, org.mockito.Mockito.times(2)).insert(captor.capture());

        assertThat(captor.getAllValues().get(0).getStatus()).isEqualTo("TIMEOUT");
        assertThat(captor.getAllValues().get(1).getStatus()).isEqualTo("ERROR");
    }
}
