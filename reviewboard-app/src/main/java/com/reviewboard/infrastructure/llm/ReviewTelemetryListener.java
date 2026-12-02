package com.reviewboard.infrastructure.llm;

import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.persistence.entity.LlmTelemetryLogEntity;
import com.reviewboard.infrastructure.persistence.mapper.LlmTelemetryLogMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.output.TokenUsage;
import lombok.extern.slf4j.Slf4j;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

/**
 * 任务级隔离的 LangChain4j 监听器：实时统计 Token 消耗并落库 llm_telemetry_log。
 */
@Slf4j
public class ReviewTelemetryListener implements ChatModelListener {

    private static final String START_NANOS_KEY = "rb.startNanos";

    private final Long taskId;
    private final String role;
    private final String stage;
    private final String configuredModelName;
    private final SoftHardTokenBudget budget;
    private final LlmTelemetryLogMapper telemetryLogMapper;

    public ReviewTelemetryListener(
            Long taskId,
            String role,
            String stage,
            String configuredModelName,
            SoftHardTokenBudget budget,
            LlmTelemetryLogMapper telemetryLogMapper) {
        this.taskId = taskId;
        this.role = role;
        this.stage = stage;
        this.configuredModelName = configuredModelName;
        this.budget = budget;
        this.telemetryLogMapper = telemetryLogMapper;
    }

    @Override
    public void onRequest(ChatModelRequestContext requestContext) {
        requestContext.attributes().put(START_NANOS_KEY, System.nanoTime());
    }

    @Override
    public void onResponse(ChatModelResponseContext responseContext) {
        int latencyMs = computeLatencyMs(responseContext.attributes().get(START_NANOS_KEY));
        var response = responseContext.chatResponse();

        int promptTokens = 0;
        int outputTokens = 0;
        int totalTokens = 0;
        if (response != null && response.tokenUsage() != null) {
            TokenUsage usage = response.tokenUsage();
            promptTokens = usage.inputTokenCount() != null ? usage.inputTokenCount() : 0;
            outputTokens = usage.outputTokenCount() != null ? usage.outputTokenCount() : 0;
            totalTokens = usage.totalTokenCount() != null
                    ? usage.totalTokenCount()
                    : (promptTokens + outputTokens);
        }

        if (budget != null && totalTokens > 0) {
            budget.recordUsage(totalTokens);
        }

        int toolCallsCount = 0;
        if (response != null && response.aiMessage() != null) {
            AiMessage aiMessage = response.aiMessage();
            if (aiMessage.hasToolExecutionRequests() && aiMessage.toolExecutionRequests() != null) {
                toolCallsCount = aiMessage.toolExecutionRequests().size();
            }
        }

        String modelName = (response != null && response.modelName() != null && !response.modelName().isBlank())
                ? response.modelName()
                : configuredModelName;

        saveTelemetry(modelName, promptTokens, outputTokens, toolCallsCount, latencyMs, "SUCCESS");
    }

    @Override
    public void onError(ChatModelErrorContext errorContext) {
        int latencyMs = computeLatencyMs(errorContext.attributes().get(START_NANOS_KEY));
        String status = isTimeoutError(errorContext.error()) ? "TIMEOUT" : "ERROR";
        saveTelemetry(configuredModelName, 0, 0, 0, latencyMs, status);
    }

    private void saveTelemetry(
            String modelName,
            int promptTokens,
            int outputTokens,
            int toolCallsCount,
            int latencyMs,
            String status) {
        if (telemetryLogMapper == null || taskId == null) {
            return;
        }
        try {
            LlmTelemetryLogEntity entity = new LlmTelemetryLogEntity();
            entity.setTaskId(taskId);
            entity.setRole(role);
            entity.setStage(stage);
            String safeModelName = modelName != null ? modelName : "unknown";
            if (safeModelName.length() > 50) {
                safeModelName = safeModelName.substring(0, 50);
            }
            entity.setModelName(safeModelName);
            entity.setPromptTokens(promptTokens);
            entity.setOutputTokens(outputTokens);
            entity.setToolCallsCount(toolCallsCount);
            entity.setLatencyMs(latencyMs);
            entity.setStatus(status);
            telemetryLogMapper.insert(entity);
        } catch (Exception ex) {
            log.warn("写入 llm_telemetry_log 失败，taskId={}, stage={}, role={}: {}",
                    taskId, stage, role, ex.getMessage());
        }
    }

    private int computeLatencyMs(Object startObj) {
        if (!(startObj instanceof Long startNanos)) {
            return 0;
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        return (int) Math.max(0L, Math.min(elapsedMs, Integer.MAX_VALUE));
    }

    private boolean isTimeoutError(Throwable error) {
        Throwable cursor = error;
        int depth = 0;
        while (cursor != null && depth < 8) {
            if (cursor instanceof TimeoutException
                    || cursor instanceof SocketTimeoutException
                    || cursor instanceof HttpTimeoutException) {
                return true;
            }
            String msg = cursor.getMessage();
            if (msg != null && msg.toLowerCase(Locale.ROOT).contains("timeout")) {
                return true;
            }
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }
}
