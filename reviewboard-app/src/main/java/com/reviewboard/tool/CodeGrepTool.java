package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 安全审计官专用只读代码检索工具：按关键词或正则搜索代码并读取指定行区间片段。
 */
public class CodeGrepTool {

    private static final int MAX_MATCHES = 40;
    private final RepoPathSandbox sandbox;

    public CodeGrepTool(RepoPathSandbox sandbox) {
        this.sandbox = sandbox;
    }

    @Tool("在代码仓库中只读检索关键词或简单正则表达式，返回 filePath、行号与命中行（最多40条）")
    public String grepCode(
            @P("搜索关键词或简单正则") String pattern,
            @P("文件后缀过滤如 .java/.xml/.yml，可为空") String fileExtension) {
        if (pattern == null || pattern.isBlank()) {
            return "搜索关键词不能为空。";
        }
        Pattern compiled;
        try {
            compiled = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException ex) {
            compiled = Pattern.compile(Pattern.quote(pattern), Pattern.CASE_INSENSITIVE);
        }
        String ext = (fileExtension == null || fileExtension.isBlank())
                ? null
                : fileExtension.trim().toLowerCase(Locale.ROOT);

        List<Path> files = sandbox.walkFiles(10, 400,
                ext == null
                        ? null
                        : p -> p.getFileName() != null && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(ext));
        StringBuilder sb = new StringBuilder();
        int matchCount = 0;
        for (Path file : files) {
            String rel = sandbox.toRelativeUnixPath(file);
            if (ext != null && !rel.toLowerCase(Locale.ROOT).endsWith(ext)) {
                continue;
            }
            String text;
            try {
                text = sandbox.readTextFile(rel);
            } catch (RuntimeException ex) {
                continue;
            }
            String[] lines = text.split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                Matcher matcher = compiled.matcher(lines[i]);
                if (matcher.find()) {
                    sb.append(rel).append(':').append(i + 1).append(": ").append(lines[i].trim()).append('\n');
                    matchCount++;
                    if (matchCount >= MAX_MATCHES) {
                        sb.append("...(结果已截断，仅展示前 ").append(MAX_MATCHES).append(" 条)\n");
                        return sb.toString();
                    }
                }
            }
        }
        return matchCount == 0 ? "未检索到匹配代码。" : sb.toString();
    }

    @Tool("只读读取代码文件指定行区间内容（单次最多120行），用于核实鉴权、脱敏与校验实现")
    public String readCodeSnippet(
            @P("相对文件路径") String relativePath,
            @P("起始行号(从1开始)") Integer startLine,
            @P("结束行号") Integer endLine) {
        int start = startLine == null ? 1 : Math.max(1, startLine);
        int end = endLine == null ? start + 79 : Math.max(start, Math.min(endLine, start + 119));
        try {
            String content = sandbox.readTextFile(relativePath);
            String[] lines = content.split("\\R", -1);
            if (start > lines.length) {
                return "起始行号超出文件总行数（总行数=" + lines.length + "）。";
            }
            int actualEnd = Math.min(lines.length, end);
            StringBuilder sb = new StringBuilder();
            for (int i = start - 1; i < actualEnd; i++) {
                sb.append(i + 1).append(": ").append(lines[i]).append('\n');
            }
            return sb.toString();
        } catch (RuntimeException ex) {
            return "读取失败: " + ex.getMessage();
        }
    }
}
