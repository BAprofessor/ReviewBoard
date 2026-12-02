package com.reviewboard.pipeline.s1;

/**
 * S1 阶段产出的文档结构化分块。
 */
public record DocumentChunk(
        Long id,
        int seq,
        String headingPath,
        String content,
        int charStart,
        int charEnd
) {

    public DocumentChunk withId(Long newId) {
        return new DocumentChunk(newId, seq, headingPath, content, charStart, charEnd);
    }
}
