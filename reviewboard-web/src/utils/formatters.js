export const STAGE_LIST = [
  { code: "S1_PARSE", short: "第 1 步", name: "拆解文档与关键词" },
  { code: "S2_REVIEW", short: "第 2 步", name: "AI审查" },
  { code: "S3_VERIFY", short: "第 3 步", name: "原文证据核对" },
  { code: "S4_CLUSTER", short: "第 4 步", name: "汇总意见分歧" },
  { code: "S5_CHALLENGE", short: "第 5 步", name: "分歧点辩论裁决" },
  { code: "S6_RENDER", short: "第 6 步", name: "生成评审报告" }
];

export const ROLE_LIST = [
  { code: "ARCH", label: "架构" },
  { code: "SECURITY", label: "安全" },
  { code: "PERF", label: "性能" },
  { code: "TEST", label: "测试" }
];

export const ROLE_NAME_MAP = {
  ARCH: "架构", SECURITY: "安全", PERF: "性能", TEST: "测试",
  "entity-extractor": "关键词提取", "conflict-judge": "分歧裁决", arbitrator: "最终拍板"
};

export const STATUS_META = {
  DONE: { label: "已完成", cls: "badge-done" },
  DEGRADED_DONE: { label: "部分降级完成", cls: "badge-degraded" },
  RUNNING: { label: "评审中", cls: "badge-running" },
  PENDING: { label: "排队中", cls: "badge-running" },
  CANCELLED: { label: "已中止", cls: "badge-cancelled" },
  FAILED: { label: "执行失败", cls: "badge-failed" }
};

export const SEVERITY_LABEL = { BLOCKER: "阻塞问题", SUGGESTION: "优化建议", INFO: "提示" };
export const RELATION_LABEL = { CONTRADICT: "意见相反", DUPLICATE: "观点一致", COMPLEMENT: "互相补充" };
export const RESOLUTION_LABEL = { RESOLVED_A: "采纳 A 方", RESOLVED_B: "采纳 B 方", COMPROMISE: "折中方案", UNRESOLVED: "待人工拍板" };
export const RUN_MODE_LABEL = { DOC_ONLY: "仅审设计文档", DOC_WITH_REPO: "文档 + 代码仓库联合" };

export const SAMPLE_DOCS = {
  booking: {
    docName: "booking-system-design.md",
    content: `# 场馆实时配置与订单预订方案

## 1. 场馆配置本地缓存设计
为追求 P99 < 2ms 读取延迟，所有业务节点将场馆费率与营业时段配置永久缓存在本地 JVM \`ConcurrentHashMap\` 中，仅在应用重启时刷新；同时业务要求运营在后台修改场馆暂停营业后，所有多实例节点必须强一致实时生效，禁止出现旧价格或已停业场馆仍可下单。

## 2. 订单提交与权限校验
对外提供 \`POST /api/bookings\` 和 \`GET /api/bookings/{orderId}\`，接口直接按入参 \`orderId\` 返回订单及明文手机号，未做登录态用户归属校验。下单后订单状态设为 \`PAID_PENDING\`，未设计超时自动关单流程。

## 3. 数据库与索引设计
核心表 \`booking_order\` 仅建有 \`PRIMARY KEY (id)\`，列表查询执行 \`SELECT * FROM booking_order WHERE user_id = ? AND status = ? ORDER BY created_at DESC LIMIT 100000, 20\`。库存预扣采用 Redis \`DECR\` 后投递 RocketMQ 异步落库，暂未设计幂等去重表及消息失败补偿任务。

## 4. 测试与验收标准
上线前由人工点击验证主流程，暂无自动化回归测试与并发抢占压测基线。`
  },
  payment: {
    docName: "payment-reconcile-design.md",
    content: `# 支付账单与清结算对账方案

## 1. 支付回调与事务边界
\`POST /api/pay/callback\` 接收渠道方 JSON 通知后直接更新账单状态为 \`SUCCESS\`，接口暂未校验渠道签名；主业务在 \`@Transactional\` 数据库事务内部直接同步调用第三方代付 HTTP 接口。

## 2. 资金精度与事务一致性
账单表 \`pay_bill\` 使用 \`DOUBLE\` 类型存储 \`amount\` 金额字段，且 \`out_trade_no\` 未加唯一索引。为保证跨库绝对一致同时追求万级 TPS 吞吐，方案一方面要求同步分布式事务锁表提交，另一方面又在结算链路采用异步批处理最终一致对账。

## 3. 日终批处理与测试验收
夜间任务执行 \`SELECT * FROM pay_bill WHERE bill_date = ?\` 全量拉取千万级明细进 JVM 内存对账；验收仅验证全额支付主流程，未覆盖部分退款与重复回调边界测试。`
  },
  rbac: {
    docName: "rbac-permission-refactor.md",
    content: `# 多租户 RBAC 权限中心重构方案

## 1. 租户隔离与 Token 设计
权限查询接口 \`GET /api/rbac/users/{userId}/roles\` 直接按 \`userId\` 查询 \`sys_user_role\` 表，查询条件未强制拼入 \`tenant_id\` 隔离条件。登录签发 30 天有效期的无状态 JWT，将全部权限列表写入 Payload 且不设黑名单或版本号吊销机制。

## 2. 角色树缓存与一致性
为降低数据库压力，权限矩阵在网关本地缓存 24 小时不主动失效；但安全规范同时要求管理员收回敏感角色权限后，必须在 3 秒内全网生效并阻断已登录会话。

## 3. 模块依赖与菜单查询
\`AuthService\` 直接注入 \`UserService\` 进行身份校验，同时 \`UserService\` 也注入 \`AuthService\` 刷新权限缓存；加载多级部门与菜单权限树时，循环对每个子节点发起一次数据库查询。

## 4. 验收测试
只测单租户正常登录与权限赋予，未安排跨租户越权渗透测试与权限吊销实时性回归测试。`
  },
  seckill: {
    docName: "seckill-export-design.md",
    content: `# 大促秒杀下单与订单导出方案

## 1. 秒杀扣减与下单链路
对外提供 \`POST /api/seckill/orders\`，接口未配置单用户限流与防重放校验；扣减库存采用先查余量再执行 \`UPDATE seckill_stock SET stock = stock - 1 WHERE item_id = ?\`（未带 \`stock > 0\` 原子条件）。方案一方面要求接口 50ms 内同步落库并返回最终订单号，另一方面又要求通过 Kafka 异步削峰排队创建订单。

## 2. 运营报表导出接口
提供 \`GET /api/seckill/export?filter=...\`，后端将前端传入的 \`filter\` 过滤片段直接拼接进 SQL \`WHERE\` 子句；并在 Web 请求线程内同步查询百万级订单写入内存工作簿后直接返回文件流，未采用异步导出与流式分页写入。

## 3. 测试与压测验收
仅在测试环境以 10 并发手工验证下单成功主流程，未覆盖瞬时高并发超卖校验、异常回滚及大文件导出内存压测。`
  }
};

export const isTaskActiveStatus = (s) => s === "RUNNING" || s === "PENDING";
export const isTaskTerminalStatus = (s) => ["DONE", "DEGRADED_DONE", "CANCELLED", "FAILED"].includes(s);
export const getStatusMeta = (s) => STATUS_META[s] || { label: s || "—", cls: "badge-neutral" };

const HTML_ESC = { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" };
export const escapeHtml = (t) => (t == null ? "" : String(t).replace(/[&<>"']/g, (c) => HTML_ESC[c]));

export function formatTime(value) {
  if (value == null || value === "") return "—";
  const pad = (n) => String(n).padStart(2, "0");
  if (Array.isArray(value)) {
    const [y, m = 1, d = 1, hh = 0, mm = 0, ss = 0] = value;
    return `${y}-${pad(m)}-${pad(d)} ${pad(hh)}:${pad(mm)}:${pad(ss)}`;
  }
  const dt = new Date(value);
  return Number.isNaN(dt.getTime())
    ? String(value).replace("T", " ").slice(0, 19)
    : `${dt.getFullYear()}-${pad(dt.getMonth() + 1)}-${pad(dt.getDate())} ${pad(dt.getHours())}:${pad(dt.getMinutes())}:${pad(dt.getSeconds())}`;
}

export function renderChunkHighlightedHtml(chunk, findings, focusedFindingId) {
  const text = chunk.content || "";
  const ranges = [];
  for (const f of findings) {
    const ev = f.evidence;
    if (!ev) continue;
    let s = -1, e = -1;
    if (typeof ev.charStart === "number" && typeof ev.charEnd === "number") {
      const ls = ev.charStart - chunk.charStart, le = ev.charEnd - chunk.charStart;
      if (ls >= 0 && le > ls && le <= text.length) { s = ls; e = le; }
    }
    if (s < 0 && ev.quote) {
      const idx = text.indexOf(ev.quote);
      if (idx >= 0) { s = idx; e = idx + ev.quote.length; }
    }
    if (s >= 0) ranges.push({ start: s, end: e, finding: f });
  }
  if (!ranges.length) return escapeHtml(text);

  ranges.sort((a, b) => a.start - b.start || (b.end - b.start) - (a.end - a.start));
  let html = "", pos = 0;
  for (const r of ranges) {
    if (r.start < pos) continue;
    const sev = (r.finding.finalSeverity || "info").toLowerCase();
    const cls = `hl-mark hl-${sev}${focusedFindingId === r.finding.id ? " hl-focus" : ""}`;
    const tip = `${ROLE_NAME_MAP[r.finding.role] || r.finding.role}: ${r.finding.claim}`;
    html += `${escapeHtml(text.slice(pos, r.start))}<mark class="${cls}" data-finding-id="${r.finding.id}" title="${escapeHtml(tip)}">${escapeHtml(text.slice(r.start, r.end))}</mark>`;
    pos = r.end;
  }
  return html + escapeHtml(text.slice(pos));
}

function inlineMd(text) {
  const slots = [];
  return escapeHtml(text)
    .replace(/`([^`]+)`/g, (_, c) => `\u0000C${slots.push(`<code>${c}</code>`) - 1}\u0000`)
    .replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>")
    .replace(/\u0000C(\d+)\u0000/g, (_, i) => slots[Number(i)] || "");
}

export function reconstructDocumentFromChunks(chunks) {
  if (!Array.isArray(chunks) || !chunks.length) return "";
  let res = "", prevEnd = null;
  for (const c of [...chunks].sort((a, b) => (a.seq || 0) - (b.seq || 0))) {
    const content = c.content || "";
    if (!content) continue;
    if (prevEnd !== null && typeof c.charStart === "number" && typeof c.charEnd === "number" && c.charStart < prevEnd) {
      const overlap = prevEnd - c.charStart;
      if (overlap < content.length) res += content.slice(overlap);
      prevEnd = Math.max(prevEnd, c.charEnd);
    } else {
      res += (res ? "\n\n" : "") + content;
      prevEnd = typeof c.charEnd === "number" ? c.charEnd : null;
    }
  }
  return res;
}

export function renderMarkdownSafe(markdown) {
  const out = [];
  let inCode = false, codeLang = "", codeLines = [], inList = false, table = [];
  const flushList = () => { if (inList) { out.push("</ul>"); inList = false; } };
  const flushTable = () => {
    if (!table.length) return;
    if (table.length < 2) { table.forEach((l) => out.push(`<p>${inlineMd(l)}</p>`)); table = []; return; }
    const cells = (row) => row.replace(/^\||\|$/g, "").split("|").map((c) => c.trim());
    const head = cells(table[0]).map((h) => `<th>${inlineMd(h)}</th>`).join("");
    const body = table.slice(2).map((r) => `<tr>${cells(r).map((c) => `<td>${inlineMd(c)}</td>`).join("")}</tr>`).join("");
    out.push(`<table><thead><tr>${head}</tr></thead><tbody>${body}</tbody></table>`);
    table = [];
  };
  const pushCode = () => out.push(`<pre class="report-raw"><code class="lang-${escapeHtml(codeLang)}">${escapeHtml(codeLines.join("\n"))}</code></pre>`);

  for (const line of String(markdown || "").replace(/\r\n/g, "\n").split("\n")) {
    const t = line.trim();
    if (t.startsWith("```")) {
      flushList(); flushTable();
      if (!inCode) { inCode = true; codeLang = t.slice(3).trim(); codeLines = []; }
      else { pushCode(); inCode = false; }
      continue;
    }
    if (inCode) { codeLines.push(line); continue; }
    if (t.startsWith("|") && t.includes("|")) { flushList(); table.push(t); continue; }
    flushTable();
    if (!t) { flushList(); continue; }
    const hm = /^(#{1,4})\s+(.*)$/.exec(t);
    if (hm) { flushList(); out.push(`<h${hm[1].length}>${inlineMd(hm[2])}</h${hm[1].length}>`); continue; }
    if (t.startsWith(">")) { flushList(); out.push(`<blockquote>${inlineMd(t.replace(/^>\s?/, ""))}</blockquote>`); continue; }
    if (/^[-*]\s+/.test(t)) {
      if (!inList) { out.push("<ul>"); inList = true; }
      out.push(`<li>${inlineMd(t.replace(/^[-*]\s+/, ""))}</li>`);
      continue;
    }
    flushList();
    out.push(`<p>${inlineMd(t)}</p>`);
  }
  if (inCode) pushCode();
  flushList(); flushTable();
  return out.join("\n");
}

function jaccard(a, b) {
  const grams = (s) => {
    const clean = String(s || "").replace(/\s+/g, "").toLowerCase(), set = new Set();
    for (let i = 0; i < clean.length - 1; i++) set.add(clean.slice(i, i + 2));
    return set;
  };
  const sa = grams(a), sb = grams(b);
  if (!sa.size || !sb.size) return 0;
  let inter = 0;
  sa.forEach((g) => { if (sb.has(g)) inter++; });
  return inter / (sa.size + sb.size - inter);
}

export function compareFindingsHeuristic(baseFindings, targetFindings) {
  const matched = new Set(), fixed = [], persisted = [];
  const targets = targetFindings || [];
  for (const bf of baseFindings || []) {
    let bestIdx = -1, bestScore = 0;
    targets.forEach((tf, idx) => {
      if (matched.has(idx)) return;
      const sim = jaccard(bf.claim, tf.claim) + (bf.entityId === tf.entityId ? 0.18 : 0);
      if (sim > bestScore) { bestScore = sim; bestIdx = idx; }
    });
    if (bestIdx >= 0 && bestScore >= 0.42) {
      matched.add(bestIdx);
      persisted.push({ base: bf, target: targets[bestIdx], score: Math.min(1, bestScore) });
    } else fixed.push(bf);
  }
  return { fixed, persisted, added: targets.filter((_, idx) => !matched.has(idx)) };
}

export function downloadTextFile(filename, content, mime) {
  const url = URL.createObjectURL(new Blob([content], { type: mime }));
  Object.assign(document.createElement("a"), { href: url, download: filename }).click();
  URL.revokeObjectURL(url);
}
