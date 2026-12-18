package com.reviewboard.agent;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.util.ReviewUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;

@Slf4j
@Component
@RequiredArgsConstructor
public class ReviewFindingParser {

    public static final String GLOBAL_ENTITY_ID = "ENT_GLOBAL";
    private final ObjectMapper objectMapper;

    public List<ReviewFinding> parse(ReviewRole role, String rawOutput, Set<String> allowedEntityIds) {
        String jsonPayload = ReviewUtils.extractJsonPayload(rawOutput);
        if (jsonPayload == null) {
            if (rawOutput != null && !rawOutput.isBlank()) log.warn("角色 {} 输出中未找到有效 JSON 数组/对象", role);
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(jsonPayload);
            JsonNode arrayNode = root.isArray() ? root : root.get("findings");
            if (arrayNode == null || !arrayNode.isArray()) return List.of();

            List<RawFindingDto> dtos = objectMapper.convertValue(arrayNode, new TypeReference<>() {});
            List<ReviewFinding> findings = new ArrayList<>();
            for (RawFindingDto dto : dtos) {
                if (dto == null || dto.claim() == null || dto.claim().isBlank()) continue;
                String candidateId = ReviewUtils.blankToNull(dto.entityId());
                String entityId = (candidateId != null && allowedEntityIds != null && allowedEntityIds.contains(candidateId))
                        ? candidateId : GLOBAL_ENTITY_ID;
                Severity sev = parseSeverity(dto.severity());
                Evidence evidence = dto.evidence() == null ? null : new Evidence(
                        dto.evidence().chunkId(), ReviewUtils.blankToNull(dto.evidence().filePath()),
                        ReviewUtils.blankToNull(dto.evidence().quote()), null, null, null);
                double conf = (dto.confidence() == null || Double.isNaN(dto.confidence()) || Double.isInfinite(dto.confidence()))
                        ? 0.70 : Math.max(0.0, Math.min(1.0, dto.confidence()));

                findings.add(new ReviewFinding(null, role, entityId, sev, sev, dto.claim().trim(),
                        ReviewUtils.blankToNull(dto.rationale()), ReviewUtils.blankToNull(dto.suggestion()),
                        evidence, false, conf, null));
            }
            return List.copyOf(findings);
        } catch (Exception ex) {
            log.warn("解析角色 {} 评审发现 JSON 失败: {}", role, ex.getMessage());
            return List.of();
        }
    }

    private Severity parseSeverity(String raw) {
        if (raw == null || raw.isBlank()) return Severity.SUGGESTION;
        try { return Severity.valueOf(raw.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException ex) { return Severity.SUGGESTION; }
    }

    private record RawFindingDto(
            String entityId, String severity, String claim, String rationale,
            String suggestion, RawEvidenceDto evidence, Double confidence) {}
    private record RawEvidenceDto(Long chunkId, String filePath, String quote) {}
}
