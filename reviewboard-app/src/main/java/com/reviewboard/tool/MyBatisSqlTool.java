package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 性能评审官专用 MyBatis SQL 只读扫描工具：定位 Mapper XML 与注解 SQL。
 */
public class MyBatisSqlTool {

    private static final Pattern XML_SQL_PATTERN = Pattern.compile(
            "<(select|insert|update|delete)\\b[^>]*>.*?</\\1>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern JAVA_SQL_ANN_PATTERN = Pattern.compile(
            "@(Select|Insert|Update|Delete)\\s*\\(.*?\\)",
            Pattern.DOTALL);

    private final RepoPathSandbox sandbox;

    public MyBatisSqlTool(RepoPathSandbox sandbox) {
        this.sandbox = sandbox;
    }

    @Tool("只读扫描仓库中的 MyBatis Mapper XML 与 @Select/@Update 等注解 SQL，用于排查慢查询与索引风险")
    public String scanSqlMappers(@P("可选表名或 SQL 关键字过滤，可为空") String keyword) {
        String filter = (keyword == null || keyword.isBlank()) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        List<Path> files = sandbox.walkFiles(10, 400, p -> {
            String relLower = sandbox.toRelativeUnixPath(p).toLowerCase(Locale.ROOT);
            return relLower.endsWith("mapper.xml") || relLower.contains("/mapper/") || relLower.endsWith(".java");
        });
        StringBuilder sb = new StringBuilder();
        int count = 0;

        for (Path file : files) {
            String rel = sandbox.toRelativeUnixPath(file);
            String lower = rel.toLowerCase(Locale.ROOT);
            boolean isMapperXml = lower.endsWith("mapper.xml") || lower.contains("/mapper/");
            boolean isJava = lower.endsWith(".java");
            if (!isMapperXml && !isJava) {
                continue;
            }
            String content;
            try {
                content = sandbox.readTextFile(rel);
            } catch (RuntimeException ex) {
                continue;
            }
            Pattern pattern = isMapperXml ? XML_SQL_PATTERN : JAVA_SQL_ANN_PATTERN;
            Matcher matcher = pattern.matcher(content);
            while (matcher.find()) {
                String snippet = matcher.group().trim();
                if (filter == null || snippet.toLowerCase(Locale.ROOT).contains(filter)) {
                    sb.append('[').append(rel).append("]\n").append(snippet).append("\n---\n");
                    count++;
                    if (count >= 25) {
                        return sb.toString();
                    }
                }
            }
        }
        return count == 0 ? "未扫描到匹配的 Mapper SQL 语句。" : sb.toString();
    }
}
