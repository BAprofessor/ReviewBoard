<script setup>
import { computed, ref, watch } from "vue";
import { fetchTaskDetail, fetchTaskFindings } from "../api/reviewApi";
import { ROLE_NAME_MAP, SEVERITY_LABEL, compareFindingsHeuristic, getStatusMeta } from "../utils/formatters";

const props = defineProps({ open: Boolean, tasks: { type: Array, default: () => [] } });
const emit = defineEmits(["close", "toast"]);

const baseId = ref(null), targetId = ref(null), comparing = ref(false), result = ref(null);

watch(() => props.open, (isOpen) => {
  if (isOpen && props.tasks.length >= 2) {
    targetId.value = props.tasks[0].taskId;
    baseId.value = props.tasks[1].taskId;
    result.value = null;
  }
});

const columns = computed(() => !result.value ? [] : [
  { key: "fixed", title: `已修复（#${result.value.baseId} 有，#${result.value.targetId} 无）`, items: result.value.fixed.map((f) => ({ finding: f })) },
  { key: "persisted", title: "仍存在（两版均有相似问题）", items: result.value.persisted.map((p) => ({ finding: p.target, score: p.score })) },
  { key: "added", title: `新版新增（#${result.value.targetId} 新发现）`, items: result.value.added.map((f) => ({ finding: f })) }
]);

async function runCompare() {
  if (!baseId.value || !targetId.value || baseId.value === targetId.value) return emit("toast", "请选择两个不同的任务版本");
  comparing.value = true;
  try {
    const [bd, td, bf, tf] = await Promise.all([
      fetchTaskDetail(baseId.value), fetchTaskDetail(targetId.value),
      fetchTaskFindings(baseId.value), fetchTaskFindings(targetId.value)
    ]);
    result.value = {
      baseId: baseId.value, targetId: targetId.value,
      tokenDiff: (td.totalTokens || 0) - (bd.totalTokens || 0),
      ...compareFindingsHeuristic(bf, tf)
    };
  } catch (err) { emit("toast", "版本对比失败: " + err.message); }
  finally { comparing.value = false; }
}
</script>

<template>
  <div v-if="open" class="modal-backdrop" role="dialog" aria-modal="true" @click.self="emit('close')">
    <div class="modal-card">
      <div class="modal-header">
        <div>
          <h2>历史方案版本对比（不消耗 AI 额度）</h2>
          <p class="muted small">自动比对两版问题是否已修复或新增，若方案大幅重写标题为近似匹配。</p>
        </div>
        <button class="btn btn-xs btn-ghost" type="button" @click="emit('close')">关闭</button>
      </div>

      <div class="compare-controls">
        <label class="field">
          <span class="field-label">旧版本 A</span>
          <select v-model="baseId">
            <option v-for="t in tasks" :key="t.taskId" :value="t.taskId">
              #{{ t.taskId }} · {{ t.docName }} (v{{ t.runVersion }} · {{ getStatusMeta(t.status).label }})
            </option>
          </select>
        </label>
        <label class="field">
          <span class="field-label">新版本 B</span>
          <select v-model="targetId">
            <option v-for="t in tasks" :key="t.taskId" :value="t.taskId">
              #{{ t.taskId }} · {{ t.docName }} (v{{ t.runVersion }} · {{ getStatusMeta(t.status).label }})
            </option>
          </select>
        </label>
        <button class="btn btn-primary" type="button" :disabled="comparing" @click="runCompare">
          {{ comparing ? "比对中..." : "开始对比" }}
        </button>
      </div>

      <div class="compare-result">
        <div v-if="!result" class="empty-hint">请选择两个历史任务后点击“开始对比”。</div>
        <template v-else>
          <div class="kpi-strip">
            <div class="kpi-card"><div class="kpi-label">疑似已修复</div><div class="kpi-value" style="color: var(--success)">{{ result.fixed.length }}</div></div>
            <div class="kpi-card"><div class="kpi-label">仍然存在</div><div class="kpi-value" style="color: var(--suggestion)">{{ result.persisted.length }}</div></div>
            <div class="kpi-card"><div class="kpi-label">新版新增</div><div class="kpi-value" style="color: var(--info)">{{ result.added.length }}</div></div>
            <div class="kpi-card"><div class="kpi-label">Token 变化</div><div class="kpi-value">{{ result.tokenDiff >= 0 ? "+" : "" }}{{ result.tokenDiff }}</div></div>
          </div>

          <div class="compare-columns">
            <div v-for="col in columns" :key="col.key" class="compare-col">
              <strong>{{ col.title }}</strong>
              <div v-if="!col.items.length" class="empty-hint">无</div>
              <div v-for="item in col.items" :key="item.finding.id" class="compare-item">
                <div>
                  <span class="badge" :class="item.finding.finalSeverity === 'BLOCKER' ? 'badge-blocker' : 'badge-suggestion'">
                    {{ SEVERITY_LABEL[item.finding.finalSeverity] || item.finding.finalSeverity }}
                  </span>
                  <strong> {{ ROLE_NAME_MAP[item.finding.role] || item.finding.role }}</strong> · {{ item.finding.entityId }}
                </div>
                <div style="margin-top: 4px">{{ item.finding.claim }}</div>
                <div v-if="item.score != null" class="muted small" style="margin-top: 4px">匹配度: {{ item.score.toFixed(2) }}</div>
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>
