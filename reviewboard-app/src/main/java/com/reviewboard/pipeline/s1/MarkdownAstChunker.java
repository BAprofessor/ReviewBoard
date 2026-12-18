package com.reviewboard.pipeline.s1;

import org.commonmark.node.*;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
public class MarkdownAstChunker {

    public static final int DEFAULT_MAX_CHUNK_CHARS = 1200;
    public static final int DEFAULT_OVERLAP_CHARS = 100;
    private static final String DEFAULT_HEADING_PATH = "Document";

    private final Parser parser = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS).build();

    public List<DocumentChunk> chunk(String rawMarkdown) {
        return chunk(rawMarkdown, DEFAULT_MAX_CHUNK_CHARS, DEFAULT_OVERLAP_CHARS);
    }

    public List<DocumentChunk> chunk(String rawMarkdown, int maxChunkChars, int overlapChars) {
        if (rawMarkdown == null || rawMarkdown.isBlank()) return List.of();
        int effectiveMax = Math.max(100, maxChunkChars);
        int effectiveOverlap = Math.max(0, Math.min(overlapChars, effectiveMax / 2));

        int[] lineStarts = computeLineStarts(rawMarkdown);
        Node document = parser.parse(rawMarkdown);
        if (!(document instanceof Document)) return List.of();

        List<RawSection> rawSections = collectSections(rawMarkdown, lineStarts, document);
        if (rawSections.isEmpty()) {
            rawSections = List.of(new RawSection(DEFAULT_HEADING_PATH, 0, rawMarkdown.length()));
        }

        List<DocumentChunk> result = new ArrayList<>();
        int seq = 1;
        for (RawSection section : rawSections) {
            for (int[] span : splitIfTooLong(rawMarkdown, section.start(), section.end(), effectiveMax, effectiveOverlap)) {
                int[] trimmed = trimSpan(rawMarkdown, span[0], span[1]);
                if (trimmed[1] > trimmed[0]) {
                    result.add(new DocumentChunk(null, seq++, section.headingPath(),
                            rawMarkdown.substring(trimmed[0], trimmed[1]), trimmed[0], trimmed[1]));
                }
            }
        }
        return result;
    }

    private List<RawSection> collectSections(String rawMarkdown, int[] lineStarts, Node document) {
        List<RawSection> sections = new ArrayList<>();
        Deque<HeadingLevel> headingStack = new ArrayDeque<>();
        String currentHeading = DEFAULT_HEADING_PATH;
        int start = -1, end = -1;

        for (Node child = document.getFirstChild(); child != null; child = child.getNext()) {
            int[] span = resolveNodeSpan(child, rawMarkdown.length(), lineStarts);
            if (span == null) continue;
            if (child instanceof Heading heading) {
                if (start >= 0 && end > start) sections.add(new RawSection(currentHeading, start, end));
                while (!headingStack.isEmpty() && headingStack.peek().level() >= heading.getLevel()) headingStack.pop();
                String title = extractPlainText(heading);
                headingStack.push(new HeadingLevel(heading.getLevel(), title.isBlank() ? "Section" : title));
                currentHeading = formatHeadingPath(headingStack);
                start = span[0];
                end = span[1];
            } else {
                if (start < 0) start = span[0];
                end = Math.max(end, span[1]);
            }
        }
        if (start >= 0 && end > start) sections.add(new RawSection(currentHeading, start, end));
        return sections;
    }

    private List<int[]> splitIfTooLong(String text, int start, int end, int maxChars, int overlap) {
        List<int[]> slices = new ArrayList<>();
        int cursor = start;
        while (cursor < end) {
            if (end - cursor <= maxChars) {
                slices.add(new int[]{cursor, end});
                break;
            }
            int splitPoint = findPreferredSplitPoint(text, cursor, Math.min(end, cursor + maxChars));
            slices.add(new int[]{cursor, splitPoint});
            int nextCursor = splitPoint - overlap;
            cursor = nextCursor <= cursor ? splitPoint : nextCursor;
        }
        return slices;
    }

    private int findPreferredSplitPoint(String text, int start, int hardLimit) {
        int minAcceptable = start + (hardLimit - start) / 2;
        for (String sep : new String[]{"\n\n", "\r\n\r\n", "\n"}) {
            int idx = text.lastIndexOf(sep, hardLimit);
            if (idx >= minAcceptable) return idx;
        }
        return hardLimit;
    }

    private int[] trimSpan(String text, int start, int end) {
        int s = Math.max(0, start), e = Math.min(text.length(), end);
        while (s < e && Character.isWhitespace(text.charAt(s))) s++;
        while (e > s && Character.isWhitespace(text.charAt(e - 1))) e--;
        return new int[]{s, e};
    }

    private int[] resolveNodeSpan(Node node, int docLength, int[] lineStarts) {
        List<SourceSpan> spans = node.getSourceSpans();
        if (spans == null || spans.isEmpty()) return null;
        int minStart = Integer.MAX_VALUE, maxEnd = -1;
        for (SourceSpan span : spans) {
            int start = span.getInputIndex() >= 0 ? span.getInputIndex()
                    : (span.getLineIndex() >= 0 && span.getLineIndex() < lineStarts.length
                            ? Math.min(docLength, lineStarts[span.getLineIndex()] + Math.max(0, span.getColumnIndex()))
                            : docLength);
            minStart = Math.min(minStart, start);
            maxEnd = Math.max(maxEnd, Math.min(docLength, start + Math.max(0, span.getLength())));
        }
        return (minStart == Integer.MAX_VALUE || maxEnd <= minStart) ? null : new int[]{minStart, maxEnd};
    }

    private int[] computeLineStarts(String text) {
        List<Integer> starts = new ArrayList<>();
        starts.add(0);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') starts.add(i + 1);
        }
        return starts.stream().mapToInt(Integer::intValue).toArray();
    }

    private String formatHeadingPath(Deque<HeadingLevel> stack) {
        if (stack.isEmpty()) return DEFAULT_HEADING_PATH;
        List<String> titles = new ArrayList<>(stack.size());
        stack.forEach(item -> titles.add(0, item.title()));
        return String.join(" > ", titles);
    }

    private String extractPlainText(Node node) {
        StringBuilder sb = new StringBuilder();
        node.accept(new AbstractVisitor() {
            @Override public void visit(Text t) { sb.append(t.getLiteral()); }
            @Override public void visit(Code c) { sb.append(c.getLiteral()); }
            @Override public void visit(SoftLineBreak b) { sb.append(' '); }
            @Override public void visit(HardLineBreak b) { sb.append(' '); }
        });
        return sb.toString().trim();
    }

    private record HeadingLevel(int level, String title) {}
    private record RawSection(String headingPath, int start, int end) {}
}
