package com.reviewboard.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

@Data
@ConfigurationProperties(prefix = "reviewboard")
public class ReviewBoardProperties {

    private LlmProperties llm = new LlmProperties();
    private EmbeddingProperties embedding = new EmbeddingProperties();
    private BudgetProperties budget = new BudgetProperties();

    public String resolveBaseUrl(RoleModelConfig cfg) {
        return (cfg != null && StringUtils.hasText(cfg.getBaseUrl())) ? cfg.getBaseUrl() : llm.getDefaultBaseUrl();
    }

    public String resolveApiKey(RoleModelConfig cfg) {
        return (cfg != null && StringUtils.hasText(cfg.getApiKey())) ? cfg.getApiKey() : llm.getDefaultApiKey();
    }

    public String resolveEmbeddingBaseUrl() {
        return StringUtils.hasText(embedding.getBaseUrl()) ? embedding.getBaseUrl() : llm.getDefaultBaseUrl();
    }

    public String resolveEmbeddingApiKey() {
        return StringUtils.hasText(embedding.getApiKey()) ? embedding.getApiKey() : llm.getDefaultApiKey();
    }

    @Data
    public static class LlmProperties {
        private String defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";
        private String defaultApiKey = "";
        private int timeoutSeconds = 90;
        private Map<String, RoleModelConfig> roles = new LinkedHashMap<>();
    }

    @Data
    public static class RoleModelConfig {
        private String baseUrl;
        private String apiKey;
        private String modelName = "deepseek-v4.1-flash-1017";
        private double temperature = 0.2;
        private int maxToolInvocations = 8;
    }

    @Data
    public static class EmbeddingProperties {
        private String baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";
        private String apiKey = "";
        private String modelName = "text-embedding-v4";
        private int dimensions = 1024;
        private int maxBatchSize = 10;
    }

    @Data
    public static class BudgetProperties {
        private int softLimit = 800_000;
        private int hardLimit = 1_000_000;
        private int roleTimeoutSeconds = 90;
    }
}
