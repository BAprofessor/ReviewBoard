package com.reviewboard.domain.enums;

/**
 * 评审任务整体状态。
 */
public enum TaskStatus {
    PENDING,
    RUNNING,
    DEGRADED_DONE,
    DONE,
    CANCELLED,
    FAILED
}
