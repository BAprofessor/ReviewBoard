package com.reviewboard.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.ReviewFinding;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 容错解析智能体输出的 JSON 评审发现数组，并对齐 entityId 与严重度枚举。
 */
@Slf4j
@Component
public class ReviewFindingParser {

    public static final String GLOBAL_ENTITY_ID = "ENT_GLOBAL";

    private final ObjectMapper objectMapper;

    public ReviewFindingParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public List<ReviewFinding> parse(ReviewRole role, String rawOutput, Set<String> allowedEntityIds) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return List.of();
        }
        String jsonPayload = extractJsonPayload(rawOutput);
        if (jsonPayload == null) {
            log.warn("角色 {} 输出中未找到有效 JSON 数组/对象", role);
            return List.of();
        }

        try {
            JsonNode root = objectMapper.readTree(jsonPayload);
            JsonNode arrayNode = root.isArray() ? root : root.get("findings");
            if (arrayNode == null || !arrayNode.isArray()) {
                return List.of();
            }

            List<RawFindingDto> dtos = objectMapper.convertValue(arrayNode, new TypeReference<>() {
            });
            List<ReviewFinding> findings = new ArrayList<>();
            for (RawFindingDto dto : dtos) {
                if (dto == null || dto.claim() == null || dto.claim().isBlank()) {
                    continue;
                }
                String entityId = normalizeEntityId(dto.entityId(), allowedEntityIds);
                Severity severity = parseSeverity(dto.severity());
                Evidence evidence = dto.evidence() == null
                        ? null
                        : new Evidence(
                                dto.evidence().chunkId(),
                                blankToNull(dto.evidence().filePath()),
                                blankToNull(dto.evidence().quote()),
                                null,
                                null,
                                null);
                double confidence = clampConfidence(dto.confidence());

                findings.add(new ReviewFinding(
                        null,
                        role,
                        entityId,
                        severity,
                        severity,
                        dto.claim().trim(),
                        blankToNull(dto.rationale()),
                        blankToNull(dto.suggestion()),
                        evidence,
                        false,
                        confidence,
                        null));
            }
            return List.copyOf(findings);
        } catch (Exception ex) {
            log.warn("解析角色 {} 评审发现 JSON 失败: {}", role, ex.getMessage());
            return List.of();
        }
    }

    private String extractJsonPayload(String raw) {
        String trimmed = raw.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                trimmed = trimmed.substring(firstNewline + 1, lastFence).trim();
            }
        }
        int arrStart = trimmed.indexOf('[');
        int arrEnd = trimmed.lastIndexOf(']');
        int objStart = trimmed.indexOf('{');
        int objEnd = trimmed.lastIndexOf('}');

        if (arrStart >= 0 && arrEnd > arrStart && (objStart < 0 || arrStart < objStart)) {
            return trimmed.substring(arrStart, arrEnd + 1);
        }
        if (objStart >= 0 && objEnd > objStart) {
            return trimmed.substring(objStart, objEnd + 1);
        }
        return null;
    }

    private String normalizeEntityId(String rawEntityId, Set<String> allowedEntityIds) {
        if (rawEntityId == null || rawEntityId.isBlank()) {
            return GLOBAL_ENTITY_ID;
        }
        String candidate = rawEntityId.trim();
        if (allowedEntityIds != null && allowedEntityIds.contains(candidate)) {
            return candidate;
        }
        return GLOBAL_ENTITY_ID;
    }

    private Severity parseSeverity(String rawSeverity) {
        if (rawSeverity == null || rawSeverity.isBlank()) {
            return Severity.SUGGESTION;
        }
        try {
            return Severity.valueOf(rawSeverity.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return Severity.SUGGESTION;
        }
    }

    private double clampConfidence(Double value) {
        if (value == null || Double.isNaN(value) || Double.isInfinite(value)) {
            return 0.70;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    private String blankToNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.trim();
    }

    private record RawFindingDto(
            String entityId,
            String severity,
            String claim,
            String rationale,
            String suggestion,
            RawEvidenceDto evidence,
            Double confidence) {
    }

    private record RawEvidenceDto(Long chunkId, String filePath, String quote) {
    }
}
