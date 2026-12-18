<script setup>
import { computed, ref } from "vue";
import { RELATION_LABEL, RESOLUTION_LABEL, ROLE_NAME_MAP } from "../utils/formatters";

const props = defineProps({ conflicts: { type: Array, default: () => [] }, findings: { type: Array, default: () => [] } });
const FILTERS = [{ val: "ALL", label: "全部" }, ...Object.entries(RELATION_LABEL).map(([val, label]) => ({ val, label }))];

const relationFilter = ref("ALL");
const findingMap = computed(() => new Map(props.findings.map((f) => [f.id, f])));
const filteredConflicts = computed(() => props.conflicts.filter((c) => relationFilter.value === "ALL" || c.relation === relationFilter.value));

const relBadge = (rel) => (rel === "CONTRADICT" ? "badge-blocker" : rel === "DUPLICATE" ? "badge-done" : "badge-info");
const sidesOf = (c) => [
  { label: "A", finding: findingMap.value.get(c.findingAId), resp: c.debateSummary?.roleAResponse },
  { label: "B", finding: findingMap.value.get(c.findingBId), resp: c.debateSummary?.roleBResponse }
];
</script>

<template>
  <div class="card">
    <div class="pane-header">
      <span>AI 观点碰撞与分歧裁决</span>
      <div class="relation-pills">
        <button
          v-for="opt in FILTERS" :key="opt.val" class="pill-btn"
          :class="{ active: relationFilter === opt.val }" type="button" @click="relationFilter = opt.val"
        >{{ opt.label }}</button>
      </div>
    </div>

    <div class="conflicts-container">
      <div v-if="!filteredConflicts.length" class="empty-hint">
        {{ conflicts.length ? "当前筛选条件下暂无冲突记录" : "本次评审没有需要裁决的观点冲突（可能未出现同一模块对立结论，或因超出预算提醒线已跳过）" }}
      </div>

      <div v-for="c in filteredConflicts" :key="c.id" class="conflict-card" :class="{ contradict: c.relation === 'CONTRADICT' }">
        <div class="conflict-head">
          <div class="conflict-tags">
            <span class="badge" :class="relBadge(c.relation)">{{ RELATION_LABEL[c.relation] || c.relation }}</span>
            <span class="badge badge-neutral">{{ c.entityId }}</span>
            <span v-if="c.resStatus" class="badge" :class="c.resStatus === 'UNRESOLVED' ? 'badge-blocker' : 'badge-info'">
              裁决：{{ RESOLUTION_LABEL[c.resStatus] || c.resStatus }}
            </span>
          </div>
          <span class="muted small">结论 #{{ c.findingAId }} 对比 #{{ c.findingBId }}</span>
        </div>

        <div class="small conflict-reason"><strong>判定理由：</strong>{{ c.judgeReason }}</div>

        <div class="debate-columns">
          <div v-for="s in sidesOf(c)" :key="s.label" class="debate-side">
            <div><strong>{{ s.label }} 方（{{ ROLE_NAME_MAP[s.finding?.role] || s.finding?.role || "未知" }} AI）</strong></div>
            <div class="debate-claim">{{ s.finding?.claim || "—" }}</div>
            <div v-if="c.debateSummary" class="muted small"><strong>辩论回应：</strong>{{ s.resp }}</div>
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
