package com.reviewboard.tool;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.pipeline.s2.ReviewContext;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 构建期工具权限隔离工厂：按 RunMode 与角色静态装配只读工具实例。
 */
@Component
public class RoleToolFactory {

    public List<Object> buildToolsForRole(ReviewRole role, ReviewContext ctx) {
        List<Object> tools = new ArrayList<>();
        tools.add(new DocSearchTool(ctx.searchIndex(), ctx.searchIndex().getOrderedChunks()));

        boolean repoAvailable = ctx.runMode() == RunMode.DOC_WITH_REPO
                && ctx.repoRoot() != null
                && Files.isDirectory(ctx.repoRoot());
        if (!repoAvailable) {
            return List.copyOf(tools);
        }

        RepoPathSandbox sandbox = new RepoPathSandbox(ctx.repoRoot());
        switch (role) {
            case ARCH -> tools.add(new PackageStructureTool(sandbox));
            case SECURITY -> {
                tools.add(new CodeGrepTool(sandbox));
                tools.add(new PomDepTool(sandbox));
            }
            case PERF -> tools.add(new MyBatisSqlTool(sandbox));
            case TEST -> tools.add(new TestScanTool(sandbox));
        }
        return List.copyOf(tools);
    }
}
