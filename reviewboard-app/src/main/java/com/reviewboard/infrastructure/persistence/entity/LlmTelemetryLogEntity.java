package com.reviewboard.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * LLM 与工具调用可观测埋点表实体（llm_telemetry_log）。
 */
@Data
@TableName("llm_telemetry_log")
public class LlmTelemetryLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private String role;

    private String stage;

    private String modelName;

    private Integer promptTokens;

    private Integer outputTokens;

    private Integer toolCallsCount;

    private Integer latencyMs;

    private String status;

    private LocalDateTime createdAt;
}
