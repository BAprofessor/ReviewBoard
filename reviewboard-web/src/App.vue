<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from "vue";
import {
  batchDeleteReviews,
  cancelReview,
  fetchHealth,
  fetchTaskChunks,
  fetchTaskConflicts,
  fetchTaskDetail,
  fetchTaskFindings,
  fetchTaskReport,
  fetchTaskTelemetry,
  fetchTasks,
  submitReviewAsync,
  subscribeReviewEvents
} from "./api/reviewApi";
import TopBar from "./components/TopBar.vue";
import TaskSidebar from "./components/TaskSidebar.vue";
import ReviewComposer from "./components/ReviewComposer.vue";
import TaskDetailHeader from "./components/TaskDetailHeader.vue";
import ProgressTheater from "./components/ProgressTheater.vue";
import SplitReviewPane from "./components/SplitReviewPane.vue";
import DebateArena from "./components/DebateArena.vue";
import ReportExporter from "./components/ReportExporter.vue";
import ObservabilityPanel from "./components/ObservabilityPanel.vue";
import CompareModal from "./components/CompareModal.vue";
import ConfirmDialog from "./components/ConfirmDialog.vue";
import { isTaskActiveStatus, isTaskTerminalStatus } from "./utils/formatters";

const theme = ref(localStorage.getItem("rb-theme") || "dark");
const health = ref(null);
const healthFailed = ref(false);
const tasks = ref([]);
const selectedTaskId = ref(null);
const viewMode = ref("composer"); // 'composer' | 'detail'

const detail = ref(null);
const chunks = ref([]);
const findings = ref([]);
const conflicts = ref([]);
const telemetry = ref([]);
const reportMarkdown = ref("");

const activeTab = ref("review");
const focusedFindingId = ref(null);
const selectedEntityFilter = ref("");

const liveStage = ref(null);
const liveMessage = ref("");
const liveTokens = ref(0);
const roleProgress = reactive({});
const sseConnected = ref(false);

const submitting = ref(false);
const cancelling = ref(false);
const deleting = ref(false);
const compareOpen = ref(false);
const pendingDeleteIds = ref([]);
const toasts = ref([]);

const sidebarRef = ref(null);
const composerRef = ref(null);

let sseHandle = null;
let pollTimer = null;
let toastSeq = 0;

function applyTheme(next) {
  theme.value = next;
  if (next === "light") {
    document.documentElement.setAttribute("data-theme", "light");
  } else {
    document.documentElement.removeAttribute("data-theme");
  }
  localStorage.setItem("rb-theme", next);
}

function toggleTheme() {
  applyTheme(theme.value === "light" ? "dark" : "light");
}

function showToast(msg) {
  const id = ++toastSeq;
  toasts.value.push({ id, msg });
  setTimeout(() => {
    toasts.value = toasts.value.filter((t) => t.id !== id);
  }, 3200);
}

function stopLiveStreams() {
  if (sseHandle) {
    sseHandle.close();
    sseHandle = null;
  }
  if (pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
  sseConnected.value = false;
}

async function loadHealth() {
  try {
    health.value = await fetchHealth();
    healthFailed.value = false;
  } catch (_) {
    healthFailed.value = true;
  }
}

async function loadTasks(autoSelectFirst = false) {
  try {
    tasks.value = await fetchTasks(50);
    if (autoSelectFirst && !selectedTaskId.value && tasks.value.length > 0) {
      await selectTask(tasks.value[0].taskId);
    }
  } catch (err) {
    showToast("加载历史任务失败: " + err.message);
  }
}

function showComposerView() {
  stopLiveStreams();
  selectedTaskId.value = null;
  viewMode.value = "composer";
}

function clearRoleProgress() {
  for (const key of Object.keys(roleProgress)) {
    delete roleProgress[key];
  }
}

async function refreshSelectedTaskData() {
  const taskId = selectedTaskId.value;
  if (!taskId) return;
  try {
    const d = await fetchTaskDetail(taskId);
    if (selectedTaskId.value !== taskId) return;
    detail.value = d;
    liveStage.value = d.currentStage;
    liveTokens.value = Math.max(liveTokens.value, d.totalTokens || 0);

    const terminal = isTaskTerminalStatus(d.status);
    const [c, f, cf, tm] = await Promise.all([
      fetchTaskChunks(taskId),
      fetchTaskFindings(taskId),
      fetchTaskConflicts(taskId),
      fetchTaskTelemetry(taskId)
    ]);
    if (selectedTaskId.value !== taskId) return;
    chunks.value = c || [];
    findings.value = f || [];
    conflicts.value = cf || [];
    telemetry.value = tm || [];

    if (terminal && d.status !== "CANCELLED") {
      try {
        reportMarkdown.value = await fetchTaskReport(taskId);
      } catch (_) {
        reportMarkdown.value = d.reportMarkdown || "";
      }
    } else {
      reportMarkdown.value = d.reportMarkdown || "";
    }
  } catch (err) {
    showToast("加载任务详情失败: " + err.message);
  }
}

function startLiveTracking(taskId) {
  sseConnected.value = true;
  try {
    const es = subscribeReviewEvents(taskId);
    sseHandle = es;

    const handlePayload = (raw) => {
      try {
        const ev = JSON.parse(raw.data);
        if (ev.stage) liveStage.value = ev.stage;
        if (ev.message) liveMessage.value = ev.message;
        if (typeof ev.usedTokens === "number" && ev.usedTokens > liveTokens.value) {
          liveTokens.value = ev.usedTokens;
        }
        if (ev.eventType === "ROLE_STATUS" && ev.role) {
          roleProgress[ev.role] = {
            status: ev.status,
            findingCount: ev.data?.findingCount || 0,
            note: ev.message || ""
          };
        }
        if (
          ev.eventType === "TASK_COMPLETED" ||
          ev.eventType === "TASK_FAILED" ||
          ev.eventType === "TASK_CANCELLED" ||
          ev.eventType === "SNAPSHOT_TERMINAL"
        ) {
          stopLiveStreams();
          refreshSelectedTaskData().then(() => loadTasks(false));
        }
      } catch (_) {
        // ignore malformed event
      }
    };

    [
      "STAGE_CHANGED",
      "ROLE_STATUS",
      "VERIFY_SUMMARY",
      "CONFLICT_SUMMARY",
      "TASK_COMPLETED",
      "TASK_FAILED",
      "TASK_CANCELLED",
      "SNAPSHOT_TERMINAL"
    ].forEach((type) => es.addEventListener(type, handlePayload));
  } catch (_) {
    // fallback to polling
  }

  pollTimer = setInterval(async () => {
    if (!selectedTaskId.value) return;
    await refreshSelectedTaskData();
    if (detail.value && isTaskTerminalStatus(detail.value.status)) {
      stopLiveStreams();
      loadTasks(false);
    }
  }, 2500);
}

async function selectTask(taskId) {
  stopLiveStreams();
  selectedTaskId.value = taskId;
  viewMode.value = "detail";
  activeTab.value = "review";
  focusedFindingId.value = null;
  selectedEntityFilter.value = "";
  liveStage.value = null;
  liveMessage.value = "";
  liveTokens.value = 0;
  clearRoleProgress();

  await refreshSelectedTaskData();
  if (detail.value && isTaskActiveStatus(detail.value.status)) {
    startLiveTracking(taskId);
  }
}

async function handleSubmitReview(payload) {
  submitting.value = true;
  try {
    const resp = await submitReviewAsync(payload);
    showToast(
      resp.reused
        ? `方案内容一致，直接复用历史结果 #${resp.taskId}`
        : `已启动任务 #${resp.taskId}，正在实时跟踪进度`
    );
    await loadTasks(false);
    await selectTask(resp.taskId);
  } catch (err) {
    showToast("提交评审失败: " + err.message);
  } finally {
    submitting.value = false;
  }
}

async function handleCancelTask() {
  if (!detail.value || cancelling.value) return;
  cancelling.value = true;
  try {
    await cancelReview(detail.value.taskId);
    stopLiveStreams();
    showToast(`已中止任务 #${detail.value.taskId}`);
    await refreshSelectedTaskData();
    await loadTasks(false);
  } catch (err) {
    showToast("中止失败: " + err.message);
  } finally {
    cancelling.value = false;
  }
}

function handleRerunTask() {
  if (!detail.value) return;
  const snapshotDetail = detail.value;
  const snapshotChunks = [...chunks.value];
  showComposerView();
  setTimeout(() => {
    composerRef.value?.fillFromTask(snapshotDetail, snapshotChunks);
  }, 0);
}

function handleOpenCompare() {
  if (tasks.value.length < 2) {
    showToast("至少需要 2 条历史任务才能对比版本");
    return;
  }
  compareOpen.value = true;
}

function requestBatchDelete(ids) {
  pendingDeleteIds.value = ids;
}

async function confirmBatchDelete() {
  if (pendingDeleteIds.value.length === 0 || deleting.value) return;
  deleting.value = true;
  try {
    const res = await batchDeleteReviews(pendingDeleteIds.value);
    const deletedSet = new Set(res.deletedIds || pendingDeleteIds.value);
    showToast(`已删除 ${res.deletedCount} 条历史任务`);
    pendingDeleteIds.value = [];
    sidebarRef.value?.clearSelectionAndExit();

    if (selectedTaskId.value && deletedSet.has(selectedTaskId.value)) {
      stopLiveStreams();
      selectedTaskId.value = null;
      detail.value = null;
      viewMode.value = "composer";
    }
    await loadTasks(false);
  } catch (err) {
    showToast("批量删除失败: " + err.message);
  } finally {
    deleting.value = false;
  }
}

function handleJumpEntity(entityId) {
  selectedEntityFilter.value = entityId;
  activeTab.value = "review";
}

const kpis = computed(() => {
  const total = findings.value.length;
  const blocker = findings.value.filter((f) => f.finalSeverity === "BLOCKER").length;
  const suggestion = findings.value.filter((f) => f.finalSeverity === "SUGGESTION").length;
  const info = findings.value.filter((f) => f.finalSeverity === "INFO").length;
  const verified = findings.value.filter((f) => f.evidenceVerified).length;
  const contradicts = conflicts.value.filter((c) => c.relation === "CONTRADICT").length;
  const entitiesCount = (detail.value?.canonicalEntities || []).length;
  const vectorOn = chunks.value.some((c) => c.hasEmbedding);
  return {
    total,
    blocker,
    suggestion,
    info,
    verified,
    verifyRate: total === 0 ? "—" : `${((verified * 100) / total).toFixed(1)}%`,
    conflictsCount: conflicts.value.length,
    contradicts,
    chunksCount: chunks.value.length,
    entitiesCount,
    vectorOn
  };
});

onMounted(() => {
  applyTheme(theme.value);
  loadHealth();
  loadTasks(true);
});

onUnmounted(() => {
  stopLiveStreams();
});
</script>

<template>
  <div class="app-shell">
    <TopBar
      :health="health"
      :health-failed="healthFailed"
      :theme="theme"
      @open-compare="handleOpenCompare"
      @toggle-theme="toggleTheme"
      @new-review="showComposerView"
    />

    <div class="workspace-body">
      <TaskSidebar
        ref="sidebarRef"
        :tasks="tasks"
        :selected-task-id="selectedTaskId"
        :deleting="deleting"
        @select-task="selectTask"
        @refresh="loadTasks(false)"
        @delete-selected="requestBatchDelete"
      />

      <main class="main-panel">
        <ReviewComposer
          v-if="viewMode === 'composer'"
          ref="composerRef"
          :submitting="submitting"
          @submit="handleSubmitReview"
        />

        <section v-else-if="detail" class="detail-view">
          <TaskDetailHeader
            :detail="detail"
            :sse-connected="sseConnected"
            :cancelling="cancelling"
            @cancel-task="handleCancelTask"
            @rerun-task="handleRerunTask"
          />

          <ProgressTheater
            :detail="detail"
            :health="health"
            :live-stage="liveStage"
            :live-message="liveMessage"
            :live-tokens="liveTokens"
            :role-progress="roleProgress"
            :findings="findings"
          />

          <div class="kpi-strip">
            <div class="kpi-card">
              <div class="kpi-label">确认的问题数</div>
              <div class="kpi-value">{{ kpis.total }}</div>
              <div class="muted small">
                阻塞 {{ kpis.blocker }} · 建议 {{ kpis.suggestion }} · 提示 {{ kpis.info }}
              </div>
            </div>
            <div class="kpi-card">
              <div class="kpi-label">原文证据核对率</div>
              <div class="kpi-value">{{ kpis.verifyRate }}</div>
              <div class="muted small">{{ kpis.verified }} / {{ kpis.total }} 条在原文中找到依据</div>
            </div>
            <div class="kpi-card">
              <div class="kpi-label">观点交锋 / 对立分歧</div>
              <div class="kpi-value">{{ kpis.conflictsCount }} / {{ kpis.contradicts }}</div>
              <div class="muted small">共比对 {{ kpis.conflictsCount }} 组同模块意见</div>
            </div>
            <div class="kpi-card">
              <div class="kpi-label">方案分段 / 关键模块</div>
              <div class="kpi-value">{{ kpis.chunksCount }} / {{ kpis.entitiesCount }}</div>
              <div class="muted small">检索方式：{{ kpis.vectorOn ? "语义 + 关键词" : "纯关键词兜底" }}</div>
            </div>
          </div>

          <div v-if="detail.degradeNotes" class="degrade-banner">
            <strong>⚠️ 执行提醒：</strong>{{ detail.degradeNotes }}
          </div>

          <div class="tabs-bar">
            <button
              v-for="tab in [
                { key: 'review', label: '原文对照看问题' },
                { key: 'debate', label: '意见分歧与裁决' },
                { key: 'report', label: '完整评审报告' },
                { key: 'observability', label: '关键模块与调用明细' }
              ]"
              :key="tab.key"
              class="tab-btn"
              :class="{ active: activeTab === tab.key }"
              type="button"
              @click="activeTab = tab.key"
            >
              {{ tab.label }}
            </button>
          </div>

          <SplitReviewPane
            v-show="activeTab === 'review'"
            :chunks="chunks"
            :findings="findings"
            :canonical-entities="detail.canonicalEntities || []"
            v-model:focused-finding-id="focusedFindingId"
            v-model:selected-entity-filter="selectedEntityFilter"
          />

          <DebateArena
            v-show="activeTab === 'debate'"
            :conflicts="conflicts"
            :findings="findings"
          />

          <ReportExporter
            v-show="activeTab === 'report'"
            :detail="detail"
            :chunks="chunks"
            :findings="findings"
            :conflicts="conflicts"
            :telemetry="telemetry"
            :report-markdown="reportMarkdown"
            @toast="showToast"
          />

          <ObservabilityPanel
            v-show="activeTab === 'observability'"
            :canonical-entities="detail.canonicalEntities || []"
            :findings="findings"
            :telemetry="telemetry"
            @jump-entity="handleJumpEntity"
          />
        </section>
      </main>
    </div>

    <CompareModal :open="compareOpen" :tasks="tasks" @close="compareOpen = false" @toast="showToast" />

    <ConfirmDialog
      :open="pendingDeleteIds.length > 0"
      title="批量删除历史任务"
      :message="`确认永久删除选中的 ${pendingDeleteIds.length} 条历史任务及其评审记录？删除后无法恢复。`"
      confirm-text="确认删除"
      :loading="deleting"
      @confirm="confirmBatchDelete"
      @cancel="pendingDeleteIds = []"
    />

    <div class="toast-container">
      <div v-for="t in toasts" :key="t.id" class="toast">{{ t.msg }}</div>
    </div>
  </div>
</template>
