package com.reviewboard.verifier;

import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.ReviewFinding;
import com.reviewboard.pipeline.s1.DocumentChunk;
import com.reviewboard.pipeline.s2.ReviewContext;
import com.reviewboard.tool.RepoPathSandbox;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * S3 滑动窗口证据回读校验器（两级归一化匹配 + 分级降级策略）：
 * Level 1 归一化精确子串匹配（回算精确 charStart/charEnd）；
 * Level 2 滑动窗口 Levenshtein 相似度 >= 0.85 时自动纠正 quote；
 * 校验失败时：BLOCKER -> SUGGESTION，SUGGESTION -> INFO，INFO -> 丢弃。
 */
@Component
public class SlidingWindowVerifier {

    public static final double SIMILARITY_THRESHOLD = 0.85;
    private static final int MIN_NORMALIZED_QUOTE_LEN = 4;
    private static final Set<Character> STRIPPED_MD_CHARS = Set.of('*', '#', '`', '_', '~', '>');

    public S3VerifyResult verifyAll(List<ReviewFinding> rawFindings, ReviewContext ctx) {
        if (rawFindings == null || rawFindings.isEmpty()) {
            return new S3VerifyResult(List.of(), 0, 0, 0, 0);
        }

        List<ReviewFinding> kept = new ArrayList<>();
        int verifiedCount = 0;
        int downgradedCount = 0;
        int droppedCount = 0;

        for (ReviewFinding finding : rawFindings) {
            VerificationResult vr = verifySingle(finding.evidence(), ctx);
            if (vr.verified()) {
                Evidence updatedEvidence = mergeVerifiedEvidence(finding.evidence(), vr);
                kept.add(finding.withVerification(finding.rawSeverity(), updatedEvidence, true, vr.note()));
                verifiedCount++;
            } else {
                Severity rawSev = finding.rawSeverity();
                if (rawSev == Severity.INFO) {
                    droppedCount++;
                    continue;
                }
                Severity downgradedSev = rawSev == Severity.BLOCKER ? Severity.SUGGESTION : Severity.INFO;
                String note = rawSev == Severity.BLOCKER
                        ? "[⚠️ 证据回读未通过，请人工核实]"
                        : "[⚠️ 证据回读未通过，已降级为附录提示]";
                Evidence stripped = stripFakeQuote(finding.evidence(), vr.similarityScore());
                kept.add(finding.withVerification(downgradedSev, stripped, false, note));
                downgradedCount++;
            }
        }

        return new S3VerifyResult(
                List.copyOf(kept),
                rawFindings.size(),
                verifiedCount,
                downgradedCount,
                droppedCount);
    }

    public VerificationResult verifySingle(Evidence evidence, ReviewContext ctx) {
        if (evidence == null || evidence.quote() == null || evidence.quote().isBlank()) {
            return new VerificationResult(false, 0.0, null, null, null, "缺少引用原文 quote");
        }
        String rawQuote = evidence.quote().trim();
        NormalizedText normQuote = normalize(rawQuote);
        if (normQuote.normalized().length() < MIN_NORMALIZED_QUOTE_LEN) {
            return new VerificationResult(false, 0.0, null, null, null, "引用过短无法有效核验");
        }

        List<CandidateSource> candidates = resolveCandidates(evidence, ctx);
        if (candidates.isEmpty()) {
            return new VerificationResult(false, 0.0, null, null, null, "未找到对应的分块或仓库文件");
        }

        // Level 1：精确归一化子串匹配
        for (CandidateSource source : candidates) {
            NormalizedText normSource = normalize(source.text());
            int matchIdx = normSource.normalized().indexOf(normQuote.normalized());
            if (matchIdx >= 0) {
                int[] rawRange = mapNormalizedRange(normSource, matchIdx, matchIdx + normQuote.normalized().length());
                String realQuote = source.text().substring(rawRange[0], rawRange[1]);
                Integer docStart = source.docBaseOffset() != null ? source.docBaseOffset() + rawRange[0] : rawRange[0];
                Integer docEnd = source.docBaseOffset() != null ? source.docBaseOffset() + rawRange[1] : rawRange[1];
                return new VerificationResult(true, 1.0, realQuote, docStart, docEnd, null, source.chunkId());
            }
        }

        // Level 2：滑动窗口 Levenshtein 相似度匹配（>= 0.85）
        VerificationResult bestFuzzy = null;
        for (CandidateSource source : candidates) {
            VerificationResult candidateResult = fuzzyMatchWindow(source, normQuote.normalized());
            if (candidateResult != null && (bestFuzzy == null
                    || candidateResult.similarityScore() > bestFuzzy.similarityScore())) {
                bestFuzzy = candidateResult;
            }
        }
        if (bestFuzzy != null && bestFuzzy.verified()) {
            return bestFuzzy;
        }
        double bestScore = bestFuzzy != null ? bestFuzzy.similarityScore() : 0.0;
        return new VerificationResult(false, roundScore(bestScore), null, null, null, "滑动窗口相似度低于阈值");
    }

    private List<CandidateSource> resolveCandidates(Evidence evidence, ReviewContext ctx) {
        List<CandidateSource> candidates = new ArrayList<>();
        if (evidence.filePath() != null && !evidence.filePath().isBlank()
                && ctx.repoRoot() != null && Files.isDirectory(ctx.repoRoot())) {
            try {
                RepoPathSandbox sandbox = new RepoPathSandbox(ctx.repoRoot());
                String fileContent = sandbox.readTextFile(evidence.filePath(), 200_000);
                candidates.add(new CandidateSource(fileContent, 0, null));
            } catch (RuntimeException ignored) {
                // 路径越界或文件不存在时交由后续判定为未通过
            }
        }

        if (evidence.chunkId() != null && ctx.searchIndex() != null) {
            List<DocumentChunk> adjacent = ctx.searchIndex().getAdjacentChunks(evidence.chunkId());
            if (!adjacent.isEmpty()) {
                for (DocumentChunk chunk : adjacent) {
                    if (chunk.content() != null && !chunk.content().isEmpty()) {
                        candidates.add(new CandidateSource(chunk.content(), chunk.charStart(), chunk.id()));
                    }
                }
                if (adjacent.size() > 1) {
                    StringBuilder joined = new StringBuilder();
                    for (int i = 0; i < adjacent.size(); i++) {
                        if (i > 0) {
                            joined.append("\n\n");
                        }
                        joined.append(adjacent.get(i).content());
                    }
                    // 跨块拼接仅用于校验片段存在性，不直接偏移累加避免间隔空白偏差
                    candidates.add(new CandidateSource(joined.toString(), null, null));
                }
            }
        }
        return candidates;
    }

    private VerificationResult fuzzyMatchWindow(CandidateSource source, String normQuote) {
        NormalizedText normSource = normalize(source.text());
        String haystack = normSource.normalized();
        int qLen = normQuote.length();
        int hLen = haystack.length();
        if (hLen < MIN_NORMALIZED_QUOTE_LEN) {
            return null;
        }
        if (hLen <= qLen) {
            double sim = similarity(haystack, normQuote);
            if (sim >= SIMILARITY_THRESHOLD) {
                int[] rawRange = mapNormalizedRange(normSource, 0, hLen);
                String realQuote = source.text().substring(rawRange[0], rawRange[1]);
                Integer docStart = source.docBaseOffset() != null ? source.docBaseOffset() + rawRange[0] : rawRange[0];
                Integer docEnd = source.docBaseOffset() != null ? source.docBaseOffset() + rawRange[1] : rawRange[1];
                return new VerificationResult(true, roundScore(sim), realQuote, docStart, docEnd, "模糊回读自动修正引用", source.chunkId());
            }
            return new VerificationResult(false, roundScore(sim), null, null, null, null);
        }

        int step = hLen > 3000 ? Math.max(1, qLen / 10) : 1;
        int bestPos = 0;
        double bestSim = -1.0;

        for (int i = 0; i <= hLen - qLen; i += step) {
            double sim = similarity(haystack.substring(i, i + qLen), normQuote);
            if (sim > bestSim) {
                bestSim = sim;
                bestPos = i;
            }
        }
        if (step > 1) {
            int refineStart = Math.max(0, bestPos - step);
            int refineEnd = Math.min(hLen - qLen, bestPos + step);
            for (int i = refineStart; i <= refineEnd; i++) {
                double sim = similarity(haystack.substring(i, i + qLen), normQuote);
                if (sim > bestSim) {
                    bestSim = sim;
                    bestPos = i;
                }
            }
        }

        // 在最佳窗口附近微调窗口长度（±3 字符）以处理少量增删字
        int bestStart = bestPos;
        int bestEnd = bestPos + qLen;
        for (int deltaLen = -3; deltaLen <= 3; deltaLen++) {
            int winLen = qLen + deltaLen;
            if (winLen < MIN_NORMALIZED_QUOTE_LEN || bestPos + winLen > hLen) {
                continue;
            }
            double sim = similarity(haystack.substring(bestPos, bestPos + winLen), normQuote);
            if (sim > bestSim) {
                bestSim = sim;
                bestEnd = bestPos + winLen;
            }
        }

        if (bestSim >= SIMILARITY_THRESHOLD) {
            int[] rawRange = mapNormalizedRange(normSource, bestStart, bestEnd);
            String realQuote = source.text().substring(rawRange[0], rawRange[1]);
            Integer docStart = source.docBaseOffset() != null ? source.docBaseOffset() + rawRange[0] : rawRange[0];
            Integer docEnd = source.docBaseOffset() != null ? source.docBaseOffset() + rawRange[1] : rawRange[1];
            return new VerificationResult(true, roundScore(bestSim), realQuote, docStart, docEnd, "模糊回读自动修正引用", source.chunkId());
        }
        return new VerificationResult(false, roundScore(Math.max(0.0, bestSim)), null, null, null, null);
    }

    private Evidence mergeVerifiedEvidence(Evidence original, VerificationResult vr) {
        Long effectiveChunkId = vr.matchedChunkId() != null ? vr.matchedChunkId() : original.chunkId();
        return new Evidence(
                effectiveChunkId,
                original.filePath(),
                vr.correctedQuote(),
                vr.charStart(),
                vr.charEnd(),
                vr.similarityScore());
    }

    private Evidence stripFakeQuote(Evidence original, double score) {
        if (original == null) {
            return new Evidence(null, null, null, null, null, roundScore(score));
        }
        return new Evidence(
                original.chunkId(),
                original.filePath(),
                null,
                null,
                null,
                roundScore(score));
    }

    static NormalizedText normalize(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        int[] indices = new int[input.length()];
        int count = 0;

        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (Character.isWhitespace(ch) || STRIPPED_MD_CHARS.contains(ch)) {
                continue;
            }
            char normalized = normalizeChar(ch);
            sb.append(normalized);
            indices[count++] = i;
        }
        int[] trimmedIndices = new int[count];
        System.arraycopy(indices, 0, trimmedIndices, 0, count);
        return new NormalizedText(sb.toString(), trimmedIndices);
    }

    private static char normalizeChar(char ch) {
        // 全角 ASCII 转半角
        if (ch >= 0xFF01 && ch <= 0xFF5E) {
            ch = (char) (ch - 0xFEE0);
        }
        return switch (ch) {
            case '，' -> ',';
            case '。' -> '.';
            case '：' -> ':';
            case '；' -> ';';
            case '（' -> '(';
            case '）' -> ')';
            case '“', '”' -> '"';
            case '‘', '’' -> '\'';
            case '！' -> '!';
            case '？' -> '?';
            default -> Character.toLowerCase(ch);
        };
    }

    private int[] mapNormalizedRange(NormalizedText normText, int normStart, int normEndExclusive) {
        int rawStart = normText.origIndices()[normStart];
        int rawEnd = normText.origIndices()[normEndExclusive - 1] + 1;
        return new int[]{rawStart, rawEnd};
    }

    static double similarity(String a, String b) {
        int maxLen = Math.max(a.length(), b.length());
        if (maxLen == 0) {
            return 1.0;
        }
        int dist = levenshteinDistance(a, b);
        return 1.0 - (double) dist / maxLen;
    }

    private static int levenshteinDistance(String s1, String s2) {
        int m = s1.length();
        int n = s2.length();
        if (m < n) {
            return levenshteinDistance(s2, s1);
        }
        int[] prev = new int[n + 1];
        int[] curr = new int[n + 1];
        for (int j = 0; j <= n; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= m; i++) {
            curr[0] = i;
            char c1 = s1.charAt(i - 1);
            for (int j = 1; j <= n; j++) {
                int cost = (c1 == s2.charAt(j - 1)) ? 0 : 1;
                curr[j] = Math.min(
                        Math.min(curr[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[n];
    }

    private double roundScore(double score) {
        return Math.round(score * 10000.0) / 10000.0;
    }

    private record CandidateSource(String text, Integer docBaseOffset, Long chunkId) {
    }

    record NormalizedText(String normalized, int[] origIndices) {
    }
}
