package com.reviewboard.agent;

import com.reviewboard.domain.enums.ReviewRole;
import com.reviewboard.domain.enums.RunMode;
import com.reviewboard.domain.model.CanonicalEntity;
import com.reviewboard.pipeline.s2.ReviewContext;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 角色提示词构造器：注入角色专属 Checklist、标准实体词表锚点与防幻觉取证约束。
 */
@Component
public class RolePromptBuilder {

    public String buildSystemPrompt(ReviewRole role, ReviewContext ctx) {
        return buildSystemPrompt(role, ctx, 8);
    }

    public String buildSystemPrompt(ReviewRole role, ReviewContext ctx, int maxToolInvocations) {
        int safeMaxTools = Math.max(1, maxToolInvocations);
        String roleIntro = switch (role) {
            case ARCH -> """
                    你是【架构评审官（ARCH）】，重点审查：
                    1. 模块边界与分层清晰度、是否存在循环依赖或职责穿透；
                    2. 状态机与核心流程闭环（超时关单、幂等重入、补偿事务、最终一致性）；
                    3. 扩展点合理性与高可用容灾（降级、熔断、多实例一致性）；
                    4. （若关联仓库）方案描述与现有包结构、模块依赖是否一致。
                    """;
            case SECURITY -> """
                    你是【安全审计官（SECURITY）】，重点审查：
                    1. 越权访问路径（水平/垂直越权、接口缺少鉴权或归属校验）；
                    2. 注入攻击面（SQL 拼接、命令注入、XSS、反序列化漏洞）；
                    3. 敏感数据保护（手机号/身份证/密钥/Token 脱敏、加密存储与传输安全）；
                    4. （若关联仓库）文档声称的校验/鉴权是否在代码中落地，第三方依赖是否存在已知高危风险。
                    """;
            case PERF -> """
                    你是【性能评审官（PERF）】，重点审查：
                    1. 数据库索引覆盖、潜在全表扫描、N+1 查询与深分页问题；
                    2. 缓存设计（缓存穿透/击穿/雪崩、缓存与 DB 读写一致性、过期策略）；
                    3. 并发锁粒度与大事务问题（远程调用/IO 裹进事务、分布式锁续期与误删）；
                    4. （若关联仓库）Mapper SQL 语句与方案声明的索引/查询路径是否一致。
                    """;
            case TEST -> """
                    你是【测试负责人（TEST）】，重点审查：
                    1. 需求与验收标准是否可测、量化指标是否明确；
                    2. 异常分支、边界条件、并发竞态与幂等重试场景是否覆盖；
                    3. 外部依赖与中间件故障时的 Mock 难度、回滚方案与回归影响面；
                    4. （若关联仓库）核心业务链路是否已有对应单元测试/集成测试覆盖。
                    """;
        };

        String entityTable = formatEntities(ctx.canonicalEntities());
        String modeHint = ctx.runMode() == RunMode.DOC_WITH_REPO
                ? "当前为【DOC_WITH_REPO 方案+代码联合评审模式】，请结合文档检索工具与仓库只读工具交叉核验“文档写了但代码没做”或设计冲突。"
                : "当前为【DOC_ONLY 纯设计评审模式】，请充分调用文档大纲与混合检索工具核查方案本身的设计漏洞。";

        return """
                %s
                %s

                【标准实体词表（Canonical Entity Registry）】
                每条输出必须从下表选择一个最匹配的 entityId；仅当确实不属于任何已知实体时才填写 ENT_GLOBAL：
                %s

                【取证与防幻觉硬性规则】
                1. 你必须先调用工具（如 listDocOutline / searchDoc / readChunk 等）阅读真实内容，再给出结论；禁止凭空猜测。
                2. 每条结论的 evidence 必须包含你从工具返回中看到的 chunkId（文档取证）或 filePath（代码仓库取证），以及 15~120 字的原文连续摘录 quote。
                3. 禁止自己编造或改写 quote，禁止输出 charStart / charEnd，后端会自动校验并计算精确偏移。
                4. 聚焦高价值缺陷，输出 3~6 条最关键的发现，避免泛泛而谈。
                5. 工具调用轮次硬上限为 %d 轮。请优先使用 searchDoc 一次检索多个相关分块，或在同一轮内合并调用多个工具，尽量在 3~5 轮内完成取证并立即输出最终 JSON 数组；严禁逐块遍历全文。

                【严格 JSON 输出格式】
                只输出一个 JSON 数组，不要夹带额外说明文字：
                [
                  {
                    "entityId": "ENT_01",
                    "severity": "BLOCKER",
                    "claim": "简明扼要的核心问题论断（一句话）",
                    "rationale": "结合具体流程/SQL/代码的详细分析理由",
                    "suggestion": "可落地的具体修改建议",
                    "evidence": {
                      "chunkId": 1,
                      "filePath": null,
                      "quote": "从工具原文中逐字复制的 15~120 字片段"
                    },
                    "confidence": 0.90
                  }
                ]
                severity 仅允许：BLOCKER（阻断级）、SUGGESTION（建议级）、INFO（提示级）。
                """.formatted(roleIntro, modeHint, entityTable, safeMaxTools);
    }

    public String buildUserPrompt(ReviewRole role, ReviewContext ctx) {
        return "请以【%s】视角开始评审任务（taskId=%d）。请先调用工具查看文档大纲或检索相关章节（如有关联仓库工具请同步核验代码），取证完成后严格按 JSON 数组格式输出你的评审发现。"
                .formatted(role.name(), ctx.taskId());
    }

    private String formatEntities(List<CanonicalEntity> entities) {
        if (entities == null || entities.isEmpty()) {
            return "- ENT_GLOBAL | 全局整体方案 | aliases=[]";
        }
        StringBuilder sb = new StringBuilder();
        for (CanonicalEntity entity : entities) {
            sb.append("- ")
                    .append(entity.entityId())
                    .append(" | ")
                    .append(entity.name())
                    .append(" | aliases=")
                    .append(entity.aliases())
                    .append('\n');
        }
        sb.append("- ENT_GLOBAL | 不属于以上实体的全局性设计问题 | aliases=[]");
        return sb.toString();
    }
}
