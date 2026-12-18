package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class PackageStructureTool {

    private final RepoPathSandbox sandbox;

    @Tool("列出关联代码仓库的目录与文件结构（跳过编译产物与隐藏目录）")
    public String listPackageStructure(@P("最大目录深度，默认4，最多8") Integer maxDepth) {
        var files = sandbox.walkFiles(maxDepth == null ? 4 : Math.max(1, Math.min(maxDepth, 8)), 150);
        if (files.isEmpty()) return "代码仓库为空或无可读文件。";
        StringBuilder sb = new StringBuilder();
        files.forEach(f -> sb.append(sandbox.toRelativeUnixPath(f)).append('\n'));
        return sb.toString();
    }

    @Tool("只读读取指定文件前 N 行内容（用于确认类声明、包名与依赖注入关系）")
    public String readFileHeader(@P("相对文件路径") String relativePath, @P("读取行数，默认80，最多150") Integer maxLines) {
        int limit = maxLines == null ? 80 : Math.max(1, Math.min(maxLines, 150));
        return sandbox.readLineRange(relativePath, 1, limit);
    }
}
