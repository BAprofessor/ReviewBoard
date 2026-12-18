package com.reviewboard.infrastructure.util;

import java.nio.charset.StandardCharsets;

public final class ReviewUtils {

    private ReviewUtils() {
    }

    public static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    public static String truncate(String value, int maxLen) {
        return (value == null || value.length() <= maxLen) ? value : value.substring(0, maxLen);
    }

    public static String truncateEllipsis(String value, int maxLen) {
        if (value == null || value.isBlank()) return "无";
        String trimmed = value.trim();
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen) + "...";
    }

    public static String truncateUtf8Bytes(String value, int maxBytes) {
        if (value == null) return null;
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) return value;
        int end = maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) end--;
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    public static String stripMarkdownFence(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String t = raw.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n'), endFence = t.lastIndexOf("```");
            if (nl > 0 && endFence > nl) t = t.substring(nl + 1, endFence).trim();
        }
        return t;
    }

    public static String extractJsonObject(String raw) {
        String t = stripMarkdownFence(raw);
        if (t == null) return null;
        int s = t.indexOf('{'), e = t.lastIndexOf('}');
        return (s >= 0 && e > s) ? t.substring(s, e + 1) : null;
    }

    public static String extractJsonArray(String raw) {
        String t = stripMarkdownFence(raw);
        if (t == null) return null;
        int s = t.indexOf('['), e = t.lastIndexOf(']');
        return (s >= 0 && e > s) ? t.substring(s, e + 1) : null;
    }

    public static String extractJsonPayload(String raw) {
        String t = stripMarkdownFence(raw);
        if (t == null) return null;
        int as = t.indexOf('['), ae = t.lastIndexOf(']');
        int os = t.indexOf('{'), oe = t.lastIndexOf('}');
        if (as >= 0 && ae > as && (os < 0 || as < os)) return t.substring(as, ae + 1);
        return (os >= 0 && oe > os) ? t.substring(os, oe + 1) : null;
    }
}
