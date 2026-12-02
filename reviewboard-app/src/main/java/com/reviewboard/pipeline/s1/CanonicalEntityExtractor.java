package com.reviewboard.pipeline.s1;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.domain.model.CanonicalEntity;
import dev.langchain4j.model.chat.ChatModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * S1 前置标准实体词表抽取器：
 * 先通过正则提取标题、API 路径、SQL 表名与反引号标识符，再调用轻量模型归并规范化为 ENT_01~ENT_20；
 * 当未配置模型或调用/解析失败时，确定性降级为正则兜底词表。
 */
@Slf4j
@Component
public class CanonicalEntityExtractor {

    private static final int MAX_PROMPT_DOC_CHARS = 6000;
    private static final int MAX_ENTITIES = 20;
    private static final int FALLBACK_MAX_ENTITIES = 15;

    private static final Pattern API_PATTERN =
            Pattern.compile("\\b(GET|POST|PUT|DELETE|PATCH)\\s+(/[A-Za-z0-9_./{}-]+)");
    private static final Pattern SQL_TABLE_PATTERN =
            Pattern.compile("(?i)(?:CREATE\\s+TABLE(?:\\s+IF\\s+NOT\\s+EXISTS)?|FROM|JOIN|INTO|UPDATE)\\s+`?([a-zA-Z_][a-zA-Z0-9_]*)`?");
    private static final Pattern BACKTICK_PATTERN =
            Pattern.compile("`([A-Za-z0-9_./:-]{3,60})`");

    private final ObjectMapper objectMapper;

    public CanonicalEntityExtractor(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public EntityExtractionResult extract(List<DocumentChunk> chunks, Optional<ChatModel> chatModel) {
        RegexCandidates candidates = extractRegexCandidates(chunks);
        if (chatModel == null || chatModel.isEmpty()) {
            return new EntityExtractionResult(
                    buildFallbackEntities(candidates),
                    true,
                    "未配置实体抽取模型 Key，标准实体词表已降级为正则规则抽取");
        }

        try {
            String prompt = buildPrompt(chunks, candidates);
            String rawResponse = chatModel.get().chat(prompt);
            List<CanonicalEntity> parsed = parseEntitiesJson(rawResponse);
            if (parsed.isEmpty()) {
                return new EntityExtractionResult(
                        buildFallbackEntities(candidates),
                        true,
                        "实体抽取模型返回为空或格式非法，已降级为正则规则抽取");
            }
            return new EntityExtractionResult(parsed, false, null);
        } catch (Exception ex) {
            log.warn("LLM 实体抽取失败，降级为正则抽取: {}", ex.getMessage());
            return new EntityExtractionResult(
                    buildFallbackEntities(candidates),
                    true,
                    "实体抽取模型调用失败，已降级为正则规则抽取: " + ex.getMessage());
        }
    }

    RegexCandidates extractRegexCandidates(List<DocumentChunk> chunks) {
        Set<String> headings = new LinkedHashSet<>();
        Set<String> apis = new LinkedHashSet<>();
        Set<String> tables = new LinkedHashSet<>();
        Set<String> identifiers = new LinkedHashSet<>();

        if (chunks != null) {
            for (DocumentChunk chunk : chunks) {
                if (chunk.headingPath() != null && !chunk.headingPath().isBlank()
                        && !"Document".equals(chunk.headingPath())) {
                    String[] parts = chunk.headingPath().split(">");
                    String leaf = parts[parts.length - 1].trim();
                    if (!leaf.isEmpty()) {
                        headings.add(leaf);
                    }
                }
                String content = chunk.content();
                if (content == null) {
                    continue;
                }
                Matcher apiMatcher = API_PATTERN.matcher(content);
                while (apiMatcher.find()) {
                    apis.add(apiMatcher.group(1) + " " + apiMatcher.group(2));
                }
                Matcher sqlMatcher = SQL_TABLE_PATTERN.matcher(content);
                while (sqlMatcher.find()) {
                    String table = sqlMatcher.group(1);
                    if (!isSqlNoiseKeyword(table)) {
                        tables.add(table);
                    }
                }
                Matcher btMatcher = BACKTICK_PATTERN.matcher(content);
                while (btMatcher.find() && identifiers.size() < 40) {
                    identifiers.add(btMatcher.group(1));
                }
            }
        }
        return new RegexCandidates(
                List.copyOf(headings),
                List.copyOf(apis),
                List.copyOf(tables),
                List.copyOf(identifiers));
    }

    private String buildPrompt(List<DocumentChunk> chunks, RegexCandidates candidates) {
        StringBuilder docSummary = new StringBuilder();
        if (chunks != null) {
            for (DocumentChunk chunk : chunks) {
                if (docSummary.length() >= MAX_PROMPT_DOC_CHARS) {
                    break;
                }
                String block = "[" + chunk.headingPath() + "]\n" + chunk.content() + "\n\n";
                int remain = MAX_PROMPT_DOC_CHARS - docSummary.length();
                if (block.length() <= remain) {
                    docSummary.append(block);
                } else {
                    docSummary.append(block, 0, remain);
                    break;
                }
            }
        }

        return """
                你是技术方案评审系统的前置实体对齐助手。请阅读下面的技术方案摘要与正则预提取候选，归并出 8 到 20 个核心标准实体（如核心接口/流程、数据表/存储、中间件链路、关键模块或服务），用于后续多角色评审对齐。

                【严格输出要求】
                1. 只输出一个合法的 JSON 数组，不要包含 Markdown 代码块之外的任何解释文字。
                2. 每个元素格式：{"entityId":"ENT_01","name":"实体规范名称","aliases":["别名1","接口路径","表名"]}
                3. entityId 从 ENT_01 起顺序编号，最多不超过 20 个；将同义对象（如“下单接口”、“POST /api/orders”、“OrderService”）归并到同一个实体的 aliases 中。

                【正则预提取候选】
                - 章节标题：%s
                - HTTP 接口：%s
                - 数据表名：%s
                - 代码标识符：%s

                【文档摘要】
                %s
                """.formatted(
                candidates.headings(),
                candidates.apis(),
                candidates.tables(),
                candidates.identifiers(),
                docSummary.toString());
    }

    List<CanonicalEntity> parseEntitiesJson(String rawResponse) throws Exception {
        if (rawResponse == null || rawResponse.isBlank()) {
            return List.of();
        }
        String jsonArray = extractJsonArray(rawResponse);
        if (jsonArray == null) {
            return List.of();
        }

        List<RawEntityDto> rawList = objectMapper.readValue(jsonArray, new TypeReference<>() {
        });
        if (rawList == null || rawList.isEmpty()) {
            return List.of();
        }

        Map<String, CanonicalEntity> deduped = new LinkedHashMap<>();
        int seq = 1;
        for (RawEntityDto item : rawList) {
            if (item == null || item.name() == null || item.name().isBlank()) {
                continue;
            }
            String cleanName = item.name().trim();
            if (deduped.containsKey(cleanName)) {
                continue;
            }
            String entityId = String.format("ENT_%02d", seq++);
            List<String> aliases = item.aliases() == null
                    ? List.of()
                    : item.aliases().stream()
                            .filter(a -> a != null && !a.isBlank())
                            .map(String::trim)
                            .distinct()
                            .toList();
            deduped.put(cleanName, new CanonicalEntity(entityId, cleanName, aliases));
            if (deduped.size() >= MAX_ENTITIES) {
                break;
            }
        }
        return List.copyOf(deduped.values());
    }

    private String extractJsonArray(String text) {
        String trimmed = text.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                trimmed = trimmed.substring(firstNewline + 1, lastFence).trim();
            }
        }
        int start = trimmed.indexOf('[');
        int end = trimmed.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return null;
        }
        return trimmed.substring(start, end + 1);
    }

    private List<CanonicalEntity> buildFallbackEntities(RegexCandidates candidates) {
        List<CanonicalEntity> entities = new ArrayList<>();
        Set<String> seenNames = new LinkedHashSet<>();

        for (String table : candidates.tables()) {
            addFallbackEntity(entities, seenNames, "数据表 " + table, List.of(table));
        }
        for (String api : candidates.apis()) {
            addFallbackEntity(entities, seenNames, "接口 " + api, List.of(api));
        }
        for (String heading : candidates.headings()) {
            addFallbackEntity(entities, seenNames, heading, List.of(heading));
        }
        if (entities.isEmpty()) {
            entities.add(new CanonicalEntity("ENT_01", "整体技术方案", List.of()));
        }
        return List.copyOf(entities);
    }

    private void addFallbackEntity(
            List<CanonicalEntity> entities,
            Set<String> seenNames,
            String name,
            List<String> aliases) {
        if (entities.size() >= FALLBACK_MAX_ENTITIES || !seenNames.add(name)) {
            return;
        }
        String entityId = String.format("ENT_%02d", entities.size() + 1);
        entities.add(new CanonicalEntity(entityId, name, aliases));
    }

    private boolean isSqlNoiseKeyword(String token) {
        String upper = token.toUpperCase();
        return Set.of("SELECT", "WHERE", "VALUES", "SET", "TABLE", "DUAL", "INTO").contains(upper);
    }

    record RegexCandidates(
            List<String> headings,
            List<String> apis,
            List<String> tables,
            List<String> identifiers) {
    }

    private record RawEntityDto(String entityId, String name, List<String> aliases) {
    }
}
