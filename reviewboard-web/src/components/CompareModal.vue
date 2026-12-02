<script setup>
import { ref, watch } from "vue";
import { fetchTaskDetail, fetchTaskFindings } from "../api/reviewApi";
import {
  ROLE_NAME_MAP,
  SEVERITY_LABEL,
  compareFindingsHeuristic,
  getStatusMeta
} from "../utils/formatters";

const props = defineProps({
  open: { type: Boolean, default: false },
  tasks: { type: Array, default: () => [] }
});

const emit = defineEmits(["close", "toast"]);

const baseId = ref(null);
const targetId = ref(null);
const comparing = ref(false);
const result = ref(null);

watch(
  () => props.open,
  (isOpen) => {
    if (isOpen && props.tasks.length >= 2) {
      targetId.value = props.tasks[0].taskId;
      baseId.value = props.tasks[1].taskId;
      result.value = null;
    }
  }
);

async function runCompare() {
  if (!baseId.value || !targetId.value || baseId.value === targetId.value) {
    emit("toast", "请选择两个不同的任务版本");
    return;
  }
  comparing.value = true;
  try {
    const [baseDetail, targetDetail, baseFindings, targetFindings] = await Promise.all([
      fetchTaskDetail(baseId.value),
      fetchTaskDetail(targetId.value),
      fetchTaskFindings(baseId.value),
      fetchTaskFindings(targetId.value)
    ]);
    const diff = compareFindingsHeuristic(baseFindings, targetFindings);
    result.value = {
      baseId: baseId.value,
      targetId: targetId.value,
      tokenDiff: (targetDetail.totalTokens || 0) - (baseDetail.totalTokens || 0),
      ...diff
    };
  } catch (err) {
    emit("toast", "版本对比失败: " + err.message);
  } finally {
    comparing.value = false;
  }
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
          <div class="kpi-strip" style="margin-top: 4px">
            <div class="kpi-card">
              <div class="kpi-label">疑似已修复</div>
              <div class="kpi-value" style="color: var(--success)">{{ result.fixed.length }}</div>
            </div>
            <div class="kpi-card">
              <div class="kpi-label">仍然存在</div>
              <div class="kpi-value" style="color: var(--suggestion)">{{ result.persisted.length }}</div>
            </div>
            <div class="kpi-card">
              <div class="kpi-label">新版新增</div>
              <div class="kpi-value" style="color: var(--info)">{{ result.added.length }}</div>
            </div>
            <div class="kpi-card">
              <div class="kpi-label">Token 变化</div>
              <div class="kpi-value">{{ result.tokenDiff >= 0 ? "+" : "" }}{{ result.tokenDiff }}</div>
            </div>
          </div>

          <div class="compare-columns">
            <div class="compare-col">
              <strong>已修复（#{{ result.baseId }} 有，#{{ result.targetId }} 无）</strong>
              <div v-if="result.fixed.length === 0" class="empty-hint">无</div>
              <div v-for="f in result.fixed" :key="f.id" class="compare-item">
                <div>
                  <span class="badge" :class="f.finalSeverity === 'BLOCKER' ? 'badge-blocker' : 'badge-suggestion'">
                    {{ SEVERITY_LABEL[f.finalSeverity] || f.finalSeverity }}
                  </span>
                  <strong> {{ ROLE_NAME_MAP[f.role] || f.role }}</strong> · {{ f.entityId }}
                </div>
                <div style="margin-top: 4px">{{ f.claim }}</div>
              </div>
            </div>

            <div class="compare-col">
              <strong>仍存在（两版均有相似问题）</strong>
              <div v-if="result.persisted.length === 0" class="empty-hint">无</div>
              <div v-for="p in result.persisted" :key="p.target.id" class="compare-item">
                <div>
                  <span
                    class="badge"
                    :class="p.target.finalSeverity === 'BLOCKER' ? 'badge-blocker' : 'badge-suggestion'"
                  >
                    {{ SEVERITY_LABEL[p.target.finalSeverity] || p.target.finalSeverity }}
                  </span>
                  <strong> {{ ROLE_NAME_MAP[p.target.role] || p.target.role }}</strong> · {{ p.target.entityId }}
                </div>
                <div style="margin-top: 4px">{{ p.target.claim }}</div>
                <div class="muted small" style="margin-top: 4px">匹配度: {{ p.score.toFixed(2) }}</div>
              </div>
            </div>

            <div class="compare-col">
              <strong>新版新增（#{{ result.targetId }} 新发现）</strong>
              <div v-if="result.added.length === 0" class="empty-hint">无</div>
              <div v-for="f in result.added" :key="f.id" class="compare-item">
                <div>
                  <span class="badge" :class="f.finalSeverity === 'BLOCKER' ? 'badge-blocker' : 'badge-suggestion'">
                    {{ SEVERITY_LABEL[f.finalSeverity] || f.finalSeverity }}
                  </span>
                  <strong> {{ ROLE_NAME_MAP[f.role] || f.role }}</strong> · {{ f.entityId }}
                </div>
                <div style="margin-top: 4px">{{ f.claim }}</div>
              </div>
            </div>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>
