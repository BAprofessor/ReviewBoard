package com.reviewboard.eval;

import com.reviewboard.api.dto.ReviewConflictResponse;
import com.reviewboard.api.dto.ReviewFindingResponse;
import com.reviewboard.conflict.DebateRecord;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 金标评测指标计算器：计算 Recall、Precision、伪造引用幻觉率（含 S3 丢弃项）、跨角色冲突检出率与平均耗时/Token。
 */
public class EvalMetricsCalculator {

    public EvalCaseOutcome evaluate(
            GoldenCase goldenCase,
            List<ReviewFindingResponse> findings,
            List<ReviewConflictResponse> conflicts,
            long latencyMs,
            int totalTokens) {
        return evaluate(goldenCase, findings, conflicts, 0, latencyMs, totalTokens);
    }

    public EvalCaseOutcome evaluate(
            GoldenCase goldenCase,
            List<ReviewFindingResponse> findings,
            List<ReviewConflictResponse> conflicts,
            int droppedHallucinatedCount,
            long latencyMs,
            int totalTokens) {
        List<ReviewFindingResponse> safeFindings = findings == null ? List.of() : findings;
        List<ReviewConflictResponse> safeConflicts = conflicts == null ? List.of() : conflicts;
        List<GoldenDefect> expectedDefects = goldenCase.expectedDefects() == null ? List.of() : goldenCase.expectedDefects();
        List<GoldenConflict> expectedConflicts = goldenCase.expectedConflicts() == null ? List.of() : goldenCase.expectedConflicts();

        Set<Integer> matchedFindingIndices = new HashSet<>();
        int matchedDefectCount = 0;

        for (GoldenDefect defect : expectedDefects) {
            boolean defectHit = false;
            for (int i = 0; i < safeFindings.size(); i++) {
                if (matchesDefect(safeFindings.get(i), defect)) {
                    defectHit = true;
                    matchedFindingIndices.add(i);
                }
            }
            if (defectHit) {
                matchedDefectCount++;
            }
        }

        int unverifiedKeptCount = (int) safeFindings.stream()
                .filter(f -> !f.evidenceVerified())
                .count();
        int safeDropped = Math.max(0, droppedHallucinatedCount);
        int hallucinatedCount = unverifiedKeptCount + safeDropped;

        int detectedConflicts = 0;
        for (GoldenConflict expectedConflict : expectedConflicts) {
            boolean hit = safeConflicts.stream()
                    .filter(c -> "CONTRADICT".equalsIgnoreCase(c.relation()))
                    .anyMatch(c -> matchesConflict(c, expectedConflict));
            if (hit) {
                detectedConflicts++;
            }
        }

        return new EvalCaseOutcome(
                goldenCase.caseId(),
                goldenCase.title(),
                expectedDefects.size(),
                matchedDefectCount,
                safeFindings.size(),
                matchedFindingIndices.size(),
                hallucinatedCount,
                safeDropped,
                expectedConflicts.size(),
                detectedConflicts,
                Math.max(0L, latencyMs),
                Math.max(0, totalTokens));
    }

    public EvalSummary summarize(List<EvalCaseOutcome> outcomes) {
        if (outcomes == null || outcomes.isEmpty()) {
            return new EvalSummary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, List.of());
        }
        int totalExpectedDefects = 0;
        int totalMatchedDefects = 0;
        int totalFindings = 0;
        int totalMatchedFindings = 0;
        int totalHallucinated = 0;
        int totalDroppedHallucinated = 0;
        int totalExpectedConflicts = 0;
        int totalDetectedConflicts = 0;
        long totalLatency = 0L;
        long totalTokens = 0L;

        for (EvalCaseOutcome o : outcomes) {
            totalExpectedDefects += o.expectedDefectCount();
            totalMatchedDefects += o.matchedDefectCount();
            totalFindings += o.totalFindings();
            totalMatchedFindings += o.matchedFindings();
            totalHallucinated += o.hallucinatedFindings();
            totalDroppedHallucinated += Math.max(0, o.droppedHallucinatedFindings());
            totalExpectedConflicts += o.expectedConflictCount();
            totalDetectedConflicts += o.detectedConflictCount();
            totalLatency += o.latencyMs();
            totalTokens += o.totalTokens();
        }

        int totalEvaluatedFindings = totalFindings + totalDroppedHallucinated;
        double recall = totalExpectedDefects == 0 ? 1.0 : (double) totalMatchedDefects / totalExpectedDefects;
        double precision = totalFindings == 0 ? 0.0 : (double) totalMatchedFindings / totalFindings;
        double hallucination = totalEvaluatedFindings == 0 ? 0.0 : (double) totalHallucinated / totalEvaluatedFindings;
        double conflictRate = totalExpectedConflicts == 0 ? 1.0 : (double) totalDetectedConflicts / totalExpectedConflicts;
        int n = outcomes.size();

        return new EvalSummary(
                n,
                totalExpectedDefects,
                totalMatchedDefects,
                totalFindings,
                totalMatchedFindings,
                totalHallucinated,
                totalDroppedHallucinated,
                totalExpectedConflicts,
                totalDetectedConflicts,
                recall,
                precision,
                hallucination,
                conflictRate,
                (double) totalLatency / n,
                (double) totalTokens / n,
                List.copyOf(outcomes));
    }

    private boolean matchesDefect(ReviewFindingResponse finding, GoldenDefect defect) {
        if (defect.matchKeywords() == null || defect.matchKeywords().isEmpty()) {
            return false;
        }
        String text = (safe(finding.claim()) + " " + safe(finding.rationale()) + " " + safe(finding.suggestion()))
                .toLowerCase(Locale.ROOT);
        int hits = 0;
        for (String kw : defect.matchKeywords()) {
            if (kw != null && !kw.isBlank() && text.contains(kw.toLowerCase(Locale.ROOT))) {
                hits++;
            }
        }
        int requiredHits = Math.min(Math.max(1, defect.minKeywordHits()), defect.matchKeywords().size());
        return hits >= requiredHits;
    }

    private boolean matchesConflict(ReviewConflictResponse conflict, GoldenConflict expected) {
        if (expected.matchKeywords() == null || expected.matchKeywords().isEmpty()) {
            return false;
        }
        DebateRecord debate = conflict.debateSummary();
        StringBuilder sb = new StringBuilder(safe(conflict.judgeReason()));
        if (debate != null) {
            sb.append(' ').append(safe(debate.roleAResponse()))
                    .append(' ').append(safe(debate.roleBResponse()))
                    .append(' ').append(safe(debate.arbitrationSummary()))
                    .append(' ').append(safe(debate.recommendedAction()));
        }
        String text = sb.toString().toLowerCase(Locale.ROOT);
        int hits = 0;
        for (String kw : expected.matchKeywords()) {
            if (kw != null && !kw.isBlank() && text.contains(kw.toLowerCase(Locale.ROOT))) {
                hits++;
            }
        }
        return hits >= Math.min(2, expected.matchKeywords().size());
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }
}
