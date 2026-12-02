package com.reviewboard.api.dto;

import java.util.List;

/**
 * 批量删除历史评审任务响应。
 */
public record BatchDeleteTasksResponse(
        int deletedCount,
        List<Long> deletedIds
) {
}
