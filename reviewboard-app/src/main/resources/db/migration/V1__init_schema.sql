-- 1. 评审任务主表（使用 (doc_hash, run_version) 联合唯一索引，支持 force=true 重跑对比）
CREATE TABLE IF NOT EXISTS review_task (
    id                 BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '任务ID',
    doc_name           VARCHAR(255)   NOT NULL COMMENT '文档名称',
    doc_hash           CHAR(64)       NOT NULL COMMENT 'SHA-256 内容哈希',
    run_version        INT            NOT NULL DEFAULT 1 COMMENT '运行版本号，重跑时递增',
    run_mode           VARCHAR(20)    NOT NULL DEFAULT 'DOC_ONLY' COMMENT 'DOC_ONLY / DOC_WITH_REPO',
    repo_path          VARCHAR(500)   NULL COMMENT '关联本地Git仓库路径',
    status             VARCHAR(20)    NOT NULL COMMENT 'PENDING / RUNNING / DEGRADED_DONE / DONE / FAILED',
    current_stage      VARCHAR(20)    NULL COMMENT '当前阶段 S1_PARSE ~ S6_RENDER',
    canonical_entities JSON           NULL COMMENT 'S1 抽取的标准实体词表 JSON',
    total_tokens       INT            NOT NULL DEFAULT 0 COMMENT '总 Token 消耗',
    cost_yuan          DECIMAL(10, 4) NOT NULL DEFAULT 0.0000 COMMENT '估算成本(元)',
    degrade_notes      TEXT           NULL COMMENT '降级说明（如某角色超时或触发SoftLimit跳过质询）',
    report_markdown    LONGTEXT       NULL COMMENT '最终渲染的Markdown评审报告',
    created_at         DATETIME       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at        DATETIME       NULL,
    UNIQUE KEY uk_hash_version (doc_hash, run_version),
    KEY idx_status_created (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='评审任务主表';

-- 2. 文档分块表（持久化原文与层级路径，任务重放时可直接加载至 InMemoryEmbeddingStore）
CREATE TABLE IF NOT EXISTS doc_chunk (
    id             BIGINT PRIMARY KEY AUTO_INCREMENT COMMENT '分块ID',
    task_id        BIGINT       NOT NULL COMMENT '关联任务ID',
    seq            INT          NOT NULL COMMENT '分块序号',
    heading_path   VARCHAR(500) NULL COMMENT '父级标题层级路径(如 "6. 核心流程 > 6.2 异步预订")',
    content        TEXT         NOT NULL COMMENT '分块原文内容',
    embedding_json JSON         NULL COMMENT '可选缓存的向量浮点数组，用于免重算回放',
    char_start     INT          NOT NULL COMMENT '原文起始字符偏移',
    char_end       INT          NOT NULL COMMENT '原文结束字符偏移',
    KEY idx_task_seq (task_id, seq)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='文档结构化分块表';

-- 3. 评审发现表（绑定标准实体锚点 entity_id）
CREATE TABLE IF NOT EXISTS review_finding (
    id                BIGINT PRIMARY KEY AUTO_INCREMENT,
    task_id           BIGINT        NOT NULL COMMENT '关联任务ID',
    role              VARCHAR(30)   NOT NULL COMMENT 'ARCH / SECURITY / PERF / TEST',
    entity_id         VARCHAR(30)   NOT NULL COMMENT '关联 canonical_entities 中的标准实体ID',
    raw_severity      VARCHAR(20)   NOT NULL COMMENT '校验前原始严重级',
    final_severity    VARCHAR(20)   NOT NULL COMMENT '经证据校验降级后的最终严重级',
    claim             VARCHAR(1000) NOT NULL COMMENT '核心论断',
    rationale         TEXT          NULL COMMENT '详细分析理由',
    suggestion        TEXT          NULL COMMENT '修改建议',
    evidence          JSON          NULL COMMENT '包含 chunkId/filePath, quote, similarityScore',
    evidence_verified TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '证据是否通过回读校验(1-通过, 0-未通过)',
    confidence        DECIMAL(3, 2) NULL COMMENT '自评置信度 0.00~1.00',
    created_at        DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_task_entity (task_id, entity_id),
    KEY idx_task_role (task_id, role)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='评审发现明细表';

-- 4. 冲突识别与质询收敛表
CREATE TABLE IF NOT EXISTS review_conflict (
    id             BIGINT PRIMARY KEY AUTO_INCREMENT,
    task_id        BIGINT      NOT NULL COMMENT '关联任务ID',
    entity_id      VARCHAR(30) NOT NULL COMMENT '冲突所属标准实体ID',
    finding_a_id   BIGINT      NOT NULL COMMENT '冲突方A的finding_id',
    finding_b_id   BIGINT      NOT NULL COMMENT '冲突方B的finding_id',
    relation       VARCHAR(20) NOT NULL COMMENT 'DUPLICATE / COMPLEMENT / CONTRADICT',
    judge_reason   TEXT        NULL COMMENT '关系判定理由',
    res_status     VARCHAR(20) NULL COMMENT 'RESOLVED_A / RESOLVED_B / COMPROMISE / UNRESOLVED',
    debate_summary JSON        NULL COMMENT '双方单轮质询反驳记录与最终裁决结论',
    created_at     DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_task_id (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='跨角色冲突与质询收敛表';

-- 5. LLM 与工具调用可观测埋点表
CREATE TABLE IF NOT EXISTS llm_telemetry_log (
    id               BIGINT PRIMARY KEY AUTO_INCREMENT,
    task_id          BIGINT      NOT NULL COMMENT '关联任务ID',
    role             VARCHAR(30) NULL COMMENT '调用角色',
    stage            VARCHAR(20) NOT NULL COMMENT 'S1_ENTITY / S2_REVIEW / S4_JUDGE / S5_CHALLENGE / S6_SUMMARY',
    model_name       VARCHAR(50) NOT NULL COMMENT '模型名称',
    prompt_tokens    INT         NOT NULL DEFAULT 0,
    output_tokens    INT         NOT NULL DEFAULT 0,
    tool_calls_count INT         NOT NULL DEFAULT 0,
    latency_ms       INT         NOT NULL DEFAULT 0,
    status           VARCHAR(20) NOT NULL COMMENT 'SUCCESS / TIMEOUT / ERROR',
    created_at       DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_task_stage (task_id, stage)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='LLM与工具调用埋点表';
