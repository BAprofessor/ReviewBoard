package com.reviewboard.api.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 批量删除历史评审任务请求。
 */
public record BatchDeleteTasksRequest(
        @NotEmpty(message = "taskIds 不能为空")
        @Size(max = 100, message = "单次最多删除 100 条任务")
        List<Long> taskIds
) {
}
