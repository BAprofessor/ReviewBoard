package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.nio.file.Path;
import java.util.List;

/**
 * 架构师专用只读仓库工具：浏览包结构与核心类文件头，核查模块边界与依赖方向。
 */
public class PackageStructureTool {

    private final RepoPathSandbox sandbox;

    public PackageStructureTool(RepoPathSandbox sandbox) {
        this.sandbox = sandbox;
    }

    @Tool("列出关联代码仓库的目录与文件结构（跳过编译产物与隐藏目录）")
    public String listPackageStructure(@P("最大目录深度，默认4，最多8") Integer maxDepth) {
        int depth = maxDepth == null ? 4 : Math.max(1, Math.min(maxDepth, 8));
        List<Path> files = sandbox.walkFiles(depth, 150);
        if (files.isEmpty()) {
            return "代码仓库为空或无可读文件。";
        }
        StringBuilder sb = new StringBuilder();
        for (Path file : files) {
            sb.append(sandbox.toRelativeUnixPath(file)).append('\n');
        }
        return sb.toString();
    }

    @Tool("只读读取指定文件前 N 行内容（用于确认类声明、包名与依赖注入关系）")
    public String readFileHeader(
            @P("相对文件路径") String relativePath,
            @P("读取行数，默认80，最多150") Integer maxLines) {
        int limit = maxLines == null ? 80 : Math.max(1, Math.min(maxLines, 150));
        try {
            String content = sandbox.readTextFile(relativePath);
            String[] lines = content.split("\\R", -1);
            int end = Math.min(lines.length, limit);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < end; i++) {
                sb.append(i + 1).append(": ").append(lines[i]).append('\n');
            }
            return sb.toString();
        } catch (RuntimeException ex) {
            return "读取失败: " + ex.getMessage();
        }
    }
}
