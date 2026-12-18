package com.reviewboard.report;

import com.reviewboard.conflict.ConflictPairResult;
import com.reviewboard.conflict.DebateRecord;
import com.reviewboard.domain.enums.ConflictRelation;
import com.reviewboard.domain.enums.ResolutionStatus;
import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.Severity;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.domain.model.Evidence;
import com.reviewboard.domain.model.ReviewFinding;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

@Component
public class MarkdownReportRenderer {

    public String render(ReportContext ctx) {
        List<ReviewFinding> rawFindings = ctx.findings() == null ? List.of() : ctx.findings();
        List<ConflictPairResult> allConflicts = ctx.conflicts() == null ? List.of() : ctx.conflicts();
        List<MergedFinding> merged = mergeDuplicates(rawFindings, allConflicts);

        Map<String, String> entityNames = new LinkedHashMap<>();
        if (ctx.entities() != null) ctx.entities().forEach(e -> entityNames.put(e.entityId(), e.name()));

        long verified = rawFindings.stream().filter(ReviewFinding::evidenceVerified).count();
        String verifyRate = rawFindings.isEmpty() ? "N/A"
                : String.format("%.1f%% (%d/%d)", verified * 100.0 / rawFindings.size(), verified, rawFindings.size());
        List<ConflictPairResult> contradicts = allConflicts.stream()
                .filter(c -> c.verdict() != null && c.verdict().relation() == ConflictRelation.CONTRADICT)
                .sorted(Comparator.comparingInt(c -> c.resolutionStatus() == ResolutionStatus.UNRESOLVED ? 0 : 1))
                .toList();
        List<MergedFinding> blockers = filterBySeverity(merged, Severity.BLOCKER);
        List<MergedFinding> suggestions = filterBySeverity(merged, Severity.SUGGESTION);
        List<MergedFinding> infos = filterBySeverity(merged, Severity.INFO);

        String repoSuffix = (ctx.repoPath() != null && !ctx.repoPath().isBlank()) ? " (`" + ctx.repoPath() + "`)" : "";
        StringBuilder md = new StringBuilder("""
                # ReviewBoard 技术方案评审报告

                | 项目维度 | 详情 |
                | :--- | :--- |
                | **文档名称** | %s |
                | **任务 ID / 版本** | #%d (v%d) |
                | **评审模式** | `%s`%s |
                | **发现统计** | 原始 %d 条 → 共识去重后 %d 条（BLOCKER: %d / SUGGESTION: %d / INFO: %d） |
                | **证据回读校验率** | %s |
                | **跨角色冲突 / 互斥分歧** | %d 对关系 / %d 项互斥质询 |
                | **Token 消耗** | %d tokens |

                """.formatted(
                escapeCell(ctx.docName()), ctx.taskId(), ctx.runVersion(), ctx.runMode().name(), repoSuffix,
                rawFindings.size(), merged.size(), blockers.size(), suggestions.size(), infos.size(),
                verifyRate, allConflicts.size(), contradicts.size(), ctx.totalTokens()));

        if (ctx.challengeSkipped() || (ctx.degradeNotes() != null && !ctx.degradeNotes().isEmpty())) {
            md.append("> **⚠️ 降级与预算保护说明**\n");
            List<String> notes = ctx.degradeNotes() == null ? List.of() : ctx.degradeNotes().stream()
                    .filter(n -> n != null && !n.isBlank()).map(String::trim).toList();
            boolean hasSoft = notes.stream().anyMatch(n -> n.contains("Soft Limit") || n.contains("跳过冲突") || n.contains("跳过 S4/S5"));
            if (ctx.challengeSkipped() && !hasSoft) md.append("> - 已触发预算保护降级：本次报告跳过 S4/S5 冲突质询阶段。\n");
            notes.forEach(n -> md.append("> - ").append(n).append('\n'));
            md.append('\n');
        }

        md.append("## 1. 核心架构分歧与交叉质询纪要\n\n");
        if (contradicts.isEmpty()) md.append("本次评审未发现需要拍板的跨角色互斥分歧。\n\n");
        else for (int i = 0; i < contradicts.size(); i++) appendConflict(md, i + 1, contradicts.get(i), entityNames);

        md.append("## 2. 阻断项（BLOCKER）\n\n");
        appendFindings(md, blockers, entityNames, "无阻断级缺陷。");
        md.append("## 3. 改进建议（SUGGESTION）\n\n");
        appendFindings(md, suggestions, entityNames, "无建议级条目。");
        md.append("## 4. 附录：提示项（INFO）与标准实体词表\n\n");
        appendFindings(md, infos, entityNames, "暂无附录提示项。");

        md.append("### 标准实体词表（Canonical Entity Registry）\n\n");
        if (ctx.entities() == null || ctx.entities().isEmpty()) {
            md.append("无标准实体记录。\n");
        } else {
            md.append("| 实体 ID | 规范名称 | 别名 / 关联对象 |\n| :--- | :--- | :--- |\n");
            for (CanonicalEntity e : ctx.entities()) {
                String aliases = e.aliases() == null ? "" : String.join(", ", e.aliases());
                md.append("| `").append(e.entityId()).append("` | ").append(escapeCell(e.name()))
                        .append(" | ").append(escapeCell(aliases)).append(" |\n");
            }
        }
        return md.toString();
    }

    List<MergedFinding> mergeDuplicates(List<ReviewFinding> findings, List<ConflictPairResult> conflicts) {
        int n = findings.size();
        if (n == 0) return List.of();
        int[] parent = new int[n];
        Map<Long, Integer> idxById = new HashMap<>();
        Map<ReviewFinding, Integer> idxByRef = new HashMap<>();
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            ReviewFinding f = findings.get(i);
            if (f.id() != null) idxById.put(f.id(), i);
            idxByRef.put(f, i);
        }

        for (ConflictPairResult pair : conflicts) {
            if (pair.verdict() == null || pair.verdict().relation() != ConflictRelation.DUPLICATE) continue;
            Integer a = resolveIdx(pair.findingA(), idxById, idxByRef);
            Integer b = resolveIdx(pair.findingB(), idxById, idxByRef);
            if (a != null && b != null) {
                int ra = find(parent, a), rb = find(parent, b);
                if (ra != rb) parent[rb] = ra;
            }
        }

        Map<Integer, List<ReviewFinding>> groups = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) groups.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(findings.get(i));

        return groups.values().stream().map(group -> {
            group.sort(Comparator.comparing((ReviewFinding f) -> !f.evidenceVerified())
                    .thenComparingInt(f -> f.finalSeverity().weight())
                    .thenComparing(Comparator.comparingDouble(ReviewFinding::confidence).reversed())
                    .thenComparingInt(f -> f.rationale() == null ? 0 : -f.rationale().length()));
            List<ReviewRole> roles = group.stream().map(ReviewFinding::role).distinct().toList();
            return new MergedFinding(group.get(0), roles, roles.size() >= 2);
        }).toList();
    }

    private Integer resolveIdx(ReviewFinding f, Map<Long, Integer> byId, Map<ReviewFinding, Integer> byRef) {
        if (f == null) return null;
        return (f.id() != null && byId.containsKey(f.id())) ? byId.get(f.id()) : byRef.get(f);
    }

    private int find(int[] parent, int x) {
        while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x]; }
        return x;
    }

    private List<MergedFinding> filterBySeverity(List<MergedFinding> merged, Severity target) {
        return merged.stream()
                .filter(m -> m.primary().finalSeverity() == target)
                .sorted(Comparator.comparing((MergedFinding m) -> !m.crossRoleConsensus())
                        .thenComparing(m -> !m.primary().evidenceVerified())
                        .thenComparing(Comparator.comparingDouble((MergedFinding m) -> m.primary().confidence()).reversed()))
                .toList();
    }

    private void appendConflict(StringBuilder md, int idx, ConflictPairResult c, Map<String, String> names) {
        String status = c.resolutionStatus() != null ? c.resolutionStatus().name() : "UNRESOLVED";
        md.append("""
                ### 分歧 #%d · %s（裁决状态：`%s`）

                - **冲突判定依据**：%s
                - **A 方（%s）论断**：%s
                - **B 方（%s）论断**：%s
                """.formatted(idx, formatEntity(c.entityId(), names), status, c.verdict().reason(),
                c.findingA().role().name(), c.findingA().claim(), c.findingB().role().name(), c.findingB().claim()));
        DebateRecord d = c.debateRecord();
        if (d != null) {
            md.append("""
                    - **A 方单轮质询回应**：%s
                    - **B 方单轮质询回应**：%s
                    - **最终裁决结论**：%s
                    - **建议落地方案**：%s
                    """.formatted(d.roleAResponse(), d.roleBResponse(), d.arbitrationSummary(), d.recommendedAction()));
        }
        md.append('\n');
    }

    private void appendFindings(StringBuilder md, List<MergedFinding> items, Map<String, String> names, String emptyMsg) {
        if (items.isEmpty()) {
            if (!emptyMsg.isEmpty()) md.append(emptyMsg).append("\n\n");
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            MergedFinding item = items.get(i);
            ReviewFinding f = item.primary();
            String roles = item.supportingRoles().stream().map(ReviewRole::name).collect(Collectors.joining("、"));
            md.append("### ").append(i + 1).append(". [").append(f.finalSeverity().name()).append("] ").append(f.claim()).append('\n')
                    .append("- **关联实体**：").append(formatEntity(f.entityId(), names))
                    .append(" | **提出角色**：").append(roles).append(item.crossRoleConsensus() ? "（交叉共识）" : "")
                    .append(" | **置信度**：").append(String.format("%.2f", f.confidence()));
            if (f.rawSeverity() != f.finalSeverity()) md.append(" | **原始严重度**：`").append(f.rawSeverity().name()).append("`（已降级）");
            md.append('\n');
            appendIfPresent(md, "证据核验说明", f.verificationNote());
            appendIfPresent(md, "问题分析", f.rationale());
            appendIfPresent(md, "修改建议", f.suggestion());
            Evidence ev = f.evidence();
            if (ev != null) {
                md.append("- **取证定位**：");
                if (ev.chunkId() != null) md.append("`chunkId=").append(ev.chunkId()).append("`");
                if (ev.filePath() != null && !ev.filePath().isBlank()) md.append(" `filePath=").append(ev.filePath()).append("`");
                if (ev.charStart() != null && ev.charEnd() != null) md.append(" `[chars ").append(ev.charStart()).append("..").append(ev.charEnd()).append("]`");
                if (ev.similarityScore() != null) md.append(" (匹配度=").append(String.format("%.2f", ev.similarityScore())).append(")");
                if (ev.quote() != null && !ev.quote().isBlank()) md.append("\n  > ").append(ev.quote().replace("\n", " "));
                md.append('\n');
            }
            md.append('\n');
        }
    }

    private void appendIfPresent(StringBuilder md, String label, String val) {
        if (val != null && !val.isBlank()) md.append("- **").append(label).append("**：").append(val).append('\n');
    }

    private String formatEntity(String id, Map<String, String> names) {
        if (id == null || id.isBlank()) return "`ENT_GLOBAL`";
        String name = names.get(id);
        return name == null ? "`" + id + "`" : "`" + id + "` " + name;
    }

    private String escapeCell(String v) { return v == null ? "" : v.replace("|", "\\|").replace("\n", " "); }
}
