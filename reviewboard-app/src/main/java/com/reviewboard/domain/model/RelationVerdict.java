package com.reviewboard.domain.model;

import com.reviewboard.domain.enums.ConflictRelation;

/**
 * 冲突关系判定输出结构。
 */
public record RelationVerdict(
        ConflictRelation relation,
        String reason,
        double confidence
) {
}
