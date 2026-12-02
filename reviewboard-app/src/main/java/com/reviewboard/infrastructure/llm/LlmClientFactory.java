package com.reviewboard.infrastructure.llm;

import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.persistence.mapper.LlmTelemetryLogMapper;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Optional;

/**
 * 懒加载、无密钥安全启动的模型客户端工厂：按角色路由模型与监听埋点。
 */
@Component
public class LlmClientFactory {

    private final ReviewBoardProperties properties;
    private final LlmTelemetryLogMapper telemetryLogMapper;

    public LlmClientFactory(
            ReviewBoardProperties properties,
            LlmTelemetryLogMapper telemetryLogMapper) {
        this.properties = properties;
        this.telemetryLogMapper = telemetryLogMapper;
    }

    public boolean isChatConfigured(String roleKey) {
        ReviewBoardProperties.RoleModelConfig roleConfig = resolveRoleConfig(roleKey);
        return StringUtils.hasText(properties.resolveApiKey(roleConfig));
    }

    public boolean isEmbeddingConfigured() {
        return StringUtils.hasText(properties.resolveEmbeddingApiKey());
    }

    public int getEmbeddingMaxBatchSize() {
        return Math.max(1, properties.getEmbedding().getMaxBatchSize());
    }

    public Optional<ChatModel> createChatModel(
            String roleKey,
            Long taskId,
            String stage,
            SoftHardTokenBudget budget) {
        ReviewBoardProperties.RoleModelConfig roleConfig = resolveRoleConfig(roleKey);
        String apiKey = properties.resolveApiKey(roleConfig);
        if (!StringUtils.hasText(apiKey)) {
            return Optional.empty();
        }
        String baseUrl = properties.resolveBaseUrl(roleConfig);
        Duration timeout = Duration.ofSeconds(Math.max(5, properties.getLlm().getTimeoutSeconds()));

        ReviewTelemetryListener listener = new ReviewTelemetryListener(
                taskId,
                roleKey,
                stage,
                roleConfig.getModelName(),
                budget,
                telemetryLogMapper);

        ChatModel model = OpenAiChatModel.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(roleConfig.getModelName())
                .temperature(roleConfig.getTemperature())
                .timeout(timeout)
                .maxRetries(1)
                .listeners(listener)
                .build();
        return Optional.of(model);
    }

    public Optional<EmbeddingModel> createEmbeddingModel() {
        String apiKey = properties.resolveEmbeddingApiKey();
        if (!StringUtils.hasText(apiKey)) {
            return Optional.empty();
        }
        ReviewBoardProperties.EmbeddingProperties emb = properties.getEmbedding();
        String baseUrl = properties.resolveEmbeddingBaseUrl();
        Duration timeout = Duration.ofSeconds(Math.max(5, properties.getLlm().getTimeoutSeconds()));

        EmbeddingModel model = OpenAiEmbeddingModel.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .modelName(emb.getModelName())
                .dimensions(emb.getDimensions())
                .maxSegmentsPerBatch(Math.max(1, emb.getMaxBatchSize()))
                .timeout(timeout)
                .maxRetries(1)
                .build();
        return Optional.of(model);
    }

    public ReviewBoardProperties.RoleModelConfig resolveRoleConfig(String roleKey) {
        if (roleKey != null && properties.getLlm().getRoles().containsKey(roleKey)) {
            return properties.getLlm().getRoles().get(roleKey);
        }
        return new ReviewBoardProperties.RoleModelConfig();
    }
}
