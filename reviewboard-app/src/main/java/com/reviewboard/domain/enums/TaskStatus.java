package com.reviewboard.domain.enums;

public enum TaskStatus {
    PENDING, RUNNING, DEGRADED_DONE, DONE, CANCELLED, FAILED;

    public static boolean isTerminal(String status) {
        return DONE.name().equals(status) || DEGRADED_DONE.name().equals(status)
                || CANCELLED.name().equals(status) || FAILED.name().equals(status);
    }

    public static boolean isActive(String status) {
        return RUNNING.name().equals(status) || PENDING.name().equals(status);
    }
}
