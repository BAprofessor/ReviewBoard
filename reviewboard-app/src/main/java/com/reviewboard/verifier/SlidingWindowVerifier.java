package com.reviewboard.verifier;

import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.pipeline.s1.DocumentChunk;
import com.reviewboard.pipeline.s2.ReviewContext;
import com.reviewboard.tool.RepoPathSandbox;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.util.*;

@Component
public class SlidingWindowVerifier {

    public static final double SIMILARITY_THRESHOLD = 0.85;
    private static final int MIN_NORMALIZED_QUOTE_LEN = 4;
    private static final Set<Character> STRIPPED_MD_CHARS = Set.of('*', '#', '`', '_', '~', '>');

    public S3VerifyResult verifyAll(List<ReviewFinding> rawFindings, ReviewContext ctx) {
        if (rawFindings == null || rawFindings.isEmpty()) return new S3VerifyResult(List.of(), 0, 0, 0, 0);

        List<ReviewFinding> kept = new ArrayList<>();
        int verified = 0, downgraded = 0, dropped = 0;

        for (ReviewFinding finding : rawFindings) {
            VerificationResult vr = verifySingle(finding.evidence(), ctx);
            if (vr.verified()) {
                Evidence orig = finding.evidence();
                Long chunkId = vr.matchedChunkId() != null ? vr.matchedChunkId() : orig.chunkId();
                Evidence updated = new Evidence(chunkId, orig.filePath(), vr.correctedQuote(),
                        vr.charStart(), vr.charEnd(), vr.similarityScore());
                kept.add(finding.withVerification(finding.rawSeverity(), updated, true, vr.note()));
                verified++;
            } else {
                Severity rawSev = finding.rawSeverity();
                if (rawSev == Severity.INFO) { dropped++; continue; }
                Severity nextSev = rawSev == Severity.BLOCKER ? Severity.SUGGESTION : Severity.INFO;
                String note = rawSev == Severity.BLOCKER ? "[⚠️ 证据回读未通过，请人工核实]" : "[⚠️ 证据回读未通过，已降级为附录提示]";
                Evidence orig = finding.evidence();
                Evidence stripped = new Evidence(orig == null ? null : orig.chunkId(),
                        orig == null ? null : orig.filePath(), null, null, null, roundScore(vr.similarityScore()));
                kept.add(finding.withVerification(nextSev, stripped, false, note));
                downgraded++;
            }
        }
        return new S3VerifyResult(List.copyOf(kept), rawFindings.size(), verified, downgraded, dropped);
    }

    public VerificationResult verifySingle(Evidence evidence, ReviewContext ctx) {
        if (evidence == null || evidence.quote() == null || evidence.quote().isBlank()) {
            return fail(0.0, "缺少引用原文 quote");
        }
        String normQuote = normalize(evidence.quote().trim()).normalized();
        if (normQuote.length() < MIN_NORMALIZED_QUOTE_LEN) return fail(0.0, "引用过短无法有效核验");

        List<CandidateSource> candidates = resolveCandidates(evidence, ctx);
        if (candidates.isEmpty()) return fail(0.0, "未找到对应的分块或仓库文件");

        for (CandidateSource source : candidates) {
            NormalizedText normSrc = normalize(source.text());
            int idx = normSrc.normalized().indexOf(normQuote);
            if (idx >= 0) return buildMatch(source, normSrc, idx, idx + normQuote.length(), 1.0, null);
        }

        VerificationResult best = null;
        for (CandidateSource source : candidates) {
            VerificationResult vr = fuzzyMatchWindow(source, normQuote);
            if (vr != null && (best == null || vr.similarityScore() > best.similarityScore())) best = vr;
        }
        if (best != null && best.verified()) return best;
        return fail(roundScore(best != null ? best.similarityScore() : 0.0), "滑动窗口相似度低于阈值");
    }

    private List<CandidateSource> resolveCandidates(Evidence evidence, ReviewContext ctx) {
        List<CandidateSource> candidates = new ArrayList<>();
        if (evidence.filePath() != null && !evidence.filePath().isBlank()
                && ctx.repoRoot() != null && Files.isDirectory(ctx.repoRoot())) {
            try {
                String content = new RepoPathSandbox(ctx.repoRoot()).readTextFile(evidence.filePath(), 200_000);
                candidates.add(new CandidateSource(content, 0, null));
            } catch (RuntimeException ignored) {}
        }
        if (evidence.chunkId() != null && ctx.searchIndex() != null) {
            List<DocumentChunk> adjacent = ctx.searchIndex().getAdjacentChunks(evidence.chunkId());
            for (DocumentChunk chunk : adjacent) {
                if (chunk.content() != null && !chunk.content().isEmpty()) {
                    candidates.add(new CandidateSource(chunk.content(), chunk.charStart(), chunk.id()));
                }
            }
            if (adjacent.size() > 1) {
                String joined = adjacent.stream().map(DocumentChunk::content).reduce((a, b) -> a + "\n\n" + b).orElse("");
                candidates.add(new CandidateSource(joined, null, null));
            }
        }
        return candidates;
    }

    private VerificationResult fuzzyMatchWindow(CandidateSource source, String normQuote) {
        NormalizedText normSrc = normalize(source.text());
        String haystack = normSrc.normalized();
        int qLen = normQuote.length(), hLen = haystack.length();
        if (hLen < MIN_NORMALIZED_QUOTE_LEN) return null;
        if (hLen <= qLen) {
            double sim = similarity(haystack, normQuote);
            return sim >= SIMILARITY_THRESHOLD
                    ? buildMatch(source, normSrc, 0, hLen, roundScore(sim), "模糊回读自动修正引用")
                    : fail(roundScore(sim), null);
        }

        int step = hLen > 3000 ? Math.max(1, qLen / 10) : 1;
        int bestPos = 0;
        double bestSim = -1.0;
        for (int i = 0; i <= hLen - qLen; i += step) {
            double sim = similarity(haystack.substring(i, i + qLen), normQuote);
            if (sim > bestSim) { bestSim = sim; bestPos = i; }
        }
        if (step > 1) {
            for (int i = Math.max(0, bestPos - step); i <= Math.min(hLen - qLen, bestPos + step); i++) {
                double sim = similarity(haystack.substring(i, i + qLen), normQuote);
                if (sim > bestSim) { bestSim = sim; bestPos = i; }
            }
        }

        int bestEnd = bestPos + qLen;
        for (int delta = -3; delta <= 3; delta++) {
            int winLen = qLen + delta;
            if (winLen < MIN_NORMALIZED_QUOTE_LEN || bestPos + winLen > hLen) continue;
            double sim = similarity(haystack.substring(bestPos, bestPos + winLen), normQuote);
            if (sim > bestSim) { bestSim = sim; bestEnd = bestPos + winLen; }
        }
        return bestSim >= SIMILARITY_THRESHOLD
                ? buildMatch(source, normSrc, bestPos, bestEnd, roundScore(bestSim), "模糊回读自动修正引用")
                : fail(roundScore(Math.max(0.0, bestSim)), null);
    }

    private VerificationResult buildMatch(
            CandidateSource src, NormalizedText normSrc, int normStart, int normEnd, double score, String note) {
        int rawStart = normSrc.origIndices()[normStart];
        int rawEnd = normSrc.origIndices()[normEnd - 1] + 1;
        int base = src.docBaseOffset() != null ? src.docBaseOffset() : 0;
        return new VerificationResult(true, score, src.text().substring(rawStart, rawEnd),
                base + rawStart, base + rawEnd, note, src.chunkId());
    }

    private VerificationResult fail(double score, String note) {
        return new VerificationResult(false, score, null, null, null, note);
    }

    static NormalizedText normalize(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        int[] indices = new int[input.length()];
        int count = 0;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (Character.isWhitespace(ch) || STRIPPED_MD_CHARS.contains(ch)) continue;
            sb.append(normalizeChar(ch));
            indices[count++] = i;
        }
        return new NormalizedText(sb.toString(), Arrays.copyOf(indices, count));
    }

    private static char normalizeChar(char ch) {
        if (ch >= 0xFF01 && ch <= 0xFF5E) ch = (char) (ch - 0xFEE0);
        return switch (ch) {
            case '，' -> ','; case '。' -> '.'; case '：' -> ':'; case '；' -> ';';
            case '（' -> '('; case '）' -> ')'; case '“', '”' -> '"'; case '‘', '’' -> '\'';
            case '！' -> '!'; case '？' -> '?';
            default -> Character.toLowerCase(ch);
        };
    }

    static double similarity(String a, String b) {
        int maxLen = Math.max(a.length(), b.length());
        return maxLen == 0 ? 1.0 : 1.0 - (double) levenshteinDistance(a, b) / maxLen;
    }

    private static int levenshteinDistance(String s1, String s2) {
        if (s1.length() < s2.length()) return levenshteinDistance(s2, s1);
        int m = s1.length(), n = s2.length();
        int[] prev = new int[n + 1], curr = new int[n + 1];
        for (int j = 0; j <= n; j++) prev[j] = j;
        for (int i = 1; i <= m; i++) {
            curr[0] = i;
            char c1 = s1.charAt(i - 1);
            for (int j = 1; j <= n; j++) {
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + (c1 == s2.charAt(j - 1) ? 0 : 1));
            }
            int[] tmp = prev; prev = curr; curr = tmp;
        }
        return prev[n];
    }

    private double roundScore(double score) { return Math.round(score * 10000.0) / 10000.0; }

    private record CandidateSource(String text, Integer docBaseOffset, Long chunkId) {}
    record NormalizedText(String normalized, int[] origIndices) {}
}
