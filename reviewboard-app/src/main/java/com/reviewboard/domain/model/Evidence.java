package com.reviewboard.domain.model;

/**
 * 评审发现关联的原文或代码取证引用。
 */
public record Evidence(
        Long chunkId,
        String filePath,
        String quote,
        Integer charStart,
        Integer charEnd,
        Double similarityScore
) {
}
