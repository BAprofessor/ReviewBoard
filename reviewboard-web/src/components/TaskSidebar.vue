<script setup>
import { computed, ref } from "vue";
import { RUN_MODE_LABEL, getStatusMeta, isTaskActiveStatus } from "../utils/formatters";

const props = defineProps({ tasks: { type: Array, default: () => [] }, selectedTaskId: { type: Number, default: null }, deleting: Boolean });
const emit = defineEmits(["select-task", "refresh", "delete-selected"]);

const searchQuery = ref(""), manageMode = ref(false), selectedIds = ref([]);

const filteredTasks = computed(() => {
  const q = searchQuery.value.trim().toLowerCase();
  return q ? props.tasks.filter((t) => String(t.taskId).includes(q) || (t.docName || "").toLowerCase().includes(q)) : props.tasks;
});
const deletableIds = computed(() => filteredTasks.value.filter((t) => !isTaskActiveStatus(t.status)).map((t) => t.taskId));
const allSelected = computed(() => deletableIds.value.length > 0 && deletableIds.value.every((id) => selectedIds.value.includes(id)));

function toggleManageMode() { manageMode.value = !manageMode.value; selectedIds.value = []; }
function toggleSelectAll() { selectedIds.value = allSelected.value ? [] : [...deletableIds.value]; }
function toggleTaskSelection(t) {
  if (isTaskActiveStatus(t.status)) return;
  selectedIds.value = selectedIds.value.includes(t.taskId)
    ? selectedIds.value.filter((id) => id !== t.taskId)
    : [...selectedIds.value, t.taskId];
}
function handleTaskClick(t) { manageMode.value ? toggleTaskSelection(t) : emit("select-task", t.taskId); }
function clearSelectionAndExit() { selectedIds.value = []; manageMode.value = false; }
defineExpose({ clearSelectionAndExit });
</script>

<template>
  <aside class="sidebar">
    <div class="sidebar-header">
      <span class="sidebar-title">历史评审任务</span>
      <div class="sidebar-header-actions">
        <button v-if="!manageMode" class="btn btn-xs btn-ghost" type="button" title="重新加载历史列表" @click="emit('refresh')">↻</button>
        <button class="btn btn-xs" :class="manageMode ? 'btn-secondary' : 'btn-ghost'" type="button" @click="toggleManageMode">
          {{ manageMode ? "完成" : "管理" }}
        </button>
      </div>
    </div>

    <div class="sidebar-search"><input v-model="searchQuery" type="search" placeholder="搜索文档名或 #ID..."></div>

    <div v-if="manageMode" class="sidebar-manage-bar">
      <label class="checkbox-field">
        <input type="checkbox" :checked="allSelected" :disabled="!deletableIds.length" @change="toggleSelectAll">
        <span>全选可删 ({{ selectedIds.length }})</span>
      </label>
      <button class="btn btn-xs btn-danger" type="button" :disabled="!selectedIds.length || deleting" @click="emit('delete-selected', [...selectedIds])">
        {{ deleting ? "删除中..." : `删除所选 (${selectedIds.length})` }}
      </button>
    </div>

    <div class="task-list">
      <div v-if="!filteredTasks.length" class="empty-hint">暂无匹配的历史任务</div>
      <div
        v-for="t in filteredTasks" :key="t.taskId" class="task-item"
        :class="{ active: !manageMode && selectedTaskId === t.taskId }" @click="handleTaskClick(t)"
      >
        <input
          v-if="manageMode" class="task-item-check" type="checkbox"
          :checked="selectedIds.includes(t.taskId)" :disabled="isTaskActiveStatus(t.status)"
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
