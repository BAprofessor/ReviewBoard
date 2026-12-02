package com.reviewboard.conflict;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.agent.ReviewFindingParser;
import com.reviewboard.domain.enums.ConflictRelation;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.RelationVerdict;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.llm.LlmClientFactory;
import com.reviewboard.pipeline.s2.ReviewContext;
import dev.langchain4j.model.chat.ChatModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * S4 阶段冲突识别服务：按标准实体锚点 entityId 分桶，仅在同桶跨角色发现之间进行三态关系判定。
 * 复杂度从 O(N^2) 降至 O(K * m^2)，并受 Soft Limit 与单任务最大比对次数双重控制。
 */
@Slf4j
@Service
public class ConflictClusterService {

    public static final int MAX_PAIRS_PER_TASK = 25;
    private static final String JUDGE_ROLE = "conflict-judge";
    private static final String STAGE_S4_JUDGE = "S4_JUDGE";

    private final LlmClientFactory llmClientFactory;
    private final ObjectMapper objectMapper;

    public ConflictClusterService(LlmClientFactory llmClientFactory, ObjectMapper objectMapper) {
        this.llmClientFactory = llmClientFactory;
        this.objectMapper = objectMapper;
    }

    public S4ClusterResult clusterAndJudge(List<ReviewFinding> findings, ReviewContext ctx) {
        if (ctx.budget() != null && ctx.budget().shouldSkipChallengePhase()) {
            return new S4ClusterResult(
                    List.of(),
                    0,
                    0,
                    0,
                    0,
                    true,
                    "已触发成本保护降级（Soft Limit）：本次报告跳过冲突识别与交叉质询阶段");
        }
        if (findings == null || findings.size() < 2) {
            return new S4ClusterResult(List.of(), 0, 0, 0, 0, false, null);
        }

        Map<String, List<ReviewFinding>> buckets = new LinkedHashMap<>();
        for (ReviewFinding finding : findings) {
            if (finding.entityId() == null
                    || finding.entityId().isBlank()
                    || ReviewFindingParser.GLOBAL_ENTITY_ID.equals(finding.entityId())) {
                continue;
            }
            buckets.computeIfAbsent(finding.entityId(), k -> new ArrayList<>()).add(finding);
        }

        List<CandidatePair> candidatePairs = new ArrayList<>();
        for (Map.Entry<String, List<ReviewFinding>> entry : buckets.entrySet()) {
            List<ReviewFinding> bucket = entry.getValue();
            if (bucket.size() < 2) {
                continue;
            }
            for (int i = 0; i < bucket.size(); i++) {
                for (int j = i + 1; j < bucket.size(); j++) {
                    ReviewFinding a = bucket.get(i);
                    ReviewFinding b = bucket.get(j);
                    if (a.role() != b.role()) {
                        candidatePairs.add(new CandidatePair(entry.getKey(), a, b));
                    }
                }
            }
        }

        if (candidatePairs.isEmpty()) {
            return new S4ClusterResult(List.of(), 0, 0, 0, 0, false, null);
        }

        candidatePairs.sort(Comparator.comparingInt(this::pairPriorityScore));
        List<CandidatePair> cappedPairs = candidatePairs.size() <= MAX_PAIRS_PER_TASK
                ? candidatePairs
                : candidatePairs.subList(0, MAX_PAIRS_PER_TASK);

        Optional<ChatModel> judgeModel = llmClientFactory.createChatModel(
                JUDGE_ROLE, ctx.taskId(), STAGE_S4_JUDGE, ctx.budget());

        List<ConflictPairResult> results = new ArrayList<>();
        int dupCount = 0;
        int compCount = 0;
        int contraCount = 0;
        String degradeNote = judgeModel.isEmpty()
                ? "未配置冲突判定模型 Key，S4 已降级为轻量文本相似度启发式判定"
                : null;

        for (CandidatePair pair : cappedPairs) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            if (ctx.budget() != null && ctx.budget().isHardLimitReached()) {
                degradeNote = "S4 冲突判定阶段触及 Hard Limit 预算上限，剩余发现对已中止比对";
                break;
            }
            RelationVerdict verdict = judgePair(pair, judgeModel);
            switch (verdict.relation()) {
                case DUPLICATE -> dupCount++;
                case COMPLEMENT -> compCount++;
                case CONTRADICT -> contraCount++;
            }
            results.add(new ConflictPairResult(
                    null,
                    pair.entityId(),
                    pair.a(),
                    pair.b(),
                    verdict,
                    null,
                    null));
        }

        if (candidatePairs.size() > MAX_PAIRS_PER_TASK && degradeNote == null) {
            degradeNote = String.format(
                    "同实体跨角色待比对组合共 %d 对，已按严重度优先抽样前 %d 对进行冲突判定",
                    candidatePairs.size(), MAX_PAIRS_PER_TASK);
        }

        return new S4ClusterResult(
                List.copyOf(results),
                results.size(),
                dupCount,
                compCount,
                contraCount,
                false,
                degradeNote);
    }

    private RelationVerdict judgePair(CandidatePair pair, Optional<ChatModel> judgeModel) {
        if (judgeModel.isEmpty()) {
            return heuristicVerdict(pair.a(), pair.b());
        }
        try {
            String prompt = buildJudgePrompt(pair);
            String rawResponse = judgeModel.get().chat(prompt);
            RelationVerdict parsed = parseVerdictJson(rawResponse);
            if (parsed != null) {
                return parsed;
            }
            return heuristicVerdict(pair.a(), pair.b());
        } catch (Exception ex) {
            log.warn("S4 关系判定模型调用失败，回退启发式判定（entityId={}）: {}", pair.entityId(), ex.getMessage());
            return heuristicVerdict(pair.a(), pair.b());
        }
    }

    private String buildJudgePrompt(CandidatePair pair) {
        return """
                你是技术评审冲突仲裁官。以下两条来自不同评审角色的发现均关联到同一标准实体 [%s]，请判定它们的关系：
                - DUPLICATE：核心问题与修改诉求实质重复，可合并为一条共识；
                - COMPLEMENT：关注维度不同（如一个关注索引性能、一个关注数据脱敏），彼此不冲突可共存；
                - CONTRADICT：两者的核心论断或修改建议存在直接工程互斥/权衡矛盾（如“长期缓存于本地 JVM 内存”与“多实例强一致实时生效”互斥）。

                【发现 A（角色：%s，严重度：%s）】
                论断：%s
                理由：%s
                建议：%s

                【发现 B（角色：%s，严重度：%s）】
                论断：%s
                理由：%s
                建议：%s

                请只输出一个合法 JSON 对象，不要包含额外文字：
                {"relation":"DUPLICATE|COMPLEMENT|CONTRADICT","reason":"一句话说明判定依据","confidence":0.85}
                """.formatted(
                pair.entityId(),
                pair.a().role().name(), pair.a().finalSeverity().name(),
                truncate(pair.a().claim(), 220),
                truncate(pair.a().rationale(), 220),
                truncate(pair.a().suggestion(), 180),
                pair.b().role().name(), pair.b().finalSeverity().name(),
                truncate(pair.b().claim(), 220),
                truncate(pair.b().rationale(), 220),
                truncate(pair.b().suggestion(), 180));
    }

    RelationVerdict parseVerdictJson(String rawResponse) {
        if (rawResponse == null || rawResponse.isBlank()) {
            return null;
        }
        String trimmed = rawResponse.trim();
        if (trimmed.startsWith("```")) {
            int nl = trimmed.indexOf('\n');
            int endFence = trimmed.lastIndexOf("```");
            if (nl > 0 && endFence > nl) {
                trimmed = trimmed.substring(nl + 1, endFence).trim();
            }
        }
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        try {
            RawVerdictDto dto = objectMapper.readValue(trimmed.substring(start, end + 1), RawVerdictDto.class);
            if (dto == null || dto.relation() == null) {
                return null;
            }
            ConflictRelation relation = ConflictRelation.valueOf(dto.relation().trim().toUpperCase(Locale.ROOT));
            double conf = dto.confidence() == null ? 0.75 : Math.max(0.0, Math.min(1.0, dto.confidence()));
            String reason = (dto.reason() == null || dto.reason().isBlank()) ? "模型未提供具体理由" : dto.reason().trim();
            return new RelationVerdict(relation, reason, conf);
        } catch (Exception ex) {
            return null;
        }
    }

    private RelationVerdict heuristicVerdict(ReviewFinding a, ReviewFinding b) {
        double jaccard = charBigramJaccard(
                safeString(a.claim()) + " " + safeString(a.suggestion()),
                safeString(b.claim()) + " " + safeString(b.suggestion()));
        if (jaccard >= 0.55) {
            return new RelationVerdict(ConflictRelation.DUPLICATE, "文本语义高度重叠（启发式判定）", 0.65);
        }
        return new RelationVerdict(ConflictRelation.COMPLEMENT, "不同角色关注点互补（启发式判定）", 0.60);
    }

    private double charBigramJaccard(String s1, String s2) {
        Set<String> set1 = bigrams(s1);
        Set<String> set2 = bigrams(s2);
        if (set1.isEmpty() || set2.isEmpty()) {
            return 0.0;
        }
        int intersection = 0;
        for (String gram : set1) {
            if (set2.contains(gram)) {
                intersection++;
            }
        }
        int union = set1.size() + set2.size() - intersection;
        return union == 0 ? 0.0 : (double) intersection / union;
    }

    private Set<String> bigrams(String text) {
        String clean = text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i < clean.length() - 1; i++) {
            grams.add(clean.substring(i, i + 2));
        }
        return grams;
    }

    private int pairPriorityScore(CandidatePair pair) {
        return severityWeight(pair.a().finalSeverity()) + severityWeight(pair.b().finalSeverity());
    }

    private int severityWeight(Severity severity) {
        return switch (severity) {
            case BLOCKER -> 0;
            case SUGGESTION -> 1;
            case INFO -> 2;
        };
    }

    private String truncate(String text, int maxLen) {
        if (text == null || text.isBlank()) {
            return "无";
        }
        String trimmed = text.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen) + "...";
    }

    private String safeString(String text) {
        return text == null ? "" : text;
    }

    private record CandidatePair(String entityId, ReviewFinding a, ReviewFinding b) {
    }

    private record RawVerdictDto(String relation, String reason, Double confidence) {
    }
}
