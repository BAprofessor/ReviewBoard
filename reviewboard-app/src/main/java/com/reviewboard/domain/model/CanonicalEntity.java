package com.reviewboard.domain.model;

import java.util.List;

/**
 * S1 抽取的标准实体词表锚点。
 */
public record CanonicalEntity(
        String entityId,
        String name,
        List<String> aliases
) {
}
