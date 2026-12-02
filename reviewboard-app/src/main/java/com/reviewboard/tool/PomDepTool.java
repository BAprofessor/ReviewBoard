package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 依赖清单只读扫描工具：提取 pom.xml 或 build.gradle 中的第三方依赖坐标。
 */
public class PomDepTool {

    private static final Pattern MVN_DEP_PATTERN = Pattern.compile(
            "<dependency>.*?<groupId>([^<]+)</groupId>.*?<artifactId>([^<]+)</artifactId>(?:.*?<version>([^<]+)</version>)?.*?</dependency>",
            Pattern.DOTALL);

    private final RepoPathSandbox sandbox;

    public PomDepTool(RepoPathSandbox sandbox) {
        this.sandbox = sandbox;
    }

    @Tool("只读扫描代码仓库中的 pom.xml / build.gradle 依赖清单，核查第三方组件与潜在漏洞版本")
    public String listDependencies(@P("可选关键字过滤（如 fastjson、log4j、shiro），可为空") String keyword) {
        String filter = (keyword == null || keyword.isBlank()) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<Path> files = sandbox.walkFiles(6, 300, p -> {
            if (p.getFileName() == null) {
                return false;
            }
            String fn = p.getFileName().toString();
            return "pom.xml".equals(fn) || fn.startsWith("build.gradle");
        });
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (Path file : files) {
            String rel = sandbox.toRelativeUnixPath(file);
            String fileName = file.getFileName().toString();
            if (!"pom.xml".equals(fileName) && !fileName.startsWith("build.gradle")) {
                continue;
            }
            String content;
            try {
                content = sandbox.readTextFile(rel);
            } catch (RuntimeException ex) {
                continue;
            }
            if ("pom.xml".equals(fileName)) {
                Matcher matcher = MVN_DEP_PATTERN.matcher(content);
                while (matcher.find()) {
                    String coord = matcher.group(1).trim() + ":" + matcher.group(2).trim()
                            + (matcher.group(3) != null ? ":" + matcher.group(3).trim() : "");
                    if (filter == null || coord.toLowerCase(Locale.ROOT).contains(filter)) {
                        sb.append(rel).append(" -> ").append(coord).append('\n');
                        count++;
                    }
                }
            } else {
                for (String line : content.split("\\R")) {
                    String trimmed = line.trim();
                    if ((trimmed.contains("implementation") || trimmed.contains("api") || trimmed.contains("runtimeOnly"))
                            && (filter == null || trimmed.toLowerCase(Locale.ROOT).contains(filter))) {
                        sb.append(rel).append(" -> ").append(trimmed).append('\n');
                        count++;
                    }
                }
            }
        }
        return count == 0 ? "未扫描到匹配的依赖项。" : sb.toString();
    }
}
