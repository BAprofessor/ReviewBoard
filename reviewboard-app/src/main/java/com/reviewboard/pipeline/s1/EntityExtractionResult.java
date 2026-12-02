package com.reviewboard.pipeline.s1;

import com.reviewboard.domain.model.CanonicalEntity;

import java.util.List;

/**
 * 标准实体词表抽取结果（含降级标记与说明）。
 */
public record EntityExtractionResult(
        List<CanonicalEntity> entities,
        boolean degraded,
        String degradeNote
) {
}
