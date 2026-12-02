package com.reviewboard.api.dto;

/**
 * 文档结构化分块详情响应。
 */
public record DocChunkResponse(
        Long chunkId,
        int seq,
        String headingPath,
        String content,
        int charStart,
        int charEnd,
        boolean hasEmbedding
) {
}
