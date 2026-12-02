<script setup>
import { computed, ref } from "vue";
import { downloadTextFile, renderMarkdownSafe } from "../utils/formatters";

const props = defineProps({
  detail: { type: Object, required: true },
  chunks: { type: Array, default: () => [] },
  findings: { type: Array, default: () => [] },
  conflicts: { type: Array, default: () => [] },
  telemetry: { type: Array, default: () => [] },
  reportMarkdown: { type: String, default: "" }
});

const emit = defineEmits(["toast"]);

const mode = ref("preview");

const structuredJson = computed(() =>
  JSON.stringify(
    {
      task: props.detail,
      chunks: props.chunks,
      findings: props.findings,
      conflicts: props.conflicts,
      telemetry: props.telemetry
    },
    null,
    2
  )
);

const renderedHtml = computed(() => renderMarkdownSafe(props.reportMarkdown));

async function copyCurrent() {
  const text = mode.value === "json" ? structuredJson.value : props.reportMarkdown || "";
  if (!text) return;
  await navigator.clipboard.writeText(text);
  emit("toast", "已复制到剪贴板");
}

function downloadMd() {
  if (!props.reportMarkdown || !props.detail) return;
  downloadTextFile(
    `review-${props.detail.taskId}-v${props.detail.runVersion}.md`,
    props.reportMarkdown,
    "text/markdown;charset=utf-8"
  );
}

function downloadJson() {
  if (!props.detail) return;
  downloadTextFile(
    `review-${props.detail.taskId}-v${props.detail.runVersion}.json`,
    structuredJson.value,
    "application/json;charset=utf-8"
  );
}
</script>

<template>
  <div class="card">
    <div class="pane-header">
      <div class="report-mode-switch">
        <button
          v-for="opt in [
            { val: 'preview', label: '排版预览' },
            { val: 'markdown', label: 'Markdown 原文' },
            { val: 'json', label: '结构化数据 (JSON)' }
          ]"
          :key="opt.val"
          class="pill-btn"
          :class="{ active: mode === opt.val }"
          type="button"
          @click="mode = opt.val"
        >
          {{ opt.label }}
        </button>
      </div>
      <div class="report-export-actions">
        <button class="btn btn-xs btn-secondary" type="button" @click="copyCurrent">复制当前内容</button>
        <button class="btn btn-xs btn-secondary" type="button" :disabled="!reportMarkdown" @click="downloadMd">
          导出 .md
        </button>
        <button class="btn btn-xs btn-primary" type="button" @click="downloadJson">导出 .json</button>
      </div>
    </div>

    <div v-if="mode === 'preview'" class="report-preview">
      <div v-if="reportMarkdown" v-html="renderedHtml" />
      <div v-else class="empty-hint">报告尚未生成（任务正在执行或未到最后一步）</div>
    </div>
    <pre v-else class="report-raw">{{ mode === "markdown" ? reportMarkdown || "暂无 Markdown 报告内容" : structuredJson }}</pre>
  </div>
</template>
