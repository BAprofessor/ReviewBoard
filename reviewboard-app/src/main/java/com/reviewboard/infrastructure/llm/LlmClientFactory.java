package com.reviewboard.infrastructure.llm;

import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.persistence.mapper.LlmTelemetryLogMapper;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class LlmClientFactory {

    private final ReviewBoardProperties properties;
    private final LlmTelemetryLogMapper telemetryLogMapper;

    public boolean isChatConfigured(String roleKey) {
        return StringUtils.hasText(properties.resolveApiKey(resolveRoleConfig(roleKey)));
    }

    public boolean isEmbeddingConfigured() {
        return StringUtils.hasText(properties.resolveEmbeddingApiKey());
    }

    public int getEmbeddingMaxBatchSize() {
        return Math.max(1, properties.getEmbedding().getMaxBatchSize());
    }

    public Optional<ChatModel> createChatModel(String roleKey, Long taskId, String stage, SoftHardTokenBudget budget) {
        var cfg = resolveRoleConfig(roleKey);
        String apiKey = properties.resolveApiKey(cfg);
        if (!StringUtils.hasText(apiKey)) return Optional.empty();
        var listener = new ReviewTelemetryListener(taskId, roleKey, stage, cfg.getModelName(), budget, telemetryLogMapper);
        return Optional.of(OpenAiChatModel.builder()
                .baseUrl(properties.resolveBaseUrl(cfg))
                .apiKey(apiKey)
                .modelName(cfg.getModelName())
                .temperature(cfg.getTemperature())
                .timeout(Duration.ofSeconds(Math.max(5, properties.getLlm().getTimeoutSeconds())))
                .maxRetries(1)
                .listeners(listener)
                .build());
    }

    public Optional<EmbeddingModel> createEmbeddingModel() {
        String apiKey = properties.resolveEmbeddingApiKey();
        if (!StringUtils.hasText(apiKey)) return Optional.empty();
        var emb = properties.getEmbedding();
        return Optional.of(OpenAiEmbeddingModel.builder()
                .baseUrl(properties.resolveEmbeddingBaseUrl())
                .apiKey(apiKey)
                .modelName(emb.getModelName())
                .dimensions(emb.getDimensions())
                .maxSegmentsPerBatch(Math.max(1, emb.getMaxBatchSize()))
                .timeout(Duration.ofSeconds(Math.max(5, properties.getLlm().getTimeoutSeconds())))
                .maxRetries(1)
                .build());
    }

    public ReviewBoardProperties.RoleModelConfig resolveRoleConfig(String roleKey) {
        return (roleKey != null && properties.getLlm().getRoles().containsKey(roleKey))
                ? properties.getLlm().getRoles().get(roleKey)
                : new ReviewBoardProperties.RoleModelConfig();
    }
}
