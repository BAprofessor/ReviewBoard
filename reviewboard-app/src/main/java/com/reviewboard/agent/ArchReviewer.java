package com.reviewboard.agent;

import dev.langchain4j.service.UserMessage;

/**
 * 架构评审官智能体接口。
 */
public interface ArchReviewer {
    String review(@UserMessage String prompt);
}
