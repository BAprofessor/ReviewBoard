package com.reviewboard.agent;

import dev.langchain4j.service.UserMessage;

/**
 * 测试负责人智能体接口。
 */
public interface TestOwner {
    String review(@UserMessage String prompt);
}
