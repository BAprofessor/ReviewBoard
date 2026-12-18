package com.reviewboard.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;

import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

@RequiredArgsConstructor
public class CodeGrepTool {

    private static final int MAX_MATCHES = 40;
    private final RepoPathSandbox sandbox;

    @Tool("在代码仓库中只读检索关键词或简单正则表达式，返回 filePath、行号与命中行（最多40条）")
    public String grepCode(
            @P("搜索关键词或简单正则") String pattern,
            @P("文件后缀过滤如 .java/.xml/.yml，可为空") String fileExtension) {
        if (pattern == null || pattern.isBlank()) return "搜索关键词不能为空。";
        Pattern compiled;
        try { compiled = Pattern.compile(pattern, Pattern.CASE_INSENSITIVE); }
        catch (PatternSyntaxException ex) { compiled = Pattern.compile(Pattern.quote(pattern), Pattern.CASE_INSENSITIVE); }
        String ext = (fileExtension == null || fileExtension.isBlank()) ? null : fileExtension.trim().toLowerCase(Locale.ROOT);

        var files = sandbox.walkFiles(10, 400, ext == null ? null
                : p -> p.getFileName() != null && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(ext));
        StringBuilder sb = new StringBuilder();
        int matchCount = 0;
        for (Path file : files) {
            String rel = sandbox.toRelativeUnixPath(file);
            String text;
            try { text = sandbox.readTextFile(rel); } catch (RuntimeException ex) { continue; }
            String[] lines = text.split("\\R", -1);
            for (int i = 0; i < lines.length; i++) {
                if (compiled.matcher(lines[i]).find()) {
                    sb.append(rel).append(':').append(i + 1).append(": ").append(lines[i].trim()).append('\n');
                    if (++matchCount >= MAX_MATCHES) {
                        return sb.append("...(结果已截断，仅展示前 ").append(MAX_MATCHES).append(" 条)\n").toString();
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
        return sandbox.readLineRange(relativePath, start, end);
    }
}
