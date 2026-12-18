package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;

import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RequiredArgsConstructor
public class PomDepTool {

    private static final Pattern MVN_DEP_PATTERN = Pattern.compile(
            "<dependency>.*?<groupId>([^<]+)</groupId>.*?<artifactId>([^<]+)</artifactId>(?:.*?<version>([^<]+)</version>)?.*?</dependency>",
            Pattern.DOTALL);
    private final RepoPathSandbox sandbox;

    @Tool("只读扫描代码仓库中的 pom.xml / build.gradle 依赖清单，核查第三方组件与潜在漏洞版本")
    public String listDependencies(@P("可选关键字过滤（如 fastjson、log4j、shiro），可为空") String keyword) {
        String filter = (keyword == null || keyword.isBlank()) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        var files = sandbox.walkFiles(6, 300, p -> p.getFileName() != null
                && ("pom.xml".equals(p.getFileName().toString()) || p.getFileName().toString().startsWith("build.gradle")));
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (Path file : files) {
            String rel = sandbox.toRelativeUnixPath(file), content;
            try { content = sandbox.readTextFile(rel); } catch (RuntimeException ex) { continue; }
            if ("pom.xml".equals(file.getFileName().toString())) {
                Matcher m = MVN_DEP_PATTERN.matcher(content);
                while (m.find()) {
                    String coord = m.group(1).trim() + ":" + m.group(2).trim() + (m.group(3) != null ? ":" + m.group(3).trim() : "");
                    if (filter == null || coord.toLowerCase(Locale.ROOT).contains(filter)) {
                        sb.append(rel).append(" -> ").append(coord).append('\n');
                        count++;
                    }
                }
            } else {
                for (String line : content.split("\\R")) {
                    String t = line.trim();
                    if ((t.contains("implementation") || t.contains("api") || t.contains("runtimeOnly"))
                            && (filter == null || t.toLowerCase(Locale.ROOT).contains(filter))) {
                        sb.append(rel).append(" -> ").append(t).append('\n');
                        count++;
                    }
                }
            }
        }
        return count == 0 ? "未扫描到匹配的依赖项。" : sb.toString();
    }
}
