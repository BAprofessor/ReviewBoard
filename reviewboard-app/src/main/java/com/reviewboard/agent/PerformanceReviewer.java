package com.reviewboard.agent;

import dev.langchain4j.service.UserMessage;

/**
 * 性能评审官智能体接口。
 */
public interface PerformanceReviewer {
    String review(@UserMessage String prompt);
}
