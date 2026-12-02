package com.reviewboard.pipeline.s1;

import com.reviewboard.domain.model.CanonicalEntity;

import java.util.List;

/**
 * S1 阶段完整执行结果。
 */
public record S1ParseResult(
        Long taskId,
        List<DocumentChunk> chunks,
        List<CanonicalEntity> entities,
        TaskHybridSearchIndex searchIndex,
        boolean vectorEnabled,
        boolean entityDegraded,
        List<String> degradeNotes
) {
}
