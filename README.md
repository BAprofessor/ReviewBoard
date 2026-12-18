# ReviewBoard

> 一句话：让四个不同立场的 AI 角色对同一份技术方案各自取证评审，再用**确定性流水线**把它们的发现做证据回读、冲突聚类和单轮裁决，最终产出一份引用可定位、分歧有结论的评审报告。

`Java 21` · `Spring Boot 3.4` · `LangChain4j 1.24` · `MySQL 8` · `Flyway` · `MyBatis-Plus` · `Vue 3 + Vite`

输入一份 Markdown 技术设计方案（可选关联一个本地只读 Git 仓库做代码核验），输出 Markdown 评审报告。规模：87 个主 Java 类（`reviewboard-app` 77 + `reviewboard-eval` 10）、5 张表、13 个接口、19 个单元测试类（app 17 + eval 2）、10 份金标评测用例。

---

## 1. 要解决什么问题

技术方案评审的痛点是「视角不全」和「结论不可追踪」：架构、安全、性能、测试四个角度的意见往往分散在不同人手里，谁说了算没有定论；而让单个大模型做评审，会稳定地出现两类问题——**编造原文里没有的内容**（幻觉），以及**自相矛盾的结论**（同一段代码既说没校验又说校验了，无人裁决）。

这个项目把这两类问题当成一等公民来治理：

| 问题 | 治理手段 |
|---|---|
| 模型编造引用 | 每条发现必须带原文 `quote`，S3 拿 quote 回原文做两级匹配，对不上的降级或丢弃 |
| 角色之间结论冲突 | S4 按标准实体把发现聚到一起判定关系，互斥的送 S5 让双方各自反驳、仲裁模型裁决 |
| 重复发现淹没报告 | 同实体同结论的 `DUPLICATE` 用并查集合并成一条共识 |
| 成本失控 | Token 双阈值预算 + 每角色工具调用轮次上限 + 统一截止超时 |
| 评审过程黑盒 | SSE 实时推送阶段与四角色进度，全量 LLM/工具调用埋点落库 |

## 2. 为什么是「确定性流水线」而不是「让 Agent 自己编排」

这是本项目的核心设计取舍，也是和多数 Agent Demo 的区别：

- **可复现**：S1→S6 顺序固定，同一份输入走的是同一条链路，评测集才能做回归对比。自由编排的 Agent 每次走的路径不同，指标无法归因。
- **可观测**：每个阶段有明确入出参和耗时，出问题能定位到阶段而不是「模型这次没想明白」。
- **可降级**：预算耗尽跳过 S4/S5 仍能出报告；单角色失败只丢那一路发现，不影响整体。自由编排里一个环节崩掉通常整套崩掉。
- **把不确定性压到最小单元**：LLM 只负责「读材料、提发现、做判断」，流程控制、证据核验、合并去重全是确定性代码。代码能做的事不交给模型。

代价是灵活性：新增评审维度需要改流水线，而不是加一句提示词。这是有意的——评审结果的稳定性比扩展性重要。

## 3. 六阶段流水线

```mermaid
flowchart TD
    IN[设计文档 Markdown<br/>可选：本地代码仓] --> S1
    S1["S1 解析与实体抽取<br/>CommonMark AST 分块 · 混合检索索引 · ENT_01~ENT_20"] --> S2
    S2["S2 四角色并行取证<br/>虚拟线程 · 角色专属只读工具"] --> S3
    S3["S3 证据回读校验<br/>引用反查原文 · 严重度降级"] --> S4
    S4["S4 冲突聚类<br/>实体锚点分桶 · DUPLICATE/COMPLEMENT/CONTRADICT"] --> S5
    S5["S5 单轮交叉质询<br/>仅针对 CONTRADICT 对"] --> S6
    S6["S6 共识合并与渲染<br/>并查集去重 · Markdown 报告"] --> OUT[结构化评审报告]
```

| 阶段 | 做什么 | 关键实现 |
|---|---|---|
| **S1** | 基于 CommonMark AST 按标题层级分块落库（默认上限 1200 字、100 字重叠）；构建任务级内存混合索引，采用 `text-embedding-v4` 向量检索 + 关键词打分加权 RRF 融合（`0.65 / (60 + vecRank) + 0.35 / (60 + kwRank)`，构建或查询阶段 Embedding 不可用均自动降级为纯关键词）；正则预提取 + LLM 归并抽取标准实体词表 `ENT_01~ENT_20`（失败时兜底最多 15 个正则实体） | `pipeline/s1/MarkdownAstChunker`、`TaskHybridSearchIndex`、`CanonicalEntityExtractor` |
| **S2** | 四个角色并发评审，各自带证据引用产出结构化发现；角色间不共享上下文，单角色工具调用默认上限 8 轮，超限后走无工具优雅收口，避免互相污染与死循环 | `pipeline/s2/S2ParallelReviewService`、`agent/RoleReviewer` |
| **S3** | 同时覆盖**文档原文**（含相邻三块 `[chunk-1, chunk, chunk+1]` 防跨块截断）与**本地仓库源码**（经 `RepoPathSandbox.readTextFile` 读取）；每条发现的 `quote` 先做归一化精确子串匹配，失败再走滑动窗口 Levenshtein，相似度 ≥ **0.85** 视为命中并自动回算原文偏移修正引用；未通过者按严重度降级或丢弃（`BLOCKER→SUGGESTION`、`SUGGESTION→INFO`、`INFO` 丢弃并计数落库） | `verifier/SlidingWindowVerifier`、`S3VerifyResult` |
| **S4** | 按实体锚点分桶比对各角色发现，判定 `DUPLICATE` / `COMPLEMENT` / `CONTRADICT` 三态关系 | `conflict/ConflictClusterService` |
| **S5** | 只对 `CONTRADICT` 的互斥对，抽出精简摘要发回双方模型做**单轮**反驳，由仲裁模型裁成 `RESOLVED_A` / `RESOLVED_B` / `COMPROMISE` / `UNRESOLVED` | `conflict/CrossChallengeService`、`DebateRecord` |
| **S6** | `DUPLICATE` 关系用并查集合并成跨角色共识发现，渲染带原文定位的 Markdown 报告 | `report/MarkdownReportRenderer` |

## 4. 四角色与工具权限隔离

各角色的工具在**构建期静态装配**（`tool/RoleToolFactory`），不是运行期由模型自选，角色拿不到的路径压根不存在于它的工具集里：

| 角色 | 定位 | 专属工具 | 通用工具 |
|---|---|---|---|
| `ARCH` | 架构视角：分层、依赖方向、耦合 | `PackageStructureTool` | `DocSearchTool` |
| `SECURITY` | 安全视角：鉴权、注入、密钥、越权 | `CodeGrepTool`、`PomDepTool` | `DocSearchTool` |
| `PERF` | 性能视角：索引、N+1、锁与事务边界 | `MyBatisSqlTool` | `DocSearchTool` |
| `TEST` | 测试视角：覆盖盲区、断言有效性 | `TestScanTool` | `DocSearchTool` |

运行模式决定工具是否装配：`DOC_ONLY`（纯文档）时每个角色只有文档检索；`DOC_WITH_REPO` 时才额外挂载代码工具。

**只读沙箱四道防线**（`tool/RepoPathSandbox`）：拒绝绝对路径与 `C:` 形式盘符、`normalize()` 后校验未逃出仓库根、跟随符号链接后再校验真实路径、按文件名黑名单拦截 `.env` / `application-local.yml` / `*.key` / `*.pem` / `*.p12` / `*.jks` 等敏感文件。

## 5. 工程实现要点

- **虚拟线程并行与工具收口**：Java 21 `Executors.newVirtualThreadPerTaskExecutor()`，四角色各自阻塞在模型 API 上互不抢占平台线程；共享统一截止超时（`role-timeout-seconds`，默认 90s），单角色超时或异常自动隔离降级（`DEGRADED_DONE`）。单角色工具调用默认上限 8 轮（`maxSequentialToolsInvocations`），配套幻觉工具名纠正策略；触发轮次上限后通过 `finalizeWithoutTools()` 补齐未应答工具结果并以无工具模式强制收口产出 JSON。
- **Token 软硬双阈值预算**：基于 `AtomicInteger` 并发累加任务级 Token，默认配置 **0.8M / 1M**（`800,000 / 1,000,000`）双阈值。软阈值触发后跳过 S4/S5（保留 S1~S3 与 S6，保底产出降级报告）；硬阈值为检查点式熔断，在 S2 角色启动前、S4/S5 每对判定前阻断后续调用。阈值与用量随 SSE 实时上报。
- **任务级幂等复用**：提交时计算文档 SHA-256 哈希，若存在同哈希、同运行模式、同仓库路径的已完成任务且未传 `force=true`，直接复用历史结果；传 `force=true` 时递增 `runVersion` 重跑。
- **全链路可观测**：`ChatModelListener` 按角色与阶段采集每次模型调用的输入/输出 Token、耗时、工具调用次数与状态（`SUCCESS` / `TIMEOUT` / `ERROR`），落 `llm_telemetry_log` 表，前端 `ObservabilityPanel` 可逐条查看。
- **实时交互**：SSE 推送阶段切换、四角色进度、Token 水位；支持运行中取消（协作式 `checkCancelled` 标志，在每个阶段间检查）、按历史任务参数重跑、批量删除、两次评审结果对比（`CompareModal`）。
- **任务自愈**：`StaleTaskRecoveryRunner` 启动时回收上次进程残留的「运行中」任务，避免任务永久卡住。

## 6. 数据模型（5 张表，Flyway 管理）

| 表 | 作用 |
|---|---|
| `review_task` | 评审任务：模式、路径、状态、阶段、Token 用量 |
| `doc_chunk` | 文档分块：章节路径、序号、原文、字符偏移、可选缓存的向量 |
| `review_finding` | 评审发现：角色、严重度、原文引用与字符偏移、证据校验状态 |
| `review_conflict` | 冲突关系：双方发现、三态关系、质询裁决结果 |
| `llm_telemetry_log` | 调用埋点：模型、Token、耗时、工具调用明细 |

迁移脚本：`reviewboard-app/src/main/resources/db/migration/V1__init_schema.sql`、`V2__add_dropped_finding_count.sql`。

## 7. 接口

13 个端点，其中 12 个挂在 `/api/v1/reviews` 下：

| 类别 | 端点 |
|---|---|
| 任务 | `POST /`（同步）、`POST /async`（异步返回 `taskId`）、`GET /`、`GET /{taskId}`、`POST /{taskId}/cancel`、`DELETE /`（批量） |
| 过程数据 | `GET /{taskId}/events`（SSE）、`/chunks`、`/findings`、`/conflicts`、`/telemetry` |
| 结果 | `GET /{taskId}/report`（`text/markdown`） |
| 健康 | `GET /api/v1/health`（模型与预算配置摘要） |

## 8. 模块与目录

```
reviewboard-app/    核心后端：S1~S6 编排、四角色 Agent、只读沙箱、持久层、REST/SSE、CLI
├── pipeline/       s1 解析分块与检索索引 · s2 并行评审
├── agent/          统一角色接口 RoleReviewer + 提示词构建 + 发现解析
├── tool/           只读工具与路径沙箱（按角色静态装配）
├── verifier/       S3 滑动窗口证据校验
├── conflict/       S4 聚类判定 · S5 单轮质询
├── report/         S6 共识合并与 Markdown 渲染
├── orchestrator/   任务生命周期、阶段推进、SSE 事件、残留任务回收
└── infrastructure/ LLM 工厂、预算、埋点、持久层
reviewboard-eval/   Golden Dataset 评测：10 份金标用例 + Recall/Precision/幻觉率/冲突检出率
reviewboard-web/    Vue 3 工作台：Composer、ProgressTheater、DebateArena、ObservabilityPanel、CompareModal
```

## 9. 启动

环境：JDK 21+、Maven 3.9+、MySQL 8、Node 18+、OpenAI 兼容模型 API Key（默认走 DashScope `compatible-mode`）。

```bash
# 1. 建库
mysql -u root -p < reviewboard-app/src/main/resources/db/init-database.sql

# 2. 配密钥：环境变量或本地 profile
#    DASHSCOPE_API_KEY=sk-xxx  DB_PASSWORD=xxx
#    或复制 application-local.yml（已被 .gitignore 忽略）

# 3. 起后端（8083，Flyway 自动建表）
mvn -pl reviewboard-app spring-boot:run -Dspring-boot.run.profiles=local

# 4. 起前端（5173，自动代理 /api → 8083）
cd reviewboard-web && npm install && npm run dev
```

角色模型可在 `application-local.yml` 里按角色独立覆盖（例如给 `security` 换更强的模型，或给 `entity-extractor` 换更便宜的小模型）。`reviewboard-web` 也支持 `npm run build` 后由后端直接托管，单端口访问 8083。

CLI 单次运行（无 Web 容器）：

```bash
mvn -pl reviewboard-app spring-boot:run -Dspring-boot.run.profiles=local \
  "-Dspring-boot.run.arguments=--spring.main.web-application-type=none \
   --cli.doc=docs/design.md --cli.repo=. --cli.out=report.md"
```

## 10. 测试与评测

```bash
mvn clean test          # 19 个单元测试类，纯离线，不起 MySQL、不调模型
```

覆盖 S1 分块与实体抽取、混合检索、S2 并行降级、S3 校验阈值、S4 聚类、S5 质询、S6 渲染、沙箱拦截、工具工厂、预算阈值、埋点监听、SSE 推送、残留任务回收。

金标评测（先起后端，再跑 `reviewboard-eval`）：

```bash
mvn -pl reviewboard-eval exec:java -Dexec.mainClass=com.reviewboard.eval.HttpReviewBoardEvalRunner \
  "-Dexec.args=--base-url=http://localhost:8083 --out=eval-report.md"
# 如需快速冒烟，可加 --limit=3 只跑前 3 份用例
```

内置 10 份用例（覆盖高并发预订、支付对账、RBAC 重构、电商秒杀核销、开放平台 Webhook 网关、CDC-Kafka-ES 实时同步、分库分表双写迁移、IM 万人群聊、文件导入导出与 OSS、企业 RAG/Agent 平台），输出 Recall、Precision、幻觉率（含 S3 丢弃项）与冲突检出率。**注意**：样本量仍属轻量回归基线，指标用于版本间回归对比（改一版比上一版好/差），不适合当作绝对能力宣称。

## 11. 已知边界

- **证据校验的边界**：文档与本地代码均已接入回读校验，但跨块拼接命中的文档片段回算的是拼接段内相对偏移而非全文全局偏移；代码校验依赖模型给出正确的 `filePath`（未强校验该文件是否曾被工具读取过）。
- **冲突聚类依赖实体抽取质量**：S1 抽不出实体时兜底最多 15 个正则实体，若实体对齐不佳，S4 聚类效果会随之下降。
- **S5 仅无状态单轮质询**：复杂分歧可能一轮反驳不够，多轮会显著放大上下文与成本，当前有意克制在单轮。
- **硬阈值熔断粒度与成本字段**：1M 硬阈值属于检查点式熔断，不强行中断飞行中的单次请求，极端并发下总 Token 可能略超 1M；`review_task.cost_yuan` 建表字段暂未映射计算人民币金额，当前统一按 Token 维度计量。
- **单机运行与复用粒度**：任务在单机 JVM 内并发执行，无分布式调度队列；幂等复用为任务级文档哈希复用，无片段级 LLM 缓存。
- **评测集规模与方式**：Golden Dataset 内置 10 份用例（支持 `--limit=N` 抽样跑）、采用关键词命中规则，且 `HttpReviewBoardEvalRunner` 固定跑 `DOC_ONLY` 模式，定位为轻量回归基线。
- **沙箱边界**：沙箱仅提供路径规范化、`toRealPath()` 防逃逸与敏感文件黑名单防护，不做代码执行隔离。
