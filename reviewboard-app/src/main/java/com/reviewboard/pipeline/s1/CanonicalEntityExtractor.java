package com.reviewboard.pipeline.s1;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.infrastructure.util.ReviewUtils;
import dev.langchain4j.model.chat.ChatModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
@RequiredArgsConstructor
public class CanonicalEntityExtractor {

    private static final int MAX_PROMPT_DOC_CHARS = 6000;
    private static final int MAX_ENTITIES = 20;
    private static final int FALLBACK_MAX_ENTITIES = 15;
    private static final Set<String> SQL_NOISE = Set.of("SELECT", "WHERE", "VALUES", "SET", "TABLE", "DUAL", "INTO");

    private static final Pattern API_PATTERN = Pattern.compile("\\b(GET|POST|PUT|DELETE|PATCH)\\s+(/[A-Za-z0-9_./{}-]+)");
    private static final Pattern SQL_TABLE_PATTERN = Pattern.compile("(?i)(?:CREATE\\s+TABLE(?:\\s+IF\\s+NOT\\s+EXISTS)?|FROM|JOIN|INTO|UPDATE)\\s+`?([a-zA-Z_][a-zA-Z0-9_]*)`?");
    private static final Pattern BACKTICK_PATTERN = Pattern.compile("`([A-Za-z0-9_./:-]{3,60})`");

    private final ObjectMapper objectMapper;

    public EntityExtractionResult extract(List<DocumentChunk> chunks, Optional<ChatModel> chatModel) {
        RegexCandidates candidates = extractRegexCandidates(chunks);
        if (chatModel == null || chatModel.isEmpty()) {
            return new EntityExtractionResult(buildFallbackEntities(candidates), true,
                    "未配置实体抽取模型 Key，标准实体词表已降级为正则规则抽取");
        }
        try {
            List<CanonicalEntity> parsed = parseEntitiesJson(chatModel.get().chat(buildPrompt(chunks, candidates)));
            if (parsed.isEmpty()) {
                return new EntityExtractionResult(buildFallbackEntities(candidates), true,
                        "实体抽取模型返回为空或格式非法，已降级为正则规则抽取");
            }
            return new EntityExtractionResult(parsed, false, null);
        } catch (Exception ex) {
            log.warn("LLM 实体抽取失败，降级为正则抽取: {}", ex.getMessage());
            return new EntityExtractionResult(buildFallbackEntities(candidates), true,
                    "实体抽取模型调用失败，已降级为正则规则抽取: " + ex.getMessage());
        }
    }

    RegexCandidates extractRegexCandidates(List<DocumentChunk> chunks) {
        Set<String> headings = new LinkedHashSet<>(), apis = new LinkedHashSet<>(),
                tables = new LinkedHashSet<>(), identifiers = new LinkedHashSet<>();
        if (chunks != null) {
            for (DocumentChunk chunk : chunks) {
                if (chunk.headingPath() != null && !chunk.headingPath().isBlank() && !"Document".equals(chunk.headingPath())) {
                    String[] parts = chunk.headingPath().split(">");
                    String leaf = parts[parts.length - 1].trim();
                    if (!leaf.isEmpty()) headings.add(leaf);
                }
                String content = chunk.content();
                if (content == null) continue;
                Matcher apiM = API_PATTERN.matcher(content);
                while (apiM.find()) apis.add(apiM.group(1) + " " + apiM.group(2));
                Matcher sqlM = SQL_TABLE_PATTERN.matcher(content);
                while (sqlM.find()) {
                    String table = sqlM.group(1);
                    if (!SQL_NOISE.contains(table.toUpperCase(Locale.ROOT))) tables.add(table);
                }
                Matcher btM = BACKTICK_PATTERN.matcher(content);
                while (btM.find() && identifiers.size() < 40) identifiers.add(btM.group(1));
            }
        }
        return new RegexCandidates(List.copyOf(headings), List.copyOf(apis), List.copyOf(tables), List.copyOf(identifiers));
    }

    private String buildPrompt(List<DocumentChunk> chunks, RegexCandidates candidates) {
        StringBuilder docSummary = new StringBuilder();
        if (chunks != null) {
            for (DocumentChunk c : chunks) {
                int remain = MAX_PROMPT_DOC_CHARS - docSummary.length();
                if (remain <= 0) break;
                String block = "[" + c.headingPath() + "]\n" + c.content() + "\n\n";
                docSummary.append(block, 0, Math.min(block.length(), remain));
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
                """.formatted(candidates.headings(), candidates.apis(), candidates.tables(), candidates.identifiers(), docSummary);
    }

    List<CanonicalEntity> parseEntitiesJson(String rawResponse) throws Exception {
        String jsonArray = ReviewUtils.extractJsonArray(rawResponse);
        if (jsonArray == null) return List.of();
        List<RawEntityDto> rawList = objectMapper.readValue(jsonArray, new TypeReference<>() {});
        if (rawList == null || rawList.isEmpty()) return List.of();

        Map<String, CanonicalEntity> deduped = new LinkedHashMap<>();
        int seq = 1;
        for (RawEntityDto item : rawList) {
            if (item == null || item.name() == null || item.name().isBlank()) continue;
            String name = item.name().trim();
            if (deduped.containsKey(name)) continue;
            List<String> aliases = item.aliases() == null ? List.of()
                    : item.aliases().stream().filter(a -> a != null && !a.isBlank()).map(String::trim).distinct().toList();
            deduped.put(name, new CanonicalEntity(String.format("ENT_%02d", seq++), name, aliases));
            if (deduped.size() >= MAX_ENTITIES) break;
        }
        return List.copyOf(deduped.values());
    }

    private List<CanonicalEntity> buildFallbackEntities(RegexCandidates c) {
        List<CanonicalEntity> entities = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        c.tables().forEach(t -> addFallback(entities, seen, "数据表 " + t, t));
        c.apis().forEach(a -> addFallback(entities, seen, "接口 " + a, a));
        c.headings().forEach(h -> addFallback(entities, seen, h, h));
        if (entities.isEmpty()) entities.add(new CanonicalEntity("ENT_01", "整体技术方案", List.of()));
        return List.copyOf(entities);
    }

    private void addFallback(List<CanonicalEntity> list, Set<String> seen, String name, String alias) {
        if (list.size() < FALLBACK_MAX_ENTITIES && seen.add(name)) {
            list.add(new CanonicalEntity(String.format("ENT_%02d", list.size() + 1), name, List.of(alias)));
        }
    }

    record RegexCandidates(List<String> headings, List<String> apis, List<String> tables, List<String> identifiers) {}
    private record RawEntityDto(String entityId, String name, List<String> aliases) {}
}
