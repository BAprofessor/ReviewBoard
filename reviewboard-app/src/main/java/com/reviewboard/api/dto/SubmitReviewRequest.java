package com.reviewboard.api.dto;

import com.reviewboard.domain.enums.RunMode;
import jakarta.validation.constraints.NotBlank;

/**
 * 提交文档评审任务请求。
 */
public record SubmitReviewRequest(
        @NotBlank(message = "docName 不能为空") String docName,
        @NotBlank(message = "content 不能为空") String content,
        RunMode runMode,
        String repoPath,
        boolean force
) {
}
