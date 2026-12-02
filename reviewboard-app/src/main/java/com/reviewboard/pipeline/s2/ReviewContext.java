package com.reviewboard.pipeline.s2;

import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;

import java.nio.file.Path;
import java.util.List;

/**
 * S2/S3 评审上下文：隔离承载运行模式、只读代码仓根目录、任务级内存索引、标准实体词表及预算控制器。
 */
public record ReviewContext(
        Long taskId,
        RunMode runMode,
        Path repoRoot,
        TaskHybridSearchIndex searchIndex,
        List<CanonicalEntity> canonicalEntities,
        SoftHardTokenBudget budget
) {
}
