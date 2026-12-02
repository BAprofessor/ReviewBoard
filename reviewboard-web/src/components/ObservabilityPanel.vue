<script setup>
import { computed } from "vue";
import { ROLE_NAME_MAP } from "../utils/formatters";

const props = defineProps({
  canonicalEntities: { type: Array, default: () => [] },
  findings: { type: Array, default: () => [] },
  telemetry: { type: Array, default: () => [] }
});

const emit = defineEmits(["jump-entity"]);

const STAGE_LABEL_MAP = {
  S1_ENTITY: "提取关键对象",
  S2_REVIEW: "AI 审查",
  S4_JUDGE: "对比观点分歧",
  S5_CHALLENGE: "分歧辩论与拍板",
  S6_SUMMARY: "汇总报告"
};

const countByEntity = computed(() => {
  const map = {};
  for (const f of props.findings) {
    map[f.entityId] = (map[f.entityId] || 0) + 1;
  }
  return map;
});

const stageBars = computed(() => {
  const totals = {};
  let max = 1;
  for (const t of props.telemetry) {
    const sum = (t.promptTokens || 0) + (t.outputTokens || 0);
    totals[t.stage] = (totals[t.stage] || 0) + sum;
    if (totals[t.stage] > max) max = totals[t.stage];
  }
  return Object.entries(totals).map(([stage, tokens]) => ({
    stage,
    label: STAGE_LABEL_MAP[stage] || stage,
    tokens,
    pct: ((tokens * 100) / max).toFixed(1)
  }));
});
</script>

<template>
  <div class="obs-grid">
    <div class="card">
      <div class="pane-header">
        <span>关键模块与对象清单（点击可筛选对应问题）</span>
      </div>
      <div class="entities-grid">
        <div v-if="canonicalEntities.length === 0" class="empty-hint" style="grid-column: 1 / -1">
          暂无提取到的关键模块/对象
        </div>
        <div
          v-for="e in canonicalEntities"
          :key="e.entityId"
          class="entity-card"
          @click="emit('jump-entity', e.entityId)"
        >
          <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 4px">
            <span class="badge badge-info">{{ e.entityId }}</span>
            <span class="muted small">{{ countByEntity[e.entityId] || 0 }} 个问题</span>
          </div>
          <div style="font-weight: 700; margin-bottom: 4px">{{ e.name }}</div>
          <div class="muted small">{{ (e.aliases || []).join(" · ") || "无别名" }}</div>
        </div>
      </div>
    </div>

    <div class="card">
      <div class="pane-header">
        <span>各阶段模型调用记录与耗时</span>
      </div>

      <div class="stage-bars">
        <div v-for="bar in stageBars" :key="bar.stage" class="stage-bar-row">
          <span>{{ bar.label }}</span>
          <div class="stage-bar-track">
            <div class="stage-bar-fill" :style="{ width: bar.pct + '%' }" />
          </div>
          <span class="muted">{{ bar.tokens.toLocaleString() }} tok</span>
        </div>
      </div>

      <div class="table-scroll">
        <table class="telemetry-table">
          <thead>
            <tr>
              <th>阶段</th>
              <th>AI 角色</th>
              <th>使用模型</th>
              <th>输入</th>
              <th>输出</th>
              <th>查资料次数</th>
              <th>耗时(ms)</th>
              <th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-if="telemetry.length === 0">
              <td colspan="8" class="muted" style="text-align: center; padding: 14px">暂无调用记录</td>
            </tr>
            <tr v-for="t in telemetry" :key="t.id">
              <td>{{ STAGE_LABEL_MAP[t.stage] || t.stage }}</td>
              <td>{{ ROLE_NAME_MAP[t.role] || t.role || "—" }}</td>
              <td><code>{{ t.modelName }}</code></td>
              <td>{{ t.promptTokens }}</td>
              <td>{{ t.outputTokens }}</td>
              <td>{{ t.toolCallsCount }}</td>
              <td>{{ t.latencyMs }}</td>
              <td>
                <span class="badge" :class="t.status === 'SUCCESS' ? 'badge-done' : 'badge-failed'">
                  {{ t.status === "SUCCESS" ? "成功" : t.status }}
                </span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>
  </div>
</template>
