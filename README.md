# ReviewBoard

多智能体技术方案与代码联合评审系统（Java 21 + Spring Boot 3.4 + LangChain4j 1.x + MySQL 8 + Vue 3）。

输入一份 Markdown 技术设计方案（可选关联本地只读 Git 代码仓库），系统通过六阶段确定性流水线并行调度架构、安全、性能、测试四位 AI 角色取证评审，结合证据回读校验与跨角色冲突质询，输出可定位原文、有分歧裁决的结构化评审报告。

## 核心流水线与特性

### 六阶段评审编排（S1 ~ S6）
1. **S1 文档解析与前置实体抽取**：基于 CommonMark AST 按标题层级分块落库，构建任务级 `InMemoryEmbeddingStore`（余弦相似度 + 关键词 RRF 融合，无 Embedding Key 时自动降级为纯关键词检索），并前置抽取标准实体词表（`ENT_01 ~ ENT_20`）。
2. **S2 虚拟线程四角色并行取证**：使用 Java 21 虚拟线程并发运行 `ARCH`（架构）、`SECURITY`（安全）、`PERF`（性能）、`TEST`（测试）四角色 Agent，按角色限制最大工具调用轮次并共享统一截止超时，单角色失败自动隔离降级。
3. **S3 滑动窗口证据回读校验**：对模型引用的 `quote` 执行两级归一化匹配（精确子串 + 滑动窗口 Levenshtein 相似度 ≥ 0.85），反算精确字符偏移并回填实际命中分块；未通过校验的发现按严重度分级降级（`BLOCKER → SUGGESTION`、`SUGGESTION → INFO`、`INFO` 丢弃）。
4. **S4 跨角色冲突聚类与关系判定**：按标准实体锚点分桶，对同实体跨角色发现进行三态关系判定（`DUPLICATE` / `COMPLEMENT` / `CONTRADICT`）。
5. **S5 无状态单轮定向交叉质询**：仅针对 `CONTRADICT` 互斥分歧提取精简摘要发往双方模型进行单轮反驳，由仲裁模型裁决为 `RESOLVED_A`、`RESOLVED_B`、`COMPROMISE` 或 `UNRESOLVED`。
6. **S6 共识归并与报告渲染**：通过并查集合并 `DUPLICATE` 跨角色共识发现，渲染结构化 Markdown 评审报告。

### 工程与交互能力
- **双模式自适应与只读安全沙箱**：支持 `DOC_ONLY`（纯设计文档）与 `DOC_WITH_REPO`（方案 + 本地代码仓库联合核验）；各角色在构建期静态绑定专属只读工具，`RepoPathSandbox` 拦截绝对路径、路径穿越、符号链接逃逸及 `.env`、`application-local.yml`、`*.key`/`*.pem` 等敏感配置文件。
- **预算保护与全链路可观测**：基于 LangChain4j `ChatModelListener` 采集每次调用的 Token、工具调用次数与耗时（落库 `llm_telemetry_log`）；支持软硬双阈值 Token 预算控制（触及 Soft Limit 自动跳过 S4/S5 质询保底出报告）。
- **实时工作台体验**：支持 SSE 实时阶段与四角色进度推送、运行中任务中止、原文与问题对照高亮定位、基于历史任务参数重跑、批量删除及两版评审结果对比。

## 模块结构

- `reviewboard-app`：核心后端模块（领域模型、S1~S6 编排、四角色 Agent 与只读工具沙箱、Flyway + MyBatis-Plus 持久层、REST/SSE API 与 CLI 入口）
- `reviewboard-eval`：Golden Dataset 自动化基准评测模块（内置 3 份示例金标用例，统计 Recall、Precision、含 S3 丢弃项的幻觉率与冲突检出率）
- `reviewboard-web`：Vue 3 + Vite 交互式评审工作台（开发模式运行于 `5173` 端口，自动代理 `/api` 到后端 `8083`）

## 环境要求

- JDK 21+
- Maven 3.9+
- MySQL 8.0 / 8.4
- Node.js 18+
- OpenAI 兼容模型 API Key（默认兼容阿里云百炼 DashScope）

## 本地启动步骤

### 1. 初始化 MySQL 数据库

```powershell
mysql -u root -p < reviewboard-app/src/main/resources/db/init-database.sql
```

后端启动时 Flyway 会自动执行 `db/migration` 下的建表与表结构迁移脚本。

### 2. 配置密钥与数据库连接（二选一）

- **方式一：环境变量**
  设置 `DASHSCOPE_API_KEY` 与 `DB_PASSWORD`（可选覆盖 `DB_HOST`、`DB_PORT`、`DB_USERNAME`、`DB_NAME`）。
- **方式二：本地 Profile 文件**
  新建 `reviewboard-app/src/main/resources/application-local.yml`（已被 `.gitignore` 忽略），参考模板如下：

```yaml
spring:
  datasource:
    password: your-mysql-password

reviewboard:
  llm:
    default-api-key: sk-your-api-key
    # 可选：按角色独立覆盖模型名，例如 deepseek-v3 / qwen-plus / qwen-turbo
    # roles:
    #   arch:
    #     model-name: deepseek-v3
  embedding:
    api-key: sk-your-api-key
```

### 3. 启动后端服务（端口 8083）

```powershell
mvn -pl reviewboard-app spring-boot:run -Dspring-boot.run.profiles=local
```

### 4. 启动前端工作台（端口 5173）

```powershell
cd reviewboard-web
npm install
npm run dev
```

启动后浏览器访问：**`http://localhost:5173/`**（Vite 已配置自动将 `/api` 代理至 `http://localhost:8083`）。

> 可选：如需由后端单服务直接托管前端页面，可在 `reviewboard-web` 目录执行 `npm run build`（产物会输出到 `reviewboard-app/src/main/resources/static/`），之后启动后端直接访问 `http://localhost:8083/`。

## 测试、CLI 与基准评测

### 运行单元测试

```powershell
mvn clean test
```

### CLI 单次运行入口

```powershell
mvn -pl reviewboard-app spring-boot:run -Dspring-boot.run.profiles=local `
  "-Dspring-boot.run.arguments=--spring.main.web-application-type=none --cli.doc=path/to/design.md --cli.repo=path/to/repo --cli.out=report.md"
```

### Golden Dataset 自动化评测（`reviewboard-eval`）

先启动 `reviewboard-app` 服务（默认 `http://localhost:8083`），再运行内置金标评测集：

```powershell
mvn -pl reviewboard-eval exec:java -Dexec.mainClass=com.reviewboard.eval.HttpReviewBoardEvalRunner `
  "-Dexec.args=--base-url=http://localhost:8083 --out=eval-report.md"
```

如需评测外部目录中的自定义用例，可追加 `--dataset=path/to/golden-cases`。

## REST API & SSE 接口

- `GET /api/v1/health`：健康与模型/预算配置摘要
- `GET /api/v1/reviews?limit=30`：查询历史评审任务列表
- `POST /api/v1/reviews`：同步提交 Markdown 设计方案并等待 S1~S6 完成
- `POST /api/v1/reviews/async`：异步提交评审任务（立即返回 `taskId`）
- `POST /api/v1/reviews/{taskId}/cancel`：中止运行中/排队中的评审任务
- `DELETE /api/v1/reviews`：批量删除已结束的历史评审任务（JSON 请求体 `{"taskIds":[...]}`）
- `GET /api/v1/reviews/{taskId}/events`：SSE 实时订阅任务阶段、四角色进度与 Token 水位
- `GET /api/v1/reviews/{taskId}`：查询任务状态、标准实体词表与 Token 用量
- `GET /api/v1/reviews/{taskId}/chunks`：查询结构化文档分块
- `GET /api/v1/reviews/{taskId}/findings`：查询经 S3 证据回读校验后的评审发现
- `GET /api/v1/reviews/{taskId}/conflicts`：查询 S4 跨角色关系与 S5 单轮交叉质询裁决
- `GET /api/v1/reviews/{taskId}/telemetry`：查询 LLM 与工具调用可观测埋点明细
- `GET /api/v1/reviews/{taskId}/report`：获取渲染后的 Markdown 评审报告
