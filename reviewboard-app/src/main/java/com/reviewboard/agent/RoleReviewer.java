package com.reviewboard.agent;

import dev.langchain4j.service.UserMessage;

public interface RoleReviewer {

    String review(@UserMessage String userPrompt);
}
