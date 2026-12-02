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
  ARCH: "架构",
  SECURITY: "安全",
  PERF: "性能",
  TEST: "测试",
  "entity-extractor": "关键词提取",
  "conflict-judge": "分歧裁决",
  arbitrator: "最终拍板"
};

export const STATUS_META = {
  DONE: { label: "已完成", cls: "badge-done" },
  DEGRADED_DONE: { label: "部分降级完成", cls: "badge-degraded" },
  RUNNING: { label: "评审中", cls: "badge-running" },
  PENDING: { label: "排队中", cls: "badge-running" },
  CANCELLED: { label: "已中止", cls: "badge-cancelled" },
  FAILED: { label: "执行失败", cls: "badge-failed" }
};

export const SEVERITY_LABEL = {
  BLOCKER: "阻塞问题",
  SUGGESTION: "优化建议",
  INFO: "提示"
};

export const RELATION_LABEL = {
  CONTRADICT: "意见相反",
  DUPLICATE: "观点一致",
  COMPLEMENT: "互相补充"
};

export const RESOLUTION_LABEL = {
  RESOLVED_A: "采纳 A 方",
  RESOLVED_B: "采纳 B 方",
  COMPROMISE: "折中方案",
  UNRESOLVED: "待人工拍板"
};

export const RUN_MODE_LABEL = {
  DOC_ONLY: "仅审设计文档",
  DOC_WITH_REPO: "文档 + 代码仓库联合"
};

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
  }
};

export function isTaskActiveStatus(status) {
  return status === "RUNNING" || status === "PENDING";
}

export function isTaskTerminalStatus(status) {
  return status === "DONE" || status === "DEGRADED_DONE" || status === "CANCELLED" || status === "FAILED";
}

export function getStatusMeta(status) {
  return STATUS_META[status] || { label: status || "—", cls: "badge-neutral" };
}

export function escapeHtml(text) {
  if (text === null || text === undefined) return "";
  return String(text)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

export function formatTime(value) {
  if (value === null || value === undefined || value === "") return "—";
  const pad = (n) => String(n).padStart(2, "0");
  if (Array.isArray(value)) {
    const [y, m = 1, d = 1, hh = 0, mm = 0, ss = 0] = value;
    return `${y}-${pad(m)}-${pad(d)} ${pad(hh)}:${pad(mm)}:${pad(ss)}`;
  }
  const date = new Date(value);
  if (!Number.isNaN(date.getTime())) {
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
  }
  return String(value).replace("T", " ").slice(0, 19);
}

export function renderChunkHighlightedHtml(chunk, findings, focusedFindingId) {
  const text = chunk.content || "";
  const ranges = [];
  for (const f of findings) {
    const ev = f.evidence;
    if (!ev) continue;
    let localStart = -1;
    let localEnd = -1;
    if (typeof ev.charStart === "number" && typeof ev.charEnd === "number") {
      const s = ev.charStart - chunk.charStart;
      const e = ev.charEnd - chunk.charStart;
      if (s >= 0 && e > s && e <= text.length) {
        localStart = s;
        localEnd = e;
      }
    }
    if (localStart < 0 && ev.quote) {
      const idx = text.indexOf(ev.quote);
      if (idx >= 0) {
        localStart = idx;
        localEnd = idx + ev.quote.length;
      }
    }
    if (localStart >= 0) {
      ranges.push({ start: localStart, end: localEnd, finding: f });
    }
  }
  if (ranges.length === 0) {
    return escapeHtml(text);
  }

  ranges.sort((a, b) => a.start - b.start || (b.end - b.start) - (a.end - a.start));
  const nonOverlapping = [];
  let cursor = 0;
  for (const r of ranges) {
    if (r.start >= cursor) {
      nonOverlapping.push(r);
      cursor = r.end;
    }
  }

  let html = "";
  let pos = 0;
  for (const r of nonOverlapping) {
    html += escapeHtml(text.slice(pos, r.start));
    const sev = (r.finding.finalSeverity || "info").toLowerCase();
    const focusedCls = focusedFindingId === r.finding.id ? " hl-focus" : "";
    const roleName = ROLE_NAME_MAP[r.finding.role] || r.finding.role;
    html += `<mark class="hl-mark hl-${sev}${focusedCls}" data-finding-id="${r.finding.id}" title="${escapeHtml(roleName + ": " + r.finding.claim)}">${escapeHtml(text.slice(r.start, r.end))}</mark>`;
    pos = r.end;
  }
  html += escapeHtml(text.slice(pos));
  return html;
}

function inlineMd(text) {
  let safe = escapeHtml(text);
  const codeSlots = [];
  safe = safe.replace(/`([^`]+)`/g, (_, code) => {
    const idx = codeSlots.length;
    codeSlots.push(`<code>${code}</code>`);
    return `\u0000RB_CODE_${idx}\u0000`;
  });
  safe = safe.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
  safe = safe.replace(/\u0000RB_CODE_(\d+)\u0000/g, (_, idx) => codeSlots[Number(idx)] || "");
  return safe;
}

export function reconstructDocumentFromChunks(chunks) {
  if (!Array.isArray(chunks) || chunks.length === 0) return "";
  const sorted = [...chunks].sort((a, b) => (a.seq || 0) - (b.seq || 0));
  let result = "";
  let prevCharEnd = null;
  for (const chunk of sorted) {
    const content = chunk.content || "";
    if (!content) continue;
    if (
      prevCharEnd !== null &&
      typeof chunk.charStart === "number" &&
      typeof chunk.charEnd === "number" &&
      chunk.charStart < prevCharEnd
    ) {
      const overlap = prevCharEnd - chunk.charStart;
      if (overlap < content.length) {
        result += content.slice(overlap);
      }
      prevCharEnd = Math.max(prevCharEnd, chunk.charEnd);
    } else {
      if (result.length > 0) {
        result += "\n\n";
      }
      result += content;
      prevCharEnd = typeof chunk.charEnd === "number" ? chunk.charEnd : null;
    }
  }
  return result;
}

export function renderMarkdownSafe(markdown) {
  const lines = String(markdown || "").replace(/\r\n/g, "\n").split("\n");
  const out = [];
  let inCode = false;
  let codeLang = "";
  let codeLines = [];
  let inList = false;
  let tableBuffer = [];

  const flushList = () => {
    if (inList) {
      out.push("</ul>");
      inList = false;
    }
  };

  const flushTable = () => {
    if (tableBuffer.length < 2) {
      tableBuffer.forEach((l) => out.push(`<p>${inlineMd(l)}</p>`));
      tableBuffer = [];
      return;
    }
    const parseCells = (row) => row.replace(/^\|/, "").replace(/\|$/, "").split("|").map((c) => c.trim());
    const headers = parseCells(tableBuffer[0]);
    const bodyRows = tableBuffer.slice(2);
    let html = "<table><thead><tr>" + headers.map((h) => `<th>${inlineMd(h)}</th>`).join("") + "</tr></thead><tbody>";
    for (const r of bodyRows) {
      const cells = parseCells(r);
      html += "<tr>" + cells.map((c) => `<td>${inlineMd(c)}</td>`).join("") + "</tr>";
    }
    html += "</tbody></table>";
    out.push(html);
    tableBuffer = [];
  };

  for (const line of lines) {
    if (line.trim().startsWith("```")) {
      flushList();
      flushTable();
      if (!inCode) {
        inCode = true;
        codeLang = line.trim().slice(3).trim();
        codeLines = [];
      } else {
        out.push(`<pre class="report-raw"><code class="lang-${escapeHtml(codeLang)}">${escapeHtml(codeLines.join("\n"))}</code></pre>`);
        inCode = false;
      }
      continue;
    }
    if (inCode) {
      codeLines.push(line);
      continue;
    }
    if (line.trim().startsWith("|") && line.includes("|")) {
      flushList();
      tableBuffer.push(line.trim());
      continue;
    }
    flushTable();

    const trimmed = line.trim();
    if (!trimmed) {
      flushList();
      continue;
    }
    const hMatch = /^(#{1,4})\s+(.*)$/.exec(trimmed);
    if (hMatch) {
      flushList();
      const level = hMatch[1].length;
      out.push(`<h${level}>${inlineMd(hMatch[2])}</h${level}>`);
      continue;
    }
    if (trimmed.startsWith(">")) {
      flushList();
      out.push(`<blockquote>${inlineMd(trimmed.replace(/^>\s?/, ""))}</blockquote>`);
      continue;
    }
    if (/^[-*]\s+/.test(trimmed)) {
      if (!inList) {
        out.push("<ul>");
        inList = true;
      }
      out.push(`<li>${inlineMd(trimmed.replace(/^[-*]\s+/, ""))}</li>`);
      continue;
    }
    flushList();
    out.push(`<p>${inlineMd(trimmed)}</p>`);
  }
  if (inCode) {
    out.push(`<pre class="report-raw"><code class="lang-${escapeHtml(codeLang)}">${escapeHtml(codeLines.join("\n"))}</code></pre>`);
  }
  flushList();
  flushTable();
  return out.join("\n");
}

function bigrams(str) {
  const clean = String(str || "").replace(/\s+/g, "").toLowerCase();
  const set = new Set();
  for (let i = 0; i < clean.length - 1; i++) {
    set.add(clean.slice(i, i + 2));
  }
  return set;
}

function jaccard(a, b) {
  const sa = bigrams(a);
  const sb = bigrams(b);
  if (sa.size === 0 || sb.size === 0) return 0;
  let inter = 0;
  sa.forEach((g) => {
    if (sb.has(g)) inter++;
  });
  return inter / (sa.size + sb.size - inter);
}

export function compareFindingsHeuristic(baseFindings, targetFindings) {
  const matchedTargetIdx = new Set();
  const fixed = [];
  const persisted = [];

  for (const bf of baseFindings || []) {
    let bestIdx = -1;
    let bestScore = 0;
    (targetFindings || []).forEach((tf, idx) => {
      if (matchedTargetIdx.has(idx)) return;
      const sim = jaccard(bf.claim, tf.claim) + (bf.entityId === tf.entityId ? 0.18 : 0);
      if (sim > bestScore) {
        bestScore = sim;
        bestIdx = idx;
      }
    });
    if (bestIdx >= 0 && bestScore >= 0.42) {
      matchedTargetIdx.add(bestIdx);
      persisted.push({ base: bf, target: targetFindings[bestIdx], score: Math.min(1, bestScore) });
    } else {
      fixed.push(bf);
    }
  }
  const added = (targetFindings || []).filter((_, idx) => !matchedTargetIdx.has(idx));
  return { fixed, persisted, added };
}

export function downloadTextFile(filename, content, mime) {
  const blob = new Blob([content], { type: mime });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
}
