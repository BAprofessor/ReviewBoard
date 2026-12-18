package com.reviewboard.api;

import com.reviewboard.config.ReviewBoardProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class HealthController {

    private final ReviewBoardProperties properties;
    private final String applicationName;

    public HealthController(
            ReviewBoardProperties properties,
            @Value("${spring.application.name:reviewboard}") String applicationName) {
        this.properties = properties;
        this.applicationName = applicationName;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, String> roleModels = new LinkedHashMap<>();
        properties.getLlm().getRoles().forEach((role, cfg) -> roleModels.put(role, cfg.getModelName()));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "UP");
        result.put("application", applicationName);
        result.put("embeddingModel", properties.getEmbedding().getModelName());
        result.put("softLimit", properties.getBudget().getSoftLimit());
        result.put("hardLimit", properties.getBudget().getHardLimit());
        result.put("apiKeyConfigured", StringUtils.hasText(properties.getLlm().getDefaultApiKey())
                && StringUtils.hasText(properties.resolveEmbeddingApiKey()));
        result.put("roleModels", roleModels);
        return result;
    }
}
