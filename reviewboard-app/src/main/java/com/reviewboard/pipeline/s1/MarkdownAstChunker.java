package com.reviewboard.pipeline.s1;

import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Code;
import org.commonmark.node.Document;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.Node;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.SourceSpan;
import org.commonmark.node.Text;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 基于 CommonMark AST 的结构化分块器：
 * 保留父级标题层级路径（headingPath），并记录与原文完全一致的 [charStart, charEnd] 偏移。
 */
@Component
public class MarkdownAstChunker {

    public static final int DEFAULT_MAX_CHUNK_CHARS = 1200;
    public static final int DEFAULT_OVERLAP_CHARS = 100;
    private static final String DEFAULT_HEADING_PATH = "Document";

    private final Parser parser = Parser.builder()
            .includeSourceSpans(IncludeSourceSpans.BLOCKS)
            .build();

    public List<DocumentChunk> chunk(String rawMarkdown) {
        return chunk(rawMarkdown, DEFAULT_MAX_CHUNK_CHARS, DEFAULT_OVERLAP_CHARS);
    }

    public List<DocumentChunk> chunk(String rawMarkdown, int maxChunkChars, int overlapChars) {
        if (rawMarkdown == null || rawMarkdown.isBlank()) {
            return List.of();
        }
        int effectiveMax = Math.max(100, maxChunkChars);
        int effectiveOverlap = Math.max(0, Math.min(overlapChars, effectiveMax / 2));

        int[] lineStarts = computeLineStarts(rawMarkdown);
        Node document = parser.parse(rawMarkdown);
        if (!(document instanceof Document)) {
            return List.of();
        }

        List<RawSection> rawSections = collectSections(rawMarkdown, lineStarts, document);
        if (rawSections.isEmpty()) {
            // 兜底：若 AST 未产出有效块，直接按全文切分
            rawSections = List.of(new RawSection(DEFAULT_HEADING_PATH, 0, rawMarkdown.length()));
        }

        List<DocumentChunk> result = new ArrayList<>();
        int seq = 1;
        for (RawSection section : rawSections) {
            List<int[]> slices = splitIfTooLong(rawMarkdown, section.start(), section.end(), effectiveMax, effectiveOverlap);
            for (int[] span : slices) {
                int[] trimmed = trimSpan(rawMarkdown, span[0], span[1]);
                if (trimmed[1] <= trimmed[0]) {
                    continue;
                }
                String content = rawMarkdown.substring(trimmed[0], trimmed[1]);
                result.add(new DocumentChunk(
                        null,
                        seq++,
                        section.headingPath(),
                        content,
                        trimmed[0],
                        trimmed[1]
                ));
            }
        }
        return result;
    }

    private List<RawSection> collectSections(String rawMarkdown, int[] lineStarts, Node document) {
        List<RawSection> sections = new ArrayList<>();
        Deque<HeadingLevel> headingStack = new ArrayDeque<>();
        String currentHeadingPath = DEFAULT_HEADING_PATH;
        int sectionStart = -1;
        int sectionEnd = -1;

        for (Node child = document.getFirstChild(); child != null; child = child.getNext()) {
            int[] span = resolveNodeSpan(child, rawMarkdown.length(), lineStarts);
            if (span == null) {
                continue;
            }
            if (child instanceof Heading heading) {
                if (sectionStart >= 0 && sectionEnd > sectionStart) {
                    sections.add(new RawSection(currentHeadingPath, sectionStart, sectionEnd));
                }
                updateHeadingStack(headingStack, heading.getLevel(), extractPlainText(heading));
                currentHeadingPath = formatHeadingPath(headingStack);
                sectionStart = span[0];
                sectionEnd = span[1];
            } else {
                if (sectionStart < 0) {
                    sectionStart = span[0];
                }
                sectionEnd = Math.max(sectionEnd, span[1]);
            }
        }
        if (sectionStart >= 0 && sectionEnd > sectionStart) {
            sections.add(new RawSection(currentHeadingPath, sectionStart, sectionEnd));
        }
        return sections;
    }

    private List<int[]> splitIfTooLong(
            String rawMarkdown,
            int start,
            int end,
            int maxChunkChars,
            int overlapChars) {
        List<int[]> slices = new ArrayList<>();
        int cursor = start;
        while (cursor < end) {
            if (end - cursor <= maxChunkChars) {
                slices.add(new int[]{cursor, end});
                break;
            }
            int hardLimit = Math.min(end, cursor + maxChunkChars);
            int splitPoint = findPreferredSplitPoint(rawMarkdown, cursor, hardLimit);
            slices.add(new int[]{cursor, splitPoint});

            int nextCursor = splitPoint - overlapChars;
            if (nextCursor <= cursor) {
                nextCursor = splitPoint;
            }
            // 若前移 overlapChars 后落在空白中间，向前推进到非空或跳过重叠避免死循环
            if (nextCursor >= end) {
                break;
            }
            cursor = nextCursor;
        }
        return slices;
    }

    private int findPreferredSplitPoint(String text, int start, int hardLimit) {
        int minAcceptable = start + (hardLimit - start) / 2;
        int doubleNewline = text.lastIndexOf("\n\n", hardLimit);
        if (doubleNewline >= minAcceptable) {
            return doubleNewline;
        }
        int crlfDouble = text.lastIndexOf("\r\n\r\n", hardLimit);
        if (crlfDouble >= minAcceptable) {
            return crlfDouble;
        }
        int singleNewline = text.lastIndexOf('\n', hardLimit);
        if (singleNewline >= minAcceptable) {
            return singleNewline;
        }
        return hardLimit;
    }

    private int[] trimSpan(String text, int start, int end) {
        int s = Math.max(0, start);
        int e = Math.min(text.length(), end);
        while (s < e && Character.isWhitespace(text.charAt(s))) {
            s++;
        }
        while (e > s && Character.isWhitespace(text.charAt(e - 1))) {
            e--;
        }
        return new int[]{s, e};
    }

    private int[] resolveNodeSpan(Node node, int docLength, int[] lineStarts) {
        List<SourceSpan> spans = node.getSourceSpans();
        if (spans == null || spans.isEmpty()) {
            return null;
        }
        int minStart = Integer.MAX_VALUE;
        int maxEnd = -1;
        for (SourceSpan span : spans) {
            int start = span.getInputIndex();
            if (start < 0) {
                start = offsetFromLineColumn(lineStarts, docLength, span.getLineIndex(), span.getColumnIndex());
            }
            int end = Math.min(docLength, start + Math.max(0, span.getLength()));
            minStart = Math.min(minStart, start);
            maxEnd = Math.max(maxEnd, end);
        }
        if (minStart == Integer.MAX_VALUE || maxEnd <= minStart) {
            return null;
        }
        return new int[]{minStart, maxEnd};
    }

    private int[] computeLineStarts(String text) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                starts.add(i + 1);
            }
        }
        int[] result = new int[starts.size()];
        for (int i = 0; i < starts.size(); i++) {
            result[i] = starts.get(i);
        }
        return result;
    }

    private int offsetFromLineColumn(int[] lineStarts, int docLength, int lineIndex, int columnIndex) {
        if (lineIndex < 0 || lineIndex >= lineStarts.length) {
            return Math.min(docLength, Math.max(0, docLength));
        }
        return Math.min(docLength, lineStarts[lineIndex] + Math.max(0, columnIndex));
    }

    private void updateHeadingStack(Deque<HeadingLevel> stack, int level, String title) {
        while (!stack.isEmpty() && stack.peek().level() >= level) {
            stack.pop();
        }
        String normalizedTitle = (title == null || title.isBlank()) ? "Section" : title.trim();
        stack.push(new HeadingLevel(level, normalizedTitle));
    }

    private String formatHeadingPath(Deque<HeadingLevel> stack) {
        if (stack.isEmpty()) {
            return DEFAULT_HEADING_PATH;
        }
        List<String> titles = new ArrayList<>(stack.size());
        for (HeadingLevel item : stack) {
            titles.add(0, item.title());
        }
        return String.join(" > ", titles);
    }

    private String extractPlainText(Node node) {
        StringBuilder sb = new StringBuilder();
        node.accept(new AbstractVisitor() {
            @Override
            public void visit(Text text) {
                sb.append(text.getLiteral());
            }

            @Override
            public void visit(Code code) {
                sb.append(code.getLiteral());
            }

            @Override
            public void visit(SoftLineBreak softLineBreak) {
                sb.append(' ');
            }

            @Override
            public void visit(HardLineBreak hardLineBreak) {
                sb.append(' ');
            }
        });
        return sb.toString().trim();
    }

    private record HeadingLevel(int level, String title) {
    }

    private record RawSection(String headingPath, int start, int end) {
    }
}
