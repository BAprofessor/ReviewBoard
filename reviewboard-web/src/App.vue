<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from "vue";
import * as api from "./api/reviewApi";
import TopBar from "./components/TopBar.vue";
import TaskSidebar from "./components/TaskSidebar.vue";
import ReviewComposer from "./components/ReviewComposer.vue";
import ProgressTheater from "./components/ProgressTheater.vue";
import SplitReviewPane from "./components/SplitReviewPane.vue";
import DebateArena from "./components/DebateArena.vue";
import ReportExporter from "./components/ReportExporter.vue";
import ObservabilityPanel from "./components/ObservabilityPanel.vue";
import CompareModal from "./components/CompareModal.vue";
import { RUN_MODE_LABEL, formatTime, getStatusMeta, isTaskActiveStatus, isTaskTerminalStatus } from "./utils/formatters";

const TABS = [
  { key: "review", label: "原文对照看问题" },
  { key: "debate", label: "意见分歧与裁决" },
  { key: "report", label: "完整评审报告" },
  { key: "observability", label: "关键模块与调用明细" }
];
const SSE_EVENTS = [
  "STAGE_CHANGED", "ROLE_STATUS", "VERIFY_SUMMARY", "CONFLICT_SUMMARY",
  "TASK_COMPLETED", "TASK_FAILED", "TASK_CANCELLED", "SNAPSHOT_TERMINAL"
];
const TERMINAL_EVENTS = new Set(["TASK_COMPLETED", "TASK_FAILED", "TASK_CANCELLED", "SNAPSHOT_TERMINAL"]);

const theme = ref(localStorage.getItem("rb-theme") || "dark");
const health = ref(null), healthFailed = ref(false);
const tasks = ref([]), selectedTaskId = ref(null), viewMode = ref("composer");
const detail = ref(null), chunks = ref([]), findings = ref([]), conflicts = ref([]), telemetry = ref([]), reportMarkdown = ref("");
const activeTab = ref("review"), focusedFindingId = ref(null), selectedEntityFilter = ref("");
const liveStage = ref(null), liveMessage = ref(""), liveTokens = ref(0), roleProgress = reactive({}), sseConnected = ref(false);
const submitting = ref(false), cancelling = ref(false), deleting = ref(false), compareOpen = ref(false);
const pendingDeleteIds = ref([]), toasts = ref([]);
const sidebarRef = ref(null), composerRef = ref(null);
let sseHandle = null, pollTimer = null, toastSeq = 0;

function applyTheme(next) {
  theme.value = next;
  next === "light"
    ? document.documentElement.setAttribute("data-theme", "light")
    : document.documentElement.removeAttribute("data-theme");
  localStorage.setItem("rb-theme", next);
}

function showToast(msg) {
  const id = ++toastSeq;
  toasts.value.push({ id, msg });
  setTimeout(() => { toasts.value = toasts.value.filter((t) => t.id !== id); }, 3200);
}

function stopLiveStreams() {
  sseHandle?.close(); sseHandle = null;
  if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
  sseConnected.value = false;
}

async function loadHealth() {
  try { health.value = await api.fetchHealth(); healthFailed.value = false; }
  catch (_) { healthFailed.value = true; }
}

async function loadTasks(autoSelectFirst = false) {
  try {
    tasks.value = await api.fetchTasks(50);
    if (autoSelectFirst && !selectedTaskId.value && tasks.value.length) await selectTask(tasks.value[0].taskId);
  } catch (err) { showToast("加载历史任务失败: " + err.message); }
}

function showComposerView() {
  stopLiveStreams();
  selectedTaskId.value = null;
  viewMode.value = "composer";
}

async function refreshSelectedTaskData() {
  const taskId = selectedTaskId.value;
  if (!taskId) return;
  try {
    const d = await api.fetchTaskDetail(taskId);
    if (selectedTaskId.value !== taskId) return;
    detail.value = d;
    liveStage.value = d.currentStage;
    liveTokens.value = Math.max(liveTokens.value, d.totalTokens || 0);

    const [c, f, cf, tm] = await Promise.all([
      api.fetchTaskChunks(taskId), api.fetchTaskFindings(taskId),
      api.fetchTaskConflicts(taskId), api.fetchTaskTelemetry(taskId)
    ]);
    if (selectedTaskId.value !== taskId) return;
    chunks.value = c || []; findings.value = f || []; conflicts.value = cf || []; telemetry.value = tm || [];
    if (isTaskTerminalStatus(d.status) && d.status !== "CANCELLED") {
      reportMarkdown.value = await api.fetchTaskReport(taskId).catch(() => d.reportMarkdown || "");
    } else {
      reportMarkdown.value = d.reportMarkdown || "";
    }
  } catch (err) { showToast("加载任务详情失败: " + err.message); }
}

function startLiveTracking(taskId) {
  sseConnected.value = true;
  try {
    const es = api.subscribeReviewEvents(taskId);
    sseHandle = es;
    const onPayload = (raw) => {
      try {
        const ev = JSON.parse(raw.data);
        if (ev.stage) liveStage.value = ev.stage;
        if (ev.message) liveMessage.value = ev.message;
        if (typeof ev.usedTokens === "number" && ev.usedTokens > liveTokens.value) liveTokens.value = ev.usedTokens;
        if (ev.eventType === "ROLE_STATUS" && ev.role) {
          roleProgress[ev.role] = { status: ev.status, findingCount: ev.data?.findingCount || 0, note: ev.message || "" };
        }
        if (TERMINAL_EVENTS.has(ev.eventType)) {
          stopLiveStreams();
          refreshSelectedTaskData().then(() => loadTasks(false));
        }
      } catch (_) {}
    };
    SSE_EVENTS.forEach((t) => es.addEventListener(t, onPayload));
  } catch (_) {}

  pollTimer = setInterval(async () => {
    if (!selectedTaskId.value) return;
    await refreshSelectedTaskData();
    if (detail.value && isTaskTerminalStatus(detail.value.status)) { stopLiveStreams(); loadTasks(false); }
  }, 2500);
}

async function selectTask(taskId) {
  stopLiveStreams();
  selectedTaskId.value = taskId; viewMode.value = "detail"; activeTab.value = "review";
  focusedFindingId.value = null; selectedEntityFilter.value = "";
  liveStage.value = null; liveMessage.value = ""; liveTokens.value = 0;
  Object.keys(roleProgress).forEach((k) => delete roleProgress[k]);
  await refreshSelectedTaskData();
  if (detail.value && isTaskActiveStatus(detail.value.status)) startLiveTracking(taskId);
}

async function handleSubmitReview(payload) {
  submitting.value = true;
  try {
    const resp = await api.submitReviewAsync(payload);
    showToast(resp.reused ? `方案内容一致，直接复用历史结果 #${resp.taskId}` : `已启动任务 #${resp.taskId}，正在实时跟踪进度`);
    await loadTasks(false);
    await selectTask(resp.taskId);
  } catch (err) { showToast("提交评审失败: " + err.message); }
  finally { submitting.value = false; }
}

async function handleCancelTask() {
  if (!detail.value || cancelling.value) return;
  cancelling.value = true;
  try {
    await api.cancelReview(detail.value.taskId);
    stopLiveStreams();
    showToast(`已中止任务 #${detail.value.taskId}`);
    await refreshSelectedTaskData();
    await loadTasks(false);
  } catch (err) { showToast("中止失败: " + err.message); }
  finally { cancelling.value = false; }
}

function handleRerunTask() {
  if (!detail.value) return;
  const snapDetail = detail.value, snapChunks = [...chunks.value];
  showComposerView();
  setTimeout(() => composerRef.value?.fillFromTask(snapDetail, snapChunks), 0);
}

function handleOpenCompare() {
  if (tasks.value.length < 2) return showToast("至少需要 2 条历史任务才能对比版本");
  compareOpen.value = true;
}

async function confirmBatchDelete() {
  if (!pendingDeleteIds.value.length || deleting.value) return;
  deleting.value = true;
  try {
    const res = await api.batchDeleteReviews(pendingDeleteIds.value);
    const deletedSet = new Set(res.deletedIds || pendingDeleteIds.value);
    showToast(`已删除 ${res.deletedCount} 条历史任务`);
    pendingDeleteIds.value = [];
    sidebarRef.value?.clearSelectionAndExit();
    if (selectedTaskId.value && deletedSet.has(selectedTaskId.value)) {
      detail.value = null;
      showComposerView();
    }
    await loadTasks(false);
  } catch (err) { showToast("批量删除失败: " + err.message); }
  finally { deleting.value = false; }
}

const kpis = computed(() => {
  const fs = findings.value, total = fs.length;
  const count = (sev) => fs.filter((f) => f.finalSeverity === sev).length;
  const verified = fs.filter((f) => f.evidenceVerified).length;
  const contradicts = conflicts.value.filter((c) => c.relation === "CONTRADICT").length;
  return [
    { label: "确认的问题数", value: total, sub: `阻塞 ${count("BLOCKER")} · 建议 ${count("SUGGESTION")} · 提示 ${count("INFO")}` },
    { label: "原文证据核对率", value: total ? `${((verified * 100) / total).toFixed(1)}%` : "—", sub: `${verified} / ${total} 条在原文中找到依据` },
    { label: "观点交锋 / 对立分歧", value: `${conflicts.value.length} / ${contradicts}`, sub: `共比对 ${conflicts.value.length} 组同模块意见` },
    { label: "方案分段 / 关键模块", value: `${chunks.value.length} / ${(detail.value?.canonicalEntities || []).length}`, sub: `检索方式：${chunks.value.some((c) => c.hasEmbedding) ? "语义 + 关键词" : "纯关键词兜底"}` }
  ];
});

onMounted(() => { applyTheme(theme.value); loadHealth(); loadTasks(true); });
onUnmounted(stopLiveStreams);
</script>

<template>
  <div class="app-shell">
    <TopBar
      :health="health" :health-failed="healthFailed" :theme="theme"
      @open-compare="handleOpenCompare"
      @toggle-theme="applyTheme(theme === 'light' ? 'dark' : 'light')"
      @new-review="showComposerView"
    />

    <div class="workspace-body">
      <TaskSidebar
        ref="sidebarRef" :tasks="tasks" :selected-task-id="selectedTaskId" :deleting="deleting"
        @select-task="selectTask" @refresh="loadTasks(false)" @delete-selected="(ids) => (pendingDeleteIds = ids)"
      />

      <main class="main-panel">
        <ReviewComposer v-if="viewMode === 'composer'" ref="composerRef" :submitting="submitting" @submit="handleSubmitReview" />

        <section v-else-if="detail" class="detail-view">
          <div class="detail-header card">
            <div class="detail-title-wrap">
              <div class="detail-title-row">
                <h1>{{ detail.docName }}</h1>
                <span class="badge badge-neutral">v{{ detail.runVersion }}</span>
                <span class="badge badge-info">{{ RUN_MODE_LABEL[detail.runMode] || detail.runMode }}</span>
                <span class="badge" :class="getStatusMeta(detail.status).cls">{{ getStatusMeta(detail.status).label }}</span>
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
              <button v-if="isTaskActiveStatus(detail.status)" class="btn btn-danger" type="button" :disabled="cancelling" @click="handleCancelTask">
                {{ cancelling ? "正在中止..." : "中止评审" }}
              </button>
              <button class="btn btn-secondary" type="button" @click="handleRerunTask">基于此任务参数重跑</button>
            </div>
          </div>

          <ProgressTheater
            :detail="detail" :health="health" :live-stage="liveStage"
            :live-message="liveMessage" :live-tokens="liveTokens" :role-progress="roleProgress" :findings="findings"
          />

          <div class="kpi-strip">
            <div v-for="k in kpis" :key="k.label" class="kpi-card">
              <div class="kpi-label">{{ k.label }}</div>
              <div class="kpi-value">{{ k.value }}</div>
              <div class="muted small">{{ k.sub }}</div>
            </div>
          </div>

          <div v-if="detail.degradeNotes" class="degrade-banner">
            <strong>⚠️ 执行提醒：</strong>{{ detail.degradeNotes }}
          </div>

          <div class="tabs-bar">
            <button
              v-for="tab in TABS" :key="tab.key" class="tab-btn"
              :class="{ active: activeTab === tab.key }" type="button" @click="activeTab = tab.key"
            >{{ tab.label }}</button>
          </div>

          <SplitReviewPane
            v-show="activeTab === 'review'" :chunks="chunks" :findings="findings"
            :canonical-entities="detail.canonicalEntities || []"
            v-model:focused-finding-id="focusedFindingId" v-model:selected-entity-filter="selectedEntityFilter"
          />
          <DebateArena v-show="activeTab === 'debate'" :conflicts="conflicts" :findings="findings" />
          <ReportExporter
            v-show="activeTab === 'report'" :detail="detail" :chunks="chunks" :findings="findings"
            :conflicts="conflicts" :telemetry="telemetry" :report-markdown="reportMarkdown" @toast="showToast"
          />
          <ObservabilityPanel
            v-show="activeTab === 'observability'" :canonical-entities="detail.canonicalEntities || []"
            :findings="findings" :telemetry="telemetry"
            @jump-entity="(id) => { selectedEntityFilter = id; activeTab = 'review'; }"
          />
        </section>
      </main>
    </div>

    <CompareModal :open="compareOpen" :tasks="tasks" @close="compareOpen = false" @toast="showToast" />

    <div v-if="pendingDeleteIds.length" class="modal-backdrop" role="dialog" aria-modal="true" @click.self="pendingDeleteIds = []">
      <div class="modal-card modal-card-sm">
        <div class="modal-header"><h2>批量删除历史任务</h2></div>
        <div class="muted">确认永久删除选中的 {{ pendingDeleteIds.length }} 条历史任务及其评审记录？删除后无法恢复。</div>
        <div class="modal-actions">
          <button class="btn btn-secondary" type="button" :disabled="deleting" @click="pendingDeleteIds = []">取消</button>
          <button class="btn btn-danger-solid" type="button" :disabled="deleting" @click="confirmBatchDelete">
            {{ deleting ? "处理中..." : "确认删除" }}
          </button>
        </div>
      </div>
    </div>

    <div class="toast-container">
      <div v-for="t in toasts" :key="t.id" class="toast">{{ t.msg }}</div>
    </div>
  </div>
</template>
