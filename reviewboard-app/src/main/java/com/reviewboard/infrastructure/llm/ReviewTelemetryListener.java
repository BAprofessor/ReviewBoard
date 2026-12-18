package com.reviewboard.infrastructure.llm;

import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.infrastructure.persistence.entity.LlmTelemetryLogEntity;
import com.reviewboard.infrastructure.persistence.mapper.LlmTelemetryLogMapper;
import com.reviewboard.infrastructure.util.ReviewUtils;
import dev.langchain4j.model.chat.listener.*;
import dev.langchain4j.model.output.TokenUsage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

@Slf4j
@RequiredArgsConstructor
public class ReviewTelemetryListener implements ChatModelListener {

    private static final String START_NANOS_KEY = "rb.startNanos";

    private final Long taskId;
    private final String role;
    private final String stage;
    private final String configuredModelName;
    private final SoftHardTokenBudget budget;
    private final LlmTelemetryLogMapper telemetryLogMapper;

    @Override
    public void onRequest(ChatModelRequestContext requestContext) {
        requestContext.attributes().put(START_NANOS_KEY, System.nanoTime());
    }

    @Override
    public void onResponse(ChatModelResponseContext ctx) {
        int latencyMs = computeLatencyMs(ctx.attributes().get(START_NANOS_KEY));
        var resp = ctx.chatResponse();

        int prompt = 0, output = 0, total = 0;
        if (resp != null && resp.tokenUsage() != null) {
            TokenUsage u = resp.tokenUsage();
            prompt = u.inputTokenCount() != null ? u.inputTokenCount() : 0;
            output = u.outputTokenCount() != null ? u.outputTokenCount() : 0;
            total = u.totalTokenCount() != null ? u.totalTokenCount() : (prompt + output);
        }
        if (budget != null && total > 0) budget.recordUsage(total);

        int tools = (resp != null && resp.aiMessage() != null && resp.aiMessage().hasToolExecutionRequests()
                && resp.aiMessage().toolExecutionRequests() != null) ? resp.aiMessage().toolExecutionRequests().size() : 0;
        String model = (resp != null && resp.modelName() != null && !resp.modelName().isBlank())
                ? resp.modelName() : configuredModelName;
        saveTelemetry(model, prompt, output, tools, latencyMs, "SUCCESS");
    }

    @Override
    public void onError(ChatModelErrorContext ctx) {
        int latencyMs = computeLatencyMs(ctx.attributes().get(START_NANOS_KEY));
        saveTelemetry(configuredModelName, 0, 0, 0, latencyMs, isTimeoutError(ctx.error()) ? "TIMEOUT" : "ERROR");
    }

    private void saveTelemetry(String modelName, int prompt, int output, int tools, int latencyMs, String status) {
        if (telemetryLogMapper == null || taskId == null) return;
        try {
            LlmTelemetryLogEntity e = new LlmTelemetryLogEntity();
            e.setTaskId(taskId);
            e.setRole(role);
            e.setStage(stage);
            e.setModelName(ReviewUtils.truncate(modelName != null ? modelName : "unknown", 50));
            e.setPromptTokens(prompt);
            e.setOutputTokens(output);
            e.setToolCallsCount(tools);
            e.setLatencyMs(latencyMs);
            e.setStatus(status);
            telemetryLogMapper.insert(e);
        } catch (Exception ex) {
            log.warn("写入 llm_telemetry_log 失败，taskId={}, stage={}, role={}: {}", taskId, stage, role, ex.getMessage());
        }
    }

    private int computeLatencyMs(Object startObj) {
        if (!(startObj instanceof Long startNanos)) return 0;
        return (int) Math.max(0L, Math.min((System.nanoTime() - startNanos) / 1_000_000L, Integer.MAX_VALUE));
    }

    private boolean isTimeoutError(Throwable error) {
        for (Throwable cur = error; cur != null; cur = cur.getCause()) {
            if (cur instanceof TimeoutException || cur instanceof SocketTimeoutException || cur instanceof HttpTimeoutException) return true;
            if (cur.getMessage() != null && cur.getMessage().toLowerCase(Locale.ROOT).contains("timeout")) return true;
        }
        return false;
    }
}
