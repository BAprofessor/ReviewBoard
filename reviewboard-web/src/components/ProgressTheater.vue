<script setup>
import { computed } from "vue";
import { ROLE_LIST, STAGE_LIST, getStatusMeta, isTaskTerminalStatus } from "../utils/formatters";

const props = defineProps({
  detail: { type: Object, required: true },
  health: { type: Object, default: null },
  liveStage: { type: String, default: null },
  liveMessage: { type: String, default: "" },
  liveTokens: { type: Number, default: 0 },
  roleProgress: { type: Object, default: () => ({}) },
  findings: { type: Array, default: () => [] }
});

const activeStage = computed(() => props.liveStage || props.detail.currentStage || "S1_PARSE");
const activeIdx = computed(() => STAGE_LIST.findIndex((s) => s.code === activeStage.value));
const isTerminal = computed(() => isTaskTerminalStatus(props.detail.status));

function stepClass(idx) {
  if (props.detail.status === "CANCELLED") {
    if (idx < activeIdx.value) return "done";
    if (idx === activeIdx.value) return "cancelled";
    return "";
  }
  if (props.detail.status === "FAILED") {
    if (idx < activeIdx.value) return "done";
    if (idx === activeIdx.value) return "failed";
    return "";
  }
  if (isTerminal.value) {
    return idx <= activeIdx.value ? "done" : "";
  }
  if (idx < activeIdx.value) return "done";
  if (idx === activeIdx.value) return "active";
  return "";
}

const findingCountByRole = computed(() => {
  const map = {};
  for (const f of props.findings) {
    map[f.role] = (map[f.role] || 0) + 1;
  }
  return map;
});

function roleCardInfo(roleCode) {
  const live = props.roleProgress[roleCode];
  if (live) {
    const labelMap = {
      RUNNING: "审查中",
      DONE: `完成 · ${live.findingCount || 0} 条`,
      DEGRADED: "已跳过/降级",
      SKIPPED_BUDGET: "预算不足跳过"
    };
    return {
      text: labelMap[live.status] || live.status,
      cls: live.status === "RUNNING" ? "running" : live.status === "DONE" ? "done" : "degraded"
    };
  }
  if (props.detail.status === "CANCELLED") {
    const cnt = findingCountByRole.value[roleCode] || 0;
    return { text: cnt > 0 ? `已产出 ${cnt} 条` : "已中止", cls: "" };
  }
  if (isTerminal.value) {
    const cnt = findingCountByRole.value[roleCode] || 0;
    return { text: cnt > 0 ? `产出 ${cnt} 条` : "无产出/跳过", cls: cnt > 0 ? "done" : "" };
  }
  if (activeStage.value === "S2_REVIEW") {
    return { text: "审查中", cls: "running" };
  }
  return { text: "等待开始", cls: "" };
}

const softLimit = computed(() => props.health?.softLimit || 45000);
const hardLimit = computed(() => props.health?.hardLimit || 60000);
const usedTokens = computed(() => Math.max(props.liveTokens || 0, props.detail.totalTokens || 0));
const fillPct = computed(() => Math.min(100, (usedTokens.value / Math.max(1, hardLimit.value)) * 100));
const softPct = computed(() => Math.min(98, (softLimit.value / Math.max(1, hardLimit.value)) * 100));

const statusBannerText = computed(() => {
  if (props.liveMessage) return props.liveMessage;
  if (props.detail.status === "CANCELLED") return "本次评审已被手动中止";
  if (isTerminal.value) return `任务已结束（${getStatusMeta(props.detail.status).label}）`;
  const found = STAGE_LIST.find((s) => s.code === activeStage.value);
  return found ? `正在执行：${found.name}...` : "正在评审中...";
});
</script>

<template>
  <div class="theater-grid">
    <div class="card theater-card theater-wide">
      <div class="section-mini-title">评审进度（共 6 步）</div>
      <div class="dag-stepper">
        <div v-for="(s, idx) in STAGE_LIST" :key="s.code" class="dag-step" :class="stepClass(idx)">
          <div class="dag-step-code">{{ s.short }}</div>
          <div class="dag-step-name">{{ s.name }}</div>
        </div>
      </div>
      <div class="live-msg-bar muted small">{{ statusBannerText }}</div>
    </div>

    <div class="card theater-card">
      <div class="section-mini-title">AI分工状态</div>
      <div class="role-grid">
        <div
          v-for="r in ROLE_LIST"
          :key="r.code"
          class="role-card"
          :class="roleCardInfo(r.code).cls"
        >
          <div>
            <strong>{{ r.label }} AI</strong>
            <span class="muted small" style="margin-left: 4px">{{ r.code }}</span>
          </div>
          <span class="small">{{ roleCardInfo(r.code).text }}</span>
        </div>
      </div>
    </div>

    <div class="card theater-card">
      <div class="section-mini-title">Token 用量与预算限制</div>
      <div class="budget-stats">
        <span class="budget-used">{{ usedTokens.toLocaleString() }}</span>
        <span class="muted small">
          / 提醒线 {{ softLimit.toLocaleString() }} · 上限 {{ hardLimit.toLocaleString() }}
        </span>
      </div>
      <div class="budget-track" title="红线为预算提醒线（超出后将跳过后续意见辩论以节省用量）">
        <div
          class="budget-fill"
          :class="{ warn: usedTokens >= softLimit }"
          :style="{ width: fillPct.toFixed(1) + '%' }"
        />
        <div class="budget-soft-marker" :style="{ left: softPct.toFixed(1) + '%' }" />
      </div>
      <div class="muted small">
        <template v-if="usedTokens >= hardLimit">已触及预算硬上限，后续模型调用将被阻断</template>
        <template v-else-if="usedTokens >= softLimit">已超提醒线，将跳过辩论以节省 Token 用量</template>
        <template v-else>当前处于正常预算范围内</template>
      </div>
    </div>
  </div>
</template>
