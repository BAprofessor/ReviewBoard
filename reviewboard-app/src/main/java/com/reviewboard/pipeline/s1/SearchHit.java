package com.reviewboard.pipeline.s1;

/**
 * 内存混合检索命中项。
 */
public record SearchHit(
        DocumentChunk chunk,
        double score,
        boolean vectorUsed
) {
}
