package com.reviewboard.domain.enums;

/**
 * 同实体桶内跨角色评审发现的三态关系。
 */
public enum ConflictRelation {
    DUPLICATE,
    COMPLEMENT,
    CONTRADICT
}
