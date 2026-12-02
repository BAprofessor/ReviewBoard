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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * S6 阶段渲染器：使用并查集归并 DUPLICATE 跨角色共识发现，并生成结构化 Markdown 评审报告。
 */
@Component
public class MarkdownReportRenderer {

    public String render(ReportContext ctx) {
        List<ReviewFinding> rawFindings = ctx.findings() == null ? List.of() : ctx.findings();
        List<ConflictPairResult> allConflicts = ctx.conflicts() == null ? List.of() : ctx.conflicts();

        List<MergedFinding> merged = mergeDuplicates(rawFindings, allConflicts);
        Map<String, String> entityNames = buildEntityNameMap(ctx.entities());

        long verifiedCount = rawFindings.stream().filter(ReviewFinding::evidenceVerified).count();
        String verifyRate = rawFindings.isEmpty()
                ? "N/A"
                : String.format("%.1f%% (%d/%d)", verifiedCount * 100.0 / rawFindings.size(), verifiedCount, rawFindings.size());

        List<ConflictPairResult> contradicts = allConflicts.stream()
                .filter(c -> c.verdict() != null && c.verdict().relation() == ConflictRelation.CONTRADICT)
                .sorted(Comparator.comparingInt(c -> c.resolutionStatus() == ResolutionStatus.UNRESOLVED ? 0 : 1))
                .toList();

        List<MergedFinding> blockers = filterAndSortBySeverity(merged, Severity.BLOCKER);
        List<MergedFinding> suggestions = filterAndSortBySeverity(merged, Severity.SUGGESTION);
        List<MergedFinding> infos = filterAndSortBySeverity(merged, Severity.INFO);

        StringBuilder md = new StringBuilder();
        md.append("# ReviewBoard 技术方案评审报告\n\n");
        md.append("| 项目维度 | 详情 |\n");
        md.append("| :--- | :--- |\n");
        md.append("| **文档名称** | ").append(escapeTableCell(ctx.docName())).append(" |\n");
        md.append("| **任务 ID / 版本** | #").append(ctx.taskId()).append(" (v").append(ctx.runVersion()).append(") |\n");
        md.append("| **评审模式** | `").append(ctx.runMode().name()).append("`")
                .append(ctx.repoPath() != null && !ctx.repoPath().isBlank() ? " (`" + ctx.repoPath() + "`)" : "")
                .append(" |\n");
        md.append("| **发现统计** | 原始 ").append(rawFindings.size()).append(" 条 → 共识去重后 ")
                .append(merged.size()).append(" 条（BLOCKER: ").append(blockers.size())
                .append(" / SUGGESTION: ").append(suggestions.size())
                .append(" / INFO: ").append(infos.size()).append("） |\n");
        md.append("| **证据回读校验率** | ").append(verifyRate).append(" |\n");
        md.append("| **跨角色冲突 / 互斥分歧** | ").append(allConflicts.size()).append(" 对关系 / ")
                .append(contradicts.size()).append(" 项互斥质询 |\n");
        md.append("| **Token 消耗** | ").append(ctx.totalTokens()).append(" tokens |\n\n");

        if (ctx.challengeSkipped() || (ctx.degradeNotes() != null && !ctx.degradeNotes().isEmpty())) {
            md.append("> **⚠️ 降级与预算保护说明**\n");
            boolean hasSoftLimitNote = ctx.degradeNotes() != null && ctx.degradeNotes().stream()
                    .filter(n -> n != null && !n.isBlank())
                    .anyMatch(n -> n.contains("Soft Limit") || n.contains("跳过冲突") || n.contains("跳过 S4/S5"));
            if (ctx.challengeSkipped() && !hasSoftLimitNote) {
                md.append("> - 已触发预算保护降级：本次报告跳过 S4/S5 冲突质询阶段。\n");
            }
            if (ctx.degradeNotes() != null) {
                for (String note : ctx.degradeNotes()) {
                    if (note != null && !note.isBlank()) {
                        md.append("> - ").append(note.trim()).append('\n');
                    }
                }
            }
            md.append('\n');
        }

        md.append("## 1. 核心架构分歧与交叉质询纪要\n\n");
        if (contradicts.isEmpty()) {
            md.append("本次评审未发现需要拍板的跨角色互斥分歧。\n\n");
        } else {
            for (int i = 0; i < contradicts.size(); i++) {
                appendConflictSection(md, i + 1, contradicts.get(i), entityNames);
            }
        }

        md.append("## 2. 阻断项（BLOCKER）\n\n");
        appendFindingsSection(md, blockers, entityNames, "无阻断级缺陷。");

        md.append("## 3. 改进建议（SUGGESTION）\n\n");
        appendFindingsSection(md, suggestions, entityNames, "无建议级条目。");

        md.append("## 4. 附录：提示项（INFO）与标准实体词表\n\n");
        if (infos.isEmpty()) {
            md.append("暂无附录提示项。\n\n");
        } else {
            appendFindingsSection(md, infos, entityNames, "");
        }

        md.append("### 标准实体词表（Canonical Entity Registry）\n\n");
        if (ctx.entities() == null || ctx.entities().isEmpty()) {
            md.append("无标准实体记录。\n");
        } else {
            md.append("| 实体 ID | 规范名称 | 别名 / 关联对象 |\n");
            md.append("| :--- | :--- | :--- |\n");
            for (CanonicalEntity entity : ctx.entities()) {
                String aliases = entity.aliases() == null ? "" : String.join(", ", entity.aliases());
                md.append("| `").append(entity.entityId()).append("` | ")
                        .append(escapeTableCell(entity.name())).append(" | ")
                        .append(escapeTableCell(aliases)).append(" |\n");
            }
        }
        return md.toString();
    }

    List<MergedFinding> mergeDuplicates(List<ReviewFinding> findings, List<ConflictPairResult> conflicts) {
        int n = findings.size();
        if (n == 0) {
            return List.of();
        }
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }

        Map<Long, Integer> indexById = new HashMap<>();
        Map<ReviewFinding, Integer> indexByIdentity = new HashMap<>();
        for (int i = 0; i < n; i++) {
            ReviewFinding f = findings.get(i);
            if (f.id() != null) {
                indexById.put(f.id(), i);
            }
            indexByIdentity.put(f, i);
        }

        for (ConflictPairResult pair : conflicts) {
            if (pair.verdict() == null || pair.verdict().relation() != ConflictRelation.DUPLICATE) {
                continue;
            }
            Integer idxA = resolveIndex(pair.findingA(), indexById, indexByIdentity);
            Integer idxB = resolveIndex(pair.findingB(), indexById, indexByIdentity);
            if (idxA != null && idxB != null) {
                union(parent, idxA, idxB);
            }
        }

        Map<Integer, List<ReviewFinding>> groups = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int root = find(parent, i);
            groups.computeIfAbsent(root, k -> new ArrayList<>()).add(findings.get(i));
        }

        List<MergedFinding> merged = new ArrayList<>(groups.size());
        for (List<ReviewFinding> group : groups.values()) {
            group.sort(Comparator
                    .comparing((ReviewFinding f) -> !f.evidenceVerified())
                    .thenComparingInt(f -> severityWeight(f.finalSeverity()))
                    .thenComparing(Comparator.comparingDouble(ReviewFinding::confidence).reversed())
                    .thenComparingInt(f -> f.rationale() == null ? 0 : -f.rationale().length()));
            ReviewFinding primary = group.get(0);
            Set<ReviewRole> roles = new LinkedHashSet<>();
            for (ReviewFinding item : group) {
                roles.add(item.role());
            }
            List<ReviewRole> supportingRoles = List.copyOf(roles);
            merged.add(new MergedFinding(primary, supportingRoles, supportingRoles.size() >= 2));
        }
        return merged;
    }

    private Integer resolveIndex(
            ReviewFinding target,
            Map<Long, Integer> indexById,
            Map<ReviewFinding, Integer> indexByIdentity) {
        if (target == null) {
            return null;
        }
        if (target.id() != null && indexById.containsKey(target.id())) {
            return indexById.get(target.id());
        }
        return indexByIdentity.get(target);
    }

    private int find(int[] parent, int x) {
        while (parent[x] != x) {
            parent[x] = parent[parent[x]];
            x = parent[x];
        }
        return x;
    }

    private void union(int[] parent, int a, int b) {
        int ra = find(parent, a);
        int rb = find(parent, b);
        if (ra != rb) {
            parent[rb] = ra;
        }
    }

    private List<MergedFinding> filterAndSortBySeverity(List<MergedFinding> merged, Severity target) {
        return merged.stream()
                .filter(m -> m.primary().finalSeverity() == target)
                .sorted(Comparator
                        .comparing((MergedFinding m) -> !m.crossRoleConsensus())
                        .thenComparing(m -> !m.primary().evidenceVerified())
                        .thenComparing(Comparator.comparingDouble((MergedFinding m) -> m.primary().confidence()).reversed()))
                .toList();
    }

    private void appendConflictSection(
            StringBuilder md,
            int index,
            ConflictPairResult conflict,
            Map<String, String> entityNames) {
        String entityLabel = formatEntityLabel(conflict.entityId(), entityNames);
        String status = conflict.resolutionStatus() != null ? conflict.resolutionStatus().name() : "UNRESOLVED";
        md.append("### 分歧 #").append(index).append(" · ").append(entityLabel)
                .append("（裁决状态：`").append(status).append("`）\n\n");
        md.append("- **冲突判定依据**：").append(conflict.verdict().reason()).append('\n');
        md.append("- **A 方（").append(conflict.findingA().role().name()).append("）论断**：")
                .append(conflict.findingA().claim()).append('\n');
        md.append("- **B 方（").append(conflict.findingB().role().name()).append("）论断**：")
                .append(conflict.findingB().claim()).append('\n');

        DebateRecord debate = conflict.debateRecord();
        if (debate != null) {
            md.append("- **A 方单轮质询回应**：").append(debate.roleAResponse()).append('\n');
            md.append("- **B 方单轮质询回应**：").append(debate.roleBResponse()).append('\n');
            md.append("- **最终裁决结论**：").append(debate.arbitrationSummary()).append('\n');
            md.append("- **建议落地方案**：").append(debate.recommendedAction()).append('\n');
        }
        md.append('\n');
    }

    private void appendFindingsSection(
            StringBuilder md,
            List<MergedFinding> items,
            Map<String, String> entityNames,
            String emptyMessage) {
        if (items.isEmpty()) {
            if (!emptyMessage.isEmpty()) {
                md.append(emptyMessage).append("\n\n");
            }
            return;
        }
        for (int i = 0; i < items.size(); i++) {
            MergedFinding item = items.get(i);
            ReviewFinding f = item.primary();
            String roleNames = item.supportingRoles().stream()
                    .map(ReviewRole::name)
                    .collect(Collectors.joining("、"));
            String consensusTag = item.crossRoleConsensus() ? "（交叉共识）" : "";
            String entityLabel = formatEntityLabel(f.entityId(), entityNames);

            md.append("### ").append(i + 1).append(". [").append(f.finalSeverity().name()).append("] ")
                    .append(f.claim()).append('\n');
            md.append("- **关联实体**：").append(entityLabel)
                    .append(" | **提出角色**：").append(roleNames).append(consensusTag)
                    .append(" | **置信度**：").append(String.format("%.2f", f.confidence()));
            if (f.rawSeverity() != f.finalSeverity()) {
                md.append(" | **原始严重度**：`").append(f.rawSeverity().name()).append("`（已降级）");
            }
            md.append('\n');

            if (f.verificationNote() != null && !f.verificationNote().isBlank()) {
                md.append("- **证据核验说明**：").append(f.verificationNote()).append('\n');
            }
            if (f.rationale() != null && !f.rationale().isBlank()) {
                md.append("- **问题分析**：").append(f.rationale()).append('\n');
            }
            if (f.suggestion() != null && !f.suggestion().isBlank()) {
                md.append("- **修改建议**：").append(f.suggestion()).append('\n');
            }
            Evidence ev = f.evidence();
            if (ev != null) {
                md.append("- **取证定位**：");
                if (ev.chunkId() != null) {
                    md.append("`chunkId=").append(ev.chunkId()).append("`");
                }
                if (ev.filePath() != null && !ev.filePath().isBlank()) {
                    md.append(" `filePath=").append(ev.filePath()).append("`");
                }
                if (ev.charStart() != null && ev.charEnd() != null) {
                    md.append(" `[chars ").append(ev.charStart()).append("..").append(ev.charEnd()).append("]`");
                }
                if (ev.similarityScore() != null) {
                    md.append(" (匹配度=").append(String.format("%.2f", ev.similarityScore())).append(")");
                }
                if (ev.quote() != null && !ev.quote().isBlank()) {
                    md.append("\n  > ").append(ev.quote().replace("\n", " "));
                }
                md.append('\n');
            }
            md.append('\n');
        }
    }

    private Map<String, String> buildEntityNameMap(List<CanonicalEntity> entities) {
        Map<String, String> map = new LinkedHashMap<>();
        if (entities != null) {
            for (CanonicalEntity entity : entities) {
                map.put(entity.entityId(), entity.name());
            }
        }
        return map;
    }

    private String formatEntityLabel(String entityId, Map<String, String> entityNames) {
        if (entityId == null || entityId.isBlank()) {
            return "`ENT_GLOBAL`";
        }
        String name = entityNames.get(entityId);
        return name == null ? "`" + entityId + "`" : "`" + entityId + "` " + name;
    }

    private int severityWeight(Severity severity) {
        return switch (severity) {
            case BLOCKER -> 0;
            case SUGGESTION -> 1;
            case INFO -> 2;
        };
    }

    private String escapeTableCell(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("|", "\\|").replace("\n", " ");
    }
}
