package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;

import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RequiredArgsConstructor
public class MyBatisSqlTool {

    private static final Pattern XML_SQL = Pattern.compile("<(select|insert|update|delete)\\b[^>]*>.*?</\\1>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern JAVA_SQL = Pattern.compile("@(Select|Insert|Update|Delete)\\s*\\(.*?\\)", Pattern.DOTALL);
    private final RepoPathSandbox sandbox;

    @Tool("只读扫描仓库中的 MyBatis Mapper XML 与 @Select/@Update 等注解 SQL，用于排查慢查询与索引风险")
    public String scanSqlMappers(@P("可选表名或 SQL 关键字过滤，可为空") String keyword) {
        String filter = (keyword == null || keyword.isBlank()) ? null : keyword.trim().toLowerCase(Locale.ROOT);
        var files = sandbox.walkFiles(10, 400, p -> {
            String rel = sandbox.toRelativeUnixPath(p).toLowerCase(Locale.ROOT);
            return rel.endsWith("mapper.xml") || rel.contains("/mapper/") || rel.endsWith(".java");
        });
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (Path file : files) {
            String rel = sandbox.toRelativeUnixPath(file), lower = rel.toLowerCase(Locale.ROOT), content;
            try { content = sandbox.readTextFile(rel); } catch (RuntimeException ex) { continue; }
            boolean isXml = lower.endsWith("mapper.xml") || lower.contains("/mapper/");
            Matcher m = (isXml ? XML_SQL : JAVA_SQL).matcher(content);
            while (m.find()) {
                String snippet = m.group().trim();
                if (filter == null || snippet.toLowerCase(Locale.ROOT).contains(filter)) {
                    sb.append('[').append(rel).append("]\n").append(snippet).append("\n---\n");
                    if (++count >= 25) return sb.toString();
                }
            }
        }
        return count == 0 ? "未扫描到匹配的 Mapper SQL 语句。" : sb.toString();
    }
}
