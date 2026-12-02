package com.reviewboard.tool;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.infrastructure.budget.SoftHardTokenBudget;
import com.reviewboard.pipeline.s1.DocumentChunk;
import com.reviewboard.pipeline.s1.TaskHybridSearchIndex;
import com.reviewboard.pipeline.s2.ReviewContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RoleToolFactoryTest {

    private final RoleToolFactory factory = new RoleToolFactory();

    @TempDir
    Path tempRepo;

    @Test
    void shouldOnlyBindDocSearchToolInDocOnlyMode() {
        ReviewContext ctx = buildContext(RunMode.DOC_ONLY, tempRepo);

        for (ReviewRole role : ReviewRole.values()) {
            List<Object> tools = factory.buildToolsForRole(role, ctx);
            assertThat(tools).hasSize(1);
            assertThat(tools.get(0)).isInstanceOf(DocSearchTool.class);
        }
    }

    @Test
    void shouldIsolateReadonlyRepoToolsPerRoleInDocWithRepoMode() {
        ReviewContext ctx = buildContext(RunMode.DOC_WITH_REPO, tempRepo);

        assertThat(factory.buildToolsForRole(ReviewRole.ARCH, ctx))
                .extracting(Object::getClass)
                .containsExactly(DocSearchTool.class, PackageStructureTool.class);
        assertThat(factory.buildToolsForRole(ReviewRole.SECURITY, ctx))
                .extracting(Object::getClass)
                .containsExactly(DocSearchTool.class, CodeGrepTool.class, PomDepTool.class);
        assertThat(factory.buildToolsForRole(ReviewRole.PERF, ctx))
                .extracting(Object::getClass)
                .containsExactly(DocSearchTool.class, MyBatisSqlTool.class);
        assertThat(factory.buildToolsForRole(ReviewRole.TEST, ctx))
                .extracting(Object::getClass)
                .containsExactly(DocSearchTool.class, TestScanTool.class);
    }

    private ReviewContext buildContext(RunMode mode, Path repoRoot) {
        TaskHybridSearchIndex index = TaskHybridSearchIndex.build(
                List.of(new DocumentChunk(1L, 1, "1. 概览", "示例文档内容", 0, 6)),
                null);
        return new ReviewContext(1L, mode, repoRoot, index, List.of(), new SoftHardTokenBudget(45_000, 60_000));
    }
}
