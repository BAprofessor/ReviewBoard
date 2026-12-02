<script setup>
import { RUN_MODE_LABEL, formatTime, getStatusMeta, isTaskActiveStatus } from "../utils/formatters";

const props = defineProps({
  detail: { type: Object, required: true },
  sseConnected: { type: Boolean, default: false },
  cancelling: { type: Boolean, default: false }
});

const emit = defineEmits(["cancel-task", "rerun-task"]);
</script>

<template>
  <div class="detail-header card">
    <div class="detail-title-wrap">
      <div class="detail-title-row">
        <h1>{{ detail.docName }}</h1>
        <span class="badge badge-neutral">v{{ detail.runVersion }}</span>
        <span class="badge badge-info">{{ RUN_MODE_LABEL[detail.runMode] || detail.runMode }}</span>
        <span class="badge" :class="getStatusMeta(detail.status).cls">
          {{ getStatusMeta(detail.status).label }}
        </span>
        <span v-if="sseConnected" class="sse-badge">实时同步中</span>
      </div>
      <div class="muted small">
        任务 #{{ detail.taskId }} · 指纹 {{ (detail.docHash || "").slice(0, 10) }}
        · 创建于 {{ formatTime(detail.createdAt) }}
        <template v-if="detail.finishedAt"> · 结束于 {{ formatTime(detail.finishedAt) }}</template>
        <template v-if="detail.repoPath"> · 仓库: {{ detail.repoPath }}</template>
      </div>
    </div>

    <div class="detail-header-actions">
      <button
        v-if="isTaskActiveStatus(detail.status)"
        class="btn btn-danger"
        type="button"
        :disabled="cancelling"
        @click="emit('cancel-task')"
      >
        {{ cancelling ? "正在中止..." : "中止评审" }}
      </button>
      <button class="btn btn-secondary" type="button" @click="emit('rerun-task')">
        基于此任务参数重跑
      </button>
    </div>
  </div>
</template>
