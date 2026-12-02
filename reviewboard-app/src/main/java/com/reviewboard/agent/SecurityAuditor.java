package com.reviewboard.agent;

import dev.langchain4j.service.UserMessage;

/**
 * 安全审计官智能体接口。
 */
public interface SecurityAuditor {
    String review(@UserMessage String prompt);
}
