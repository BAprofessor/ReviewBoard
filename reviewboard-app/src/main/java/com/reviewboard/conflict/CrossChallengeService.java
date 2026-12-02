package com.reviewboard.conflict;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.domain.enums.ConflictRelation;
import com.reviewboard.domain.enums.ResolutionStatus;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.llm.LlmClientFactory;
import com.reviewboard.pipeline.s2.ReviewContext;
import dev.langchain4j.model.chat.ChatModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * S5 无状态单轮定向交叉质询服务：
 * 仅对 CONTRADICT 互斥对提取精简核心摘要并发往双方模型进行单轮举证反驳（不复用 S2 ChatMemory 防上下文爆炸），
 * 随后由仲裁官裁决为 RESOLVED_A / RESOLVED_B / COMPROMISE / UNRESOLVED。
 */
@Slf4j
@Service
public class CrossChallengeService {

    private static final String STAGE_S5_CHALLENGE = "S5_CHALLENGE";
    private static final String JUDGE_ROLE = "conflict-judge";
    private static final String ARBITRATOR_LOG_ROLE = "arbitrator";

    private final LlmClientFactory llmClientFactory;
    private final ObjectMapper objectMapper;
    private final ReviewBoardProperties properties;
    private final ExecutorService virtualThreadExecutor;

    public CrossChallengeService(
            LlmClientFactory llmClientFactory,
            ObjectMapper objectMapper,
            ReviewBoardProperties properties,
            @Qualifier("reviewVirtualThreadExecutor") ExecutorService virtualThreadExecutor) {
        this.llmClientFactory = llmClientFactory;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.virtualThreadExecutor = virtualThreadExecutor;
    }

    public S5ChallengeResult challenge(List<ConflictPairResult> s4Relations, ReviewContext ctx) {
        if (s4Relations == null || s4Relations.isEmpty()) {
            return new S5ChallengeResult(List.of(), 0, 0, List.of());
        }

        List<ConflictPairResult> finalRelations = new ArrayList<>(s4Relations.size());
        List<String> degradeNotes = new ArrayList<>();
        int challengedCount = 0;
        int unresolvedCount = 0;

        for (ConflictPairResult pair : s4Relations) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            if (pair.verdict() == null || pair.verdict().relation() != ConflictRelation.CONTRADICT) {
                finalRelations.add(pair);
                continue;
            }
            challengedCount++;

            if (ctx.budget() != null && ctx.budget().isHardLimitReached()) {
                unresolvedCount++;
                String note = "实体 " + pair.entityId() + " 质询触发 Hard Limit 预算上限，已标记为 UNRESOLVED 交由人工拍板";
                degradeNotes.add(note);
                finalRelations.add(pair.withResolution(
                        ResolutionStatus.UNRESOLVED,
                        new DebateRecord("预算已达上限，跳过举证回应", "预算已达上限，跳过举证回应", note, "请架构师结合双方原始意见权衡拍板")));
                continue;
            }

            ConflictPairResult resolved = executeSingleRoundChallenge(pair, ctx, degradeNotes);
            if (resolved == null) {
                break;
            }
            if (resolved.resolutionStatus() == ResolutionStatus.UNRESOLVED) {
                unresolvedCount++;
            }
            finalRelations.add(resolved);
        }

        return new S5ChallengeResult(
                List.copyOf(finalRelations),
                challengedCount,
                unresolvedCount,
                List.copyOf(degradeNotes));
    }

    private ConflictPairResult executeSingleRoundChallenge(
            ConflictPairResult pair,
            ReviewContext ctx,
            List<String> degradeNotes) {
        ReviewFinding a = pair.findingA();
        ReviewFinding b = pair.findingB();

        long timeoutSec = Math.max(10L, Math.min(60L, properties.getBudget().getRoleTimeoutSeconds()));
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec);
        Future<String> rebuttalAFuture = virtualThreadExecutor.submit(
                () -> requestRebuttal(a, b, pair.entityId(), ctx));
        Future<String> rebuttalBFuture = virtualThreadExecutor.submit(
                () -> requestRebuttal(b, a, pair.entityId(), ctx));

        String responseA;
        String responseB;
        try {
            responseA = awaitRebuttal(rebuttalAFuture, a.role(), deadlineNanos, degradeNotes);
            responseB = awaitRebuttal(rebuttalBFuture, b.role(), deadlineNanos, degradeNotes);
        } catch (InterruptedException ex) {
            rebuttalAFuture.cancel(true);
            rebuttalBFuture.cancel(true);
            Thread.currentThread().interrupt();
            return null;
        }

        if (Thread.currentThread().isInterrupted()) {
            return null;
        }

        ArbitrationVerdict arbitration = arbitrate(pair, responseA, responseB, ctx);
        DebateRecord debate = new DebateRecord(
                responseA,
                responseB,
                arbitration.summary(),
                arbitration.recommendedAction());
        return pair.withResolution(arbitration.status(), debate);
    }

    private String requestRebuttal(
            ReviewFinding self,
            ReviewFinding opponent,
            String entityId,
            ReviewContext ctx) {
        Optional<ChatModel> modelOpt = llmClientFactory.createChatModel(
                toRoleConfigKey(self.role()), ctx.taskId(), STAGE_S5_CHALLENGE, ctx.budget());
        if (modelOpt.isEmpty()) {
            return "未配置模型 Key，保留原始观点：" + truncate(self.claim(), 120);
        }
        String prompt = buildStatelessChallengePrompt(entityId, self, opponent);
        return modelOpt.get().chat(prompt);
    }

    private String awaitRebuttal(
            Future<String> future,
            ReviewRole role,
            long deadlineNanos,
            List<String> degradeNotes) throws InterruptedException {
        try {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L && !future.isDone()) {
                throw new TimeoutException("质询回应超出统一截止时间");
            }
            String resp = future.get(Math.max(1L, remainingNanos), TimeUnit.NANOSECONDS);
            return (resp == null || resp.isBlank()) ? "角色未返回具体回应" : truncate(resp.trim(), 500);
        } catch (InterruptedException ex) {
            future.cancel(true);
            throw ex;
        } catch (Exception ex) {
            future.cancel(true);
            String note = "S5 质询角色 " + role.name() + " 回应失败: " + ex.getMessage();
            log.warn(note);
            degradeNotes.add(note);
            return "质询回应超时或调用失败，维持原判";
        }
    }

    private ArbitrationVerdict arbitrate(
            ConflictPairResult pair,
            String responseA,
            String responseB,
            ReviewContext ctx) {
        Optional<ChatModel> judgeOpt = llmClientFactory.createChatModel(
                JUDGE_ROLE, ctx.taskId(), STAGE_S5_CHALLENGE, ctx.budget());
        if (judgeOpt.isEmpty()) {
            return new ArbitrationVerdict(
                    ResolutionStatus.UNRESOLVED,
                    "未配置仲裁模型 Key，无法执行自动裁决",
                    "请由技术负责人结合双方论据人工拍板");
        }
        try {
            String prompt = buildArbitrationPrompt(pair, responseA, responseB);
            String raw = judgeOpt.get().chat(prompt);
            ArbitrationVerdict parsed = parseArbitrationJson(raw);
            if (parsed != null) {
                return parsed;
            }
        } catch (Exception ex) {
            log.warn("S5 仲裁调用失败（entityId={}）: {}", pair.entityId(), ex.getMessage());
        }
        return new ArbitrationVerdict(
                ResolutionStatus.UNRESOLVED,
                "仲裁输出解析失败，保留双方争论交由人类架构师决策",
                "建议围绕业务一致性与性能 SLA 指标召开专项评审拍板");
    }

    private String buildStatelessChallengePrompt(
            String entityId,
            ReviewFinding self,
            ReviewFinding opponent) {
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
                self.role().name(),
                entityId,
                truncate(self.claim(), 150),
                truncate(self.rationale(), 200),
                extractQuote(self),
                opponent.role().name(),
                truncate(opponent.claim(), 150),
                truncate(opponent.rationale(), 200),
                extractQuote(opponent));
    }

    private String buildArbitrationPrompt(
            ConflictPairResult pair,
            String responseA,
            String responseB) {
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
                pair.findingA().role().name(), truncate(pair.findingA().claim(), 150),
                truncate(responseA, 260),
                pair.findingB().role().name(), truncate(pair.findingB().claim(), 150),
                truncate(responseB, 260));
    }

    ArbitrationVerdict parseArbitrationJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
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
            RawArbitrationDto dto = objectMapper.readValue(trimmed.substring(start, end + 1), RawArbitrationDto.class);
            if (dto == null || dto.resolutionStatus() == null) {
                return null;
            }
            ResolutionStatus status = ResolutionStatus.valueOf(dto.resolutionStatus().trim().toUpperCase(Locale.ROOT));
            String summary = (dto.arbitrationSummary() == null || dto.arbitrationSummary().isBlank())
                    ? "已完成单轮裁决"
                    : dto.arbitrationSummary().trim();
            String action = (dto.recommendedAction() == null || dto.recommendedAction().isBlank())
                    ? "请按裁决结论修订技术方案"
                    : dto.recommendedAction().trim();
            return new ArbitrationVerdict(status, summary, action);
        } catch (Exception ex) {
            return null;
        }
    }

    private String extractQuote(ReviewFinding finding) {
        if (finding.evidence() == null || finding.evidence().quote() == null || finding.evidence().quote().isBlank()) {
            return "无直接原文引用";
        }
        return truncate(finding.evidence().quote(), 120);
    }

    private String truncate(String text, int maxLen) {
        if (text == null || text.isBlank()) {
            return "无";
        }
        String trimmed = text.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen) + "...";
    }

    private String toRoleConfigKey(ReviewRole role) {
        return switch (role) {
            case ARCH -> "arch";
            case SECURITY -> "security";
            case PERF -> "perf";
            case TEST -> "test";
        };
    }

    record ArbitrationVerdict(ResolutionStatus status, String summary, String recommendedAction) {
    }

    private record RawArbitrationDto(String resolutionStatus, String arbitrationSummary, String recommendedAction) {
    }
}
