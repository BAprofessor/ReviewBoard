package com.reviewboard.pipeline.s2;

import com.reviewboard.agent.ArchReviewer;
import com.reviewboard.agent.PerformanceReviewer;
import com.reviewboard.agent.ReviewFindingParser;
import com.reviewboard.agent.RolePromptBuilder;
import com.reviewboard.agent.SecurityAuditor;
import com.reviewboard.agent.TestOwner;
import com.reviewboard.config.ReviewBoardProperties;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.infrastructure.llm.LlmClientFactory;
import com.reviewboard.tool.RoleToolFactory;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * S2 阶段编排服务：基于 Java 21 虚拟线程并行调度四角色独立取证评审，
 * 支持单角色工具轮次限制、超时隔离及 Hard Limit 预算熔断。
 */
@Slf4j
@Service
public class S2ParallelReviewService {

    private static final String STAGE_S2_REVIEW = "S2_REVIEW";

    private final LlmClientFactory llmClientFactory;
    private final RoleToolFactory roleToolFactory;
    private final RolePromptBuilder rolePromptBuilder;
    private final ReviewFindingParser findingParser;
    private final ReviewBoardProperties properties;
    private final ExecutorService virtualThreadExecutor;

    public S2ParallelReviewService(
            LlmClientFactory llmClientFactory,
            RoleToolFactory roleToolFactory,
            RolePromptBuilder rolePromptBuilder,
            ReviewFindingParser findingParser,
            ReviewBoardProperties properties,
            @Qualifier("reviewVirtualThreadExecutor") ExecutorService virtualThreadExecutor) {
        this.llmClientFactory = llmClientFactory;
        this.roleToolFactory = roleToolFactory;
        this.rolePromptBuilder = rolePromptBuilder;
        this.findingParser = findingParser;
        this.properties = properties;
        this.virtualThreadExecutor = virtualThreadExecutor;
    }

    public S2ReviewResult execute(ReviewContext ctx) {
        return execute(ctx, null);
    }

    public S2ReviewResult execute(ReviewContext ctx, Consumer<RoleProgressUpdate> progressCallback) {
        Set<String> allowedEntityIds = ctx.canonicalEntities() == null
                ? Set.of()
                : ctx.canonicalEntities().stream()
                        .map(CanonicalEntity::entityId)
                        .collect(Collectors.toSet());

        Map<ReviewRole, Future<RoleReviewOutcome>> futures = new EnumMap<>(ReviewRole.class);
        for (ReviewRole role : ReviewRole.values()) {
            futures.put(role, virtualThreadExecutor.submit(
                    () -> runSingleRole(role, ctx, allowedEntityIds, progressCallback)));
        }

        long timeoutSeconds = Math.max(10L, properties.getBudget().getRoleTimeoutSeconds());
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        List<ReviewFinding> allFindings = new ArrayList<>();
        List<RoleReviewOutcome> outcomes = new ArrayList<>();
        List<String> degradeNotes = new ArrayList<>();

        for (ReviewRole role : ReviewRole.values()) {
            Future<RoleReviewOutcome> future = futures.get(role);
            RoleReviewOutcome outcome;
            try {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L && !future.isDone()) {
                    throw new TimeoutException("角色评审超出统一截止时间");
                }
                outcome = future.get(Math.max(1L, remainingNanos), TimeUnit.NANOSECONDS);
            } catch (TimeoutException ex) {
                future.cancel(true);
                String note = role.name() + " 评审超时（>" + timeoutSeconds + "s），已降级跳过该角色";
                log.warn(note);
                outcome = new RoleReviewOutcome(role, List.of(), false, false, note);
                notifyProgress(progressCallback, role, "DEGRADED", 0, note);
            } catch (InterruptedException ex) {
                futures.values().forEach(f -> f.cancel(true));
                Thread.currentThread().interrupt();
                String note = role.name() + " 评审被中断";
                outcome = new RoleReviewOutcome(role, List.of(), false, false, note);
                notifyProgress(progressCallback, role, "DEGRADED", 0, note);
                outcomes.add(outcome);
                degradeNotes.add(note);
                break;
            } catch (ExecutionException ex) {
                String msg = ex.getCause() != null ? ex.getCause().getMessage() : ex.getMessage();
                String note = role.name() + " 评审执行失败: " + msg;
                log.warn(note);
                outcome = new RoleReviewOutcome(role, List.of(), false, false, note);
                notifyProgress(progressCallback, role, "DEGRADED", 0, note);
            }

            outcomes.add(outcome);
            allFindings.addAll(outcome.findings());
            if (!outcome.succeeded() && outcome.note() != null) {
                degradeNotes.add(outcome.note());
            }
        }

        return new S2ReviewResult(
                List.copyOf(allFindings),
                List.copyOf(outcomes),
                List.copyOf(degradeNotes));
    }

    private RoleReviewOutcome runSingleRole(
            ReviewRole role,
            ReviewContext ctx,
            Set<String> allowedEntityIds,
            Consumer<RoleProgressUpdate> progressCallback) {
        notifyProgress(progressCallback, role, "RUNNING", 0, "正在并行取证评审...");
        if (ctx.budget() != null && ctx.budget().isHardLimitReached()) {
            String note = role.name() + " 触发 Hard Limit 预算上限，已熔断跳过";
            notifyProgress(progressCallback, role, "SKIPPED_BUDGET", 0, note);
            return new RoleReviewOutcome(role, List.of(), false, true, note);
        }

        String roleKey = toRoleConfigKey(role);
        Optional<ChatModel> chatModelOpt = llmClientFactory.createChatModel(
                roleKey, ctx.taskId(), STAGE_S2_REVIEW, ctx.budget());
        if (chatModelOpt.isEmpty()) {
            String note = role.name() + " 未配置模型 API Key，跳过该角色评审";
            notifyProgress(progressCallback, role, "DEGRADED", 0, note);
            return new RoleReviewOutcome(role, List.of(), false, false, note);
        }

        ReviewBoardProperties.RoleModelConfig roleConfig = llmClientFactory.resolveRoleConfig(roleKey);
        int maxToolInvocations = Math.max(1, roleConfig.getMaxToolInvocations());
        List<Object> tools = roleToolFactory.buildToolsForRole(role, ctx);
        String systemPrompt = rolePromptBuilder.buildSystemPrompt(role, ctx, maxToolInvocations);
        String userPrompt = rolePromptBuilder.buildUserPrompt(role, ctx);

        String rawResponse = invokeRoleAgent(
                role, chatModelOpt.get(), tools, systemPrompt, userPrompt, maxToolInvocations);
        List<ReviewFinding> parsed = findingParser.parse(role, rawResponse, allowedEntityIds);
        if (parsed.isEmpty()) {
            String note = role.name() + " 未产出有效结构化评审发现";
            notifyProgress(progressCallback, role, "DEGRADED", 0, note);
            return new RoleReviewOutcome(role, List.of(), false, false, note);
        }
        notifyProgress(progressCallback, role, "DONE", parsed.size(), "取证完成，产出 " + parsed.size() + " 条发现");
        return new RoleReviewOutcome(role, parsed, true, false, null);
    }

    private void notifyProgress(
            Consumer<RoleProgressUpdate> callback,
            ReviewRole role,
            String status,
            int findingCount,
            String note) {
        if (callback == null) {
            return;
        }
        try {
            callback.accept(new RoleProgressUpdate(role, status, findingCount, note));
        } catch (Exception ex) {
            log.debug("忽略角色进度回调异常: {}", ex.getMessage());
        }
    }

    /**
     * 构建期静态绑定角色接口、只读工具集与受限工具调用轮次；
     * 若触发工具轮次上限，则自动补齐未应答的 tool_calls 并以无工具模式收口。
     */
    protected String invokeRoleAgent(
            ReviewRole role,
            ChatModel chatModel,
            List<Object> tools,
            String systemPrompt,
            String userPrompt,
            int maxToolInvocations) {
        int memoryCapacity = Math.max(24, maxToolInvocations * 4 + 4);
        ChatMemory chatMemory = MessageWindowChatMemory.withMaxMessages(memoryCapacity);
        try {
            return switch (role) {
                case ARCH -> buildAgent(ArchReviewer.class, chatModel, tools, systemPrompt, chatMemory, maxToolInvocations)
                        .review(userPrompt);
                case SECURITY -> buildAgent(SecurityAuditor.class, chatModel, tools, systemPrompt, chatMemory, maxToolInvocations)
                        .review(userPrompt);
                case PERF -> buildAgent(PerformanceReviewer.class, chatModel, tools, systemPrompt, chatMemory, maxToolInvocations)
                        .review(userPrompt);
                case TEST -> buildAgent(TestOwner.class, chatModel, tools, systemPrompt, chatMemory, maxToolInvocations)
                        .review(userPrompt);
            };
        } catch (RuntimeException ex) {
            if (isToolRoundTripLimitExceeded(ex)) {
                log.warn("{} 达到工具调用轮次上限（{} 轮），转为无工具模式强制收口", role.name(), maxToolInvocations);
                return finalizeWithoutTools(chatModel, chatMemory, systemPrompt);
            }
            throw ex;
        }
    }

    private <T> T buildAgent(
            Class<T> agentType,
            ChatModel chatModel,
            List<Object> tools,
            String systemPrompt,
            ChatMemory chatMemory,
            int maxToolInvocations) {
        return AiServices.builder(agentType)
                .chatModel(chatModel)
                .systemMessage(systemPrompt)
                .tools(tools)
                .chatMemory(chatMemory)
                .maxSequentialToolsInvocations(maxToolInvocations)
                .hallucinatedToolNameStrategy(request -> ToolExecutionResultMessage.from(
                        request,
                        "工具名称不存在: " + request.name() + "。请检查拼写并仅使用已注册工具（如 listDocOutline、searchDoc、readChunk）。"))
                .build();
    }

    private boolean isToolRoundTripLimitExceeded(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            String msg = cursor.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(Locale.ROOT);
                if (lower.contains("tool calling round trips")
                        || lower.contains("sequential tools invocations")
                        || lower.contains("maxtoolcallingroundtrips")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private String finalizeWithoutTools(ChatModel chatModel, ChatMemory chatMemory, String systemPrompt) {
        List<ChatMessage> messages = new ArrayList<>(chatMemory.messages());
        if (messages.isEmpty() || !(messages.get(0) instanceof SystemMessage)) {
            messages.add(0, SystemMessage.from(systemPrompt));
        }
        if (!messages.isEmpty() && messages.get(messages.size() - 1) instanceof AiMessage lastAi
                && lastAi.hasToolExecutionRequests()) {
            for (ToolExecutionRequest req : lastAi.toolExecutionRequests()) {
                messages.add(ToolExecutionResultMessage.from(
                        req,
                        "工具调用轮次已达上限，请停止调用工具并立即基于已读取证据输出最终 JSON 数组。"));
            }
        }
        messages.add(UserMessage.from(
                "工具调用次数已达上限，禁止继续调用工具。请立即基于上方已获取的真实原文/代码证据，严格按要求的 JSON 数组格式输出最终评审发现。"));
        ChatResponse response = chatModel.chat(ChatRequest.builder().messages(messages).build());
        return response != null && response.aiMessage() != null && response.aiMessage().text() != null
                ? response.aiMessage().text()
                : "";
    }

    static String toRoleConfigKey(ReviewRole role) {
        return switch (role) {
            case ARCH -> "arch";
            case SECURITY -> "security";
            case PERF -> "perf";
            case TEST -> "test";
        };
    }
}
