<script setup>
import { computed, ref } from "vue";
import { RELATION_LABEL, RESOLUTION_LABEL, ROLE_NAME_MAP } from "../utils/formatters";

const props = defineProps({
  conflicts: { type: Array, default: () => [] },
  findings: { type: Array, default: () => [] }
});

const relationFilter = ref("ALL");

const findingMap = computed(() => new Map(props.findings.map((f) => [f.id, f])));

const filteredConflicts = computed(() =>
  props.conflicts.filter((c) => relationFilter.value === "ALL" || c.relation === relationFilter.value)
);
</script>

<template>
  <div class="card">
    <div class="pane-header">
      <span>AI 观点碰撞与分歧裁决</span>
      <div class="relation-pills">
        <button
          v-for="opt in [
            { val: 'ALL', label: '全部' },
            { val: 'CONTRADICT', label: '意见相反' },
            { val: 'DUPLICATE', label: '观点一致' },
            { val: 'COMPLEMENT', label: '互相补充' }
          ]"
          :key="opt.val"
          class="pill-btn"
          :class="{ active: relationFilter === opt.val }"
          type="button"
          @click="relationFilter = opt.val"
        >
          {{ opt.label }}
        </button>
      </div>
    </div>

    <div class="conflicts-container">
      <div v-if="filteredConflicts.length === 0" class="empty-hint">
        {{
          conflicts.length === 0
            ? "本次评审没有需要裁决的观点冲突（可能未出现同一模块对立结论，或因超出预算提醒线已跳过）"
            : "当前筛选条件下暂无冲突记录"
        }}
      </div>

      <div
        v-for="c in filteredConflicts"
        :key="c.id"
        class="conflict-card"
        :class="{ contradict: c.relation === 'CONTRADICT' }"
      >
        <div
          style="
            display: flex;
            justify-content: space-between;
            align-items: center;
            gap: 8px;
            flex-wrap: wrap;
            margin-bottom: 6px;
          "
        >
          <div style="display: flex; gap: 8px; align-items: center">
            <span
              class="badge"
              :class="
                c.relation === 'CONTRADICT'
                  ? 'badge-blocker'
                  : c.relation === 'DUPLICATE'
                  ? 'badge-done'
                  : 'badge-info'
              "
            >
              {{ RELATION_LABEL[c.relation] || c.relation }}
            </span>
            <span class="badge badge-neutral">{{ c.entityId }}</span>
            <span
              v-if="c.resStatus"
              class="badge"
              :class="c.resStatus === 'UNRESOLVED' ? 'badge-blocker' : 'badge-info'"
            >
              裁决：{{ RESOLUTION_LABEL[c.resStatus] || c.resStatus }}
            </span>
          </div>
          <span class="muted small">结论 #{{ c.findingAId }} 对比 #{{ c.findingBId }}</span>
        </div>

        <div class="small" style="margin-bottom: 8px">
          <strong>判定理由：</strong>{{ c.judgeReason }}
        </div>

        <div class="debate-columns">
          <div class="debate-side">
            <div>
              <strong>A 方（{{ ROLE_NAME_MAP[findingMap.get(c.findingAId)?.role] || findingMap.get(c.findingAId)?.role || "未知" }} AI）</strong>
            </div>
            <div style="margin: 4px 0">{{ findingMap.get(c.findingAId)?.claim || "—" }}</div>
            <div v-if="c.debateSummary" class="muted small">
              <strong>辩论回应：</strong>{{ c.debateSummary.roleAResponse }}
            </div>
          </div>
          <div class="debate-side">
            <div>
              <strong>B 方（{{ ROLE_NAME_MAP[findingMap.get(c.findingBId)?.role] || findingMap.get(c.findingBId)?.role || "未知" }} AI）</strong>
            </div>
            <div style="margin: 4px 0">{{ findingMap.get(c.findingBId)?.claim || "—" }}</div>
            <div v-if="c.debateSummary" class="muted small">
              <strong>辩论回应：</strong>{{ c.debateSummary.roleBResponse }}
            </div>
          </div>
        </div>

        <div v-if="c.debateSummary" class="arbitration-box">
          <div><strong>最终裁决：</strong>{{ c.debateSummary.arbitrationSummary }}</div>
          <div><strong>落地建议：</strong>{{ c.debateSummary.recommendedAction }}</div>
        </div>
      </div>
    </div>
  </div>
</template>
