package com.reviewboard.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * ReviewBoard 外部化配置属性，绑定 reviewboard.* 前缀。
 */
@Data
@ConfigurationProperties(prefix = "reviewboard")
public class ReviewBoardProperties {

    private LlmProperties llm = new LlmProperties();
    private EmbeddingProperties embedding = new EmbeddingProperties();
    private BudgetProperties budget = new BudgetProperties();

    /**
     * 解析指定角色生效的 Base URL；若角色未单独覆盖，则回退到全局默认地址。
     */
    public String resolveBaseUrl(RoleModelConfig roleConfig) {
        if (roleConfig != null && StringUtils.hasText(roleConfig.getBaseUrl())) {
            return roleConfig.getBaseUrl();
        }
        return llm.getDefaultBaseUrl();
    }

    /**
     * 解析指定角色生效的 API Key；若角色未单独覆盖，则回退到全局默认 Key。
     */
    public String resolveApiKey(RoleModelConfig roleConfig) {
        if (roleConfig != null && StringUtils.hasText(roleConfig.getApiKey())) {
            return roleConfig.getApiKey();
        }
        return llm.getDefaultApiKey();
    }

    /**
     * 解析 Embedding 生效的 Base URL；若未单独配置，则回退到全局默认地址。
     */
    public String resolveEmbeddingBaseUrl() {
        if (StringUtils.hasText(embedding.getBaseUrl())) {
            return embedding.getBaseUrl();
        }
        return llm.getDefaultBaseUrl();
    }

    /**
     * 解析 Embedding 生效的 API Key；若未单独配置，则回退到全局默认 Key。
     */
    public String resolveEmbeddingApiKey() {
        if (StringUtils.hasText(embedding.getApiKey())) {
            return embedding.getApiKey();
        }
        return llm.getDefaultApiKey();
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
