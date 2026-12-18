package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;

import java.nio.file.Path;
import java.util.*;

@RequiredArgsConstructor
public class TestScanTool {

    private final RepoPathSandbox sandbox;

    @Tool("只读扫描代码仓库的 src/test 测试类与 src/main 核心类对比情况，评估测试覆盖缺口")
    public String scanTestCoverage(@P("可选类名或模块关键字过滤，可为空") String keyword) {
        String filter = (keyword == null || keyword.isBlank()) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        var files = sandbox.walkFiles(12, 500, p -> p.getFileName() != null && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".java"));
        Set<String> mainClasses = new LinkedHashSet<>(), testClasses = new LinkedHashSet<>();
        for (Path file : files) {
            String rel = sandbox.toRelativeUnixPath(file);
            if (filter != null && !rel.toLowerCase(Locale.ROOT).contains(filter)) continue;
            if (rel.startsWith("src/test/") || rel.contains("/src/test/")) testClasses.add(rel);
            else if (rel.startsWith("src/main/") || rel.contains("/src/main/")) mainClasses.add(rel);
        }
        StringBuilder sb = new StringBuilder("主源码类数量=").append(mainClasses.size())
                .append(", 测试类数量=").append(testClasses.size()).append("\n测试类列表：\n");
        testClasses.stream().limit(50).forEach(t -> sb.append("  - ").append(t).append('\n'));
        sb.append("待重点关注测试覆盖的主源码类（前30个）：\n");
        mainClasses.stream().limit(30).forEach(m -> sb.append("  - ").append(m).append('\n'));
        return sb.toString();
    }
}
