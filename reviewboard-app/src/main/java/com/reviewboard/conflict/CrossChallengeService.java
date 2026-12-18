package com.reviewboard.conflict;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.domain.enums.ConflictRelation;
import com.reviewboard.domain.enums.ResolutionStatus;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.llm.LlmClientFactory;
import com.reviewboard.infrastructure.util.ReviewUtils;
import com.reviewboard.pipeline.s2.ReviewContext;
import dev.langchain4j.model.chat.ChatModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.*;

@Slf4j
@Service
public class CrossChallengeService {

    private static final String STAGE_S5_CHALLENGE = "S5_CHALLENGE";
    private static final String JUDGE_ROLE = "conflict-judge";

    private final LlmClientFactory llmClientFactory;
    private final ObjectMapper objectMapper;
    private final ReviewBoardProperties properties;
    private final ExecutorService virtualThreadExecutor;

    public CrossChallengeService(
            LlmClientFactory llmClientFactory, ObjectMapper objectMapper, ReviewBoardProperties properties,
            @Qualifier("reviewVirtualThreadExecutor") ExecutorService virtualThreadExecutor) {
        this.llmClientFactory = llmClientFactory;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.virtualThreadExecutor = virtualThreadExecutor;
    }

    public S5ChallengeResult challenge(List<ConflictPairResult> s4Relations, ReviewContext ctx) {
        if (s4Relations == null || s4Relations.isEmpty()) return new S5ChallengeResult(List.of(), 0, 0, List.of());

        List<ConflictPairResult> finalRelations = new ArrayList<>(s4Relations.size());
        List<String> degradeNotes = new ArrayList<>();
        int challenged = 0, unresolved = 0;

        for (ConflictPairResult pair : s4Relations) {
            if (Thread.currentThread().isInterrupted()) break;
            if (pair.verdict() == null || pair.verdict().relation() != ConflictRelation.CONTRADICT) {
                finalRelations.add(pair);
                continue;
            }
            challenged++;
            if (ctx.budget() != null && ctx.budget().isHardLimitReached()) {
                unresolved++;
                String note = "实体 " + pair.entityId() + " 质询触发 Hard Limit 预算上限，已标记为 UNRESOLVED 交由人工拍板";
                degradeNotes.add(note);
                finalRelations.add(pair.withResolution(ResolutionStatus.UNRESOLVED,
                        new DebateRecord("预算已达上限，跳过举证回应", "预算已达上限，跳过举证回应", note, "请架构师结合双方原始意见权衡拍板")));
                continue;
            }

            ConflictPairResult resolved = executeSingleRoundChallenge(pair, ctx, degradeNotes);
            if (resolved == null) break;
            if (resolved.resolutionStatus() == ResolutionStatus.UNRESOLVED) unresolved++;
            finalRelations.add(resolved);
        }
        return new S5ChallengeResult(List.copyOf(finalRelations), challenged, unresolved, List.copyOf(degradeNotes));
    }

    private ConflictPairResult executeSingleRoundChallenge(ConflictPairResult pair, ReviewContext ctx, List<String> notes) {
        ReviewFinding a = pair.findingA(), b = pair.findingB();
        long timeoutSec = Math.max(10L, Math.min(60L, properties.getBudget().getRoleTimeoutSeconds()));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec);

        Future<String> futA = virtualThreadExecutor.submit(() -> requestRebuttal(a, b, pair.entityId(), ctx));
        Future<String> futB = virtualThreadExecutor.submit(() -> requestRebuttal(b, a, pair.entityId(), ctx));

        String respA, respB;
        try {
            respA = awaitRebuttal(futA, a.role(), deadline, notes);
            respB = awaitRebuttal(futB, b.role(), deadline, notes);
        } catch (InterruptedException ex) {
            futA.cancel(true);
            futB.cancel(true);
            Thread.currentThread().interrupt();
            return null;
        }
        if (Thread.currentThread().isInterrupted()) return null;

        ArbitrationVerdict arb = arbitrate(pair, respA, respB, ctx);
        return pair.withResolution(arb.status(), new DebateRecord(respA, respB, arb.summary(), arb.recommendedAction()));
    }

    private String requestRebuttal(ReviewFinding self, ReviewFinding opponent, String entityId, ReviewContext ctx) {
        Optional<ChatModel> model = llmClientFactory.createChatModel(self.role().configKey(), ctx.taskId(), STAGE_S5_CHALLENGE, ctx.budget());
        if (model.isEmpty()) return "未配置模型 Key，保留原始观点：" + ReviewUtils.truncateEllipsis(self.claim(), 120);
        return model.get().chat(buildStatelessChallengePrompt(entityId, self, opponent));
    }

    private String awaitRebuttal(Future<String> future, ReviewRole role, long deadline, List<String> notes) throws InterruptedException {
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L && !future.isDone()) throw new TimeoutException("质询回应超出统一截止时间");
            String resp = future.get(Math.max(1L, remaining), TimeUnit.NANOSECONDS);
            return (resp == null || resp.isBlank()) ? "角色未返回具体回应" : ReviewUtils.truncateEllipsis(resp.trim(), 500);
        } catch (InterruptedException ex) {
            future.cancel(true);
            throw ex;
        } catch (Exception ex) {
            future.cancel(true);
            String note = "S5 质询角色 " + role.name() + " 回应失败: " + ex.getMessage();
            log.warn(note);
            notes.add(note);
            return "质询回应超时或调用失败，维持原判";
        }
    }

    private ArbitrationVerdict arbitrate(ConflictPairResult pair, String respA, String respB, ReviewContext ctx) {
        Optional<ChatModel> judge = llmClientFactory.createChatModel(JUDGE_ROLE, ctx.taskId(), STAGE_S5_CHALLENGE, ctx.budget());
        if (judge.isEmpty()) {
            return new ArbitrationVerdict(ResolutionStatus.UNRESOLVED, "未配置仲裁模型 Key，无法执行自动裁决", "请由技术负责人结合双方论据人工拍板");
        }
        try {
            ArbitrationVerdict parsed = parseArbitrationJson(judge.get().chat(buildArbitrationPrompt(pair, respA, respB)));
            if (parsed != null) return parsed;
        } catch (Exception ex) {
            log.warn("S5 仲裁调用失败（entityId={}）: {}", pair.entityId(), ex.getMessage());
        }
        return new ArbitrationVerdict(ResolutionStatus.UNRESOLVED,
                "仲裁输出解析失败，保留双方争论交由人类架构师决策", "建议围绕业务一致性与性能 SLA 指标召开专项评审拍板");
    }

    private String buildStatelessChallengePrompt(String entityId, ReviewFinding self, ReviewFinding opp) {
        return """
                你是【%s】评审专家。针对标准实体 [%s]，你的结论与另一位评审专家存在观点冲突。请基于精简摘要进行【单轮定向回应】（200字以内）：
                1. 若对方论据指出了你忽略的硬性约束（如强一致/安全/SLA），请坦诚让步并给出折中方案；
                2. 若你的观点在当前场景依然成立，请给出简洁具体的工程依据。

                【你的原始观点】
                - 论断：%s
                - 依据：%s
                - 原文证据：%s

                【对方的冲突观点（%s）】
                - 论断：%s
                - 依据：%s
                - 原文证据：%s
                """.formatted(
                self.role().name(), entityId,
                ReviewUtils.truncateEllipsis(self.claim(), 150), ReviewUtils.truncateEllipsis(self.rationale(), 200), extractQuote(self),
                opp.role().name(),
                ReviewUtils.truncateEllipsis(opp.claim(), 150), ReviewUtils.truncateEllipsis(opp.rationale(), 200), extractQuote(opp));
    }

    private String buildArbitrationPrompt(ConflictPairResult pair, String respA, String respB) {
        return """
                你是技术方案评审委员会主席。请结合双方原始观点及单轮质询回应，对实体 [%s] 的分歧给出最终裁决：
                - RESOLVED_A：采纳 A 方结论（B 方让步或论据不足）
                - RESOLVED_B：采纳 B 方结论（A 方让步或论据不足）
                - COMPROMISE：给出兼顾双方的可落地折中方案
                - UNRESOLVED：双方均有合理工程依据且属于重大架构 Trade-off，需交由人类架构师拍板

                【A 方（%s）】：%s
                【A 方质询回应】：%s

                【B 方（%s）】：%s
                【B 方质询回应】：%s

                请只输出一个合法 JSON 对象：
                {"resolutionStatus":"RESOLVED_A|RESOLVED_B|COMPROMISE|UNRESOLVED","arbitrationSummary":"裁决总结(100字内)","recommendedAction":"建议落地方案(120字内)"}
                """.formatted(
                pair.entityId(),
                pair.findingA().role().name(), ReviewUtils.truncateEllipsis(pair.findingA().claim(), 150), ReviewUtils.truncateEllipsis(respA, 260),
                pair.findingB().role().name(), ReviewUtils.truncateEllipsis(pair.findingB().claim(), 150), ReviewUtils.truncateEllipsis(respB, 260));
    }

    ArbitrationVerdict parseArbitrationJson(String raw) {
        String json = ReviewUtils.extractJsonObject(raw);
        if (json == null) return null;
        try {
            RawArbitrationDto dto = objectMapper.readValue(json, RawArbitrationDto.class);
            if (dto == null || dto.resolutionStatus() == null) return null;
            ResolutionStatus status = ResolutionStatus.valueOf(dto.resolutionStatus().trim().toUpperCase(Locale.ROOT));
            String summary = ReviewUtils.blankToNull(dto.arbitrationSummary()) == null ? "已完成单轮裁决" : dto.arbitrationSummary().trim();
            String action = ReviewUtils.blankToNull(dto.recommendedAction()) == null ? "请按裁决结论修订技术方案" : dto.recommendedAction().trim();
            return new ArbitrationVerdict(status, summary, action);
        } catch (Exception ex) {
            return null;
        }
    }

    private String extractQuote(ReviewFinding f) {
        return (f.evidence() == null || ReviewUtils.blankToNull(f.evidence().quote()) == null)
                ? "无直接原文引用" : ReviewUtils.truncateEllipsis(f.evidence().quote(), 120);
    }

    record ArbitrationVerdict(ResolutionStatus status, String summary, String recommendedAction) {}
    private record RawArbitrationDto(String resolutionStatus, String arbitrationSummary, String recommendedAction) {}
}
