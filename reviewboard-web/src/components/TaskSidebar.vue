<script setup>
import { computed, ref } from "vue";
import { RUN_MODE_LABEL, getStatusMeta, isTaskActiveStatus } from "../utils/formatters";

const props = defineProps({
  tasks: { type: Array, default: () => [] },
  selectedTaskId: { type: Number, default: null },
  deleting: { type: Boolean, default: false }
});

const emit = defineEmits(["select-task", "refresh", "delete-selected"]);

const searchQuery = ref("");
const manageMode = ref(false);
const selectedIds = ref([]);

const filteredTasks = computed(() => {
  const q = searchQuery.value.trim().toLowerCase();
  if (!q) return props.tasks;
  return props.tasks.filter(
    (t) => String(t.taskId).includes(q) || (t.docName || "").toLowerCase().includes(q)
  );
});

const deletableIds = computed(() =>
  filteredTasks.value.filter((t) => !isTaskActiveStatus(t.status)).map((t) => t.taskId)
);

const allSelected = computed(
  () => deletableIds.value.length > 0 && deletableIds.value.every((id) => selectedIds.value.includes(id))
);

function toggleManageMode() {
  manageMode.value = !manageMode.value;
  selectedIds.value = [];
}

function toggleSelectAll() {
  if (allSelected.value) {
    selectedIds.value = [];
  } else {
    selectedIds.value = [...deletableIds.value];
  }
}

function toggleTaskSelection(task) {
  if (isTaskActiveStatus(task.status)) return;
  const idx = selectedIds.value.indexOf(task.taskId);
  if (idx >= 0) {
    selectedIds.value = selectedIds.value.filter((id) => id !== task.taskId);
  } else {
    selectedIds.value = [...selectedIds.value, task.taskId];
  }
}

function handleTaskClick(task) {
  if (manageMode.value) {
    toggleTaskSelection(task);
  } else {
    emit("select-task", task.taskId);
  }
}

function handleRequestDelete() {
  if (selectedIds.value.length === 0) return;
  emit("delete-selected", [...selectedIds.value]);
}

function clearSelectionAndExit() {
  selectedIds.value = [];
  manageMode.value = false;
}

defineExpose({ clearSelectionAndExit });
</script>

<template>
  <aside class="sidebar">
    <div class="sidebar-header">
      <span class="sidebar-title">历史评审任务</span>
      <div class="sidebar-header-actions">
        <button
          v-if="!manageMode"
          class="btn btn-xs btn-ghost"
          type="button"
          title="重新加载历史列表"
          @click="emit('refresh')"
        >
          ↻
        </button>
        <button
          class="btn btn-xs"
          :class="manageMode ? 'btn-secondary' : 'btn-ghost'"
          type="button"
          @click="toggleManageMode"
        >
          {{ manageMode ? "完成" : "管理" }}
        </button>
      </div>
    </div>

    <div class="sidebar-search">
      <input v-model="searchQuery" type="search" placeholder="搜索文档名或 #ID...">
    </div>

    <div v-if="manageMode" class="sidebar-manage-bar">
      <label class="checkbox-field" style="font-size: 12px">
        <input
          type="checkbox"
          :checked="allSelected"
          :disabled="deletableIds.length === 0"
          @change="toggleSelectAll"
        >
        <span>全选可删 ({{ selectedIds.length }})</span>
      </label>
      <button
        class="btn btn-xs btn-danger"
        type="button"
        :disabled="selectedIds.length === 0 || deleting"
        @click="handleRequestDelete"
      >
        {{ deleting ? "删除中..." : `删除所选 (${selectedIds.length})` }}
      </button>
    </div>

    <div class="task-list">
      <div v-if="filteredTasks.length === 0" class="empty-hint">暂无匹配的历史任务</div>
      <div
        v-for="t in filteredTasks"
        :key="t.taskId"
        class="task-item"
        :class="{ active: !manageMode && selectedTaskId === t.taskId }"
        @click="handleTaskClick(t)"
      >
        <input
          v-if="manageMode"
          class="task-item-check"
          type="checkbox"
          :checked="selectedIds.includes(t.taskId)"
          :disabled="isTaskActiveStatus(t.status)"
          :title="isTaskActiveStatus(t.status) ? '评审中任务不可直接删除，请先中止' : '选中此任务'"
          @click.stop="toggleTaskSelection(t)"
        >
        <div class="task-item-body">
          <div class="task-item-top">
            <div class="task-item-name" :title="t.docName">{{ t.docName }}</div>
            <span class="badge" :class="getStatusMeta(t.status).cls">{{ getStatusMeta(t.status).label }}</span>
          </div>
          <div class="task-item-meta">
            <span>#{{ t.taskId }} · v{{ t.runVersion }} · {{ RUN_MODE_LABEL[t.runMode] || t.runMode }}</span>
            <span>{{ Number(t.totalTokens || 0).toLocaleString() }} tok</span>
          </div>
        </div>
      </div>
    </div>
  </aside>
</template>
