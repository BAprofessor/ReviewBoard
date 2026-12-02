<script setup>
import { reactive, ref } from "vue";
import { SAMPLE_DOCS, reconstructDocumentFromChunks } from "../utils/formatters";

const props = defineProps({
  submitting: { type: Boolean, default: false }
});

const emit = defineEmits(["submit"]);

const form = reactive({
  docName: "",
  runMode: "DOC_ONLY",
  repoPath: "",
  content: "",
  force: false
});

const dragOver = ref(false);

function applySample(key) {
  const sample = SAMPLE_DOCS[key];
  if (!sample) return;
  form.docName = sample.docName;
  form.content = sample.content;
}

function loadMarkdownFile(file) {
  if (!file) return;
  const reader = new FileReader();
  reader.onload = () => {
    form.docName = file.name;
    form.content = String(reader.result || "");
  };
  reader.readAsText(file, "UTF-8");
}

function onFileChange(e) {
  const file = e.target.files?.[0];
  loadMarkdownFile(file);
  e.target.value = "";
}

function onDrop(e) {
  dragOver.value = false;
  const file = e.dataTransfer?.files?.[0];
  if (file) {
    loadMarkdownFile(file);
  }
}

function handleSubmit() {
  emit("submit", {
    docName: form.docName.trim(),
    content: form.content,
    runMode: form.runMode,
    repoPath: form.runMode === "DOC_WITH_REPO" ? form.repoPath.trim() : null,
    force: form.force
  });
}

function fillFromTask(detail, chunks) {
  if (!detail) return;
  form.docName = detail.docName || "";
  form.runMode = detail.runMode || "DOC_ONLY";
  form.repoPath = detail.repoPath || "";
  form.content = reconstructDocumentFromChunks(chunks);
  form.force = true;
}

defineExpose({ fillFromTask });
</script>

<template>
  <section class="composer-view">
    <div class="card composer-card">
      <div class="card-header">
        <div>
          <h1>提交技术方案 / 代码联合评审</h1>
          <p class="muted">上传或粘贴 Markdown 技术方案，架构、安全、性能、测试 4 位 AI 将并行检查并实时回传进展。</p>
        </div>
        <div class="sample-buttons">
          <button class="btn btn-xs btn-secondary" type="button" @click="applySample('booking')">
            示例 1：高并发场馆预订
          </button>
          <button class="btn btn-xs btn-secondary" type="button" @click="applySample('payment')">
            示例 2：支付账单对账
          </button>
        </div>
      </div>

      <form class="composer-form" @submit.prevent="handleSubmit">
        <div class="form-grid">
          <label class="field">
            <span class="field-label">文档名称 <span class="req">*</span></span>
            <input v-model="form.docName" type="text" required placeholder="例如：booking-design.md">
          </label>
          <label class="field">
            <span class="field-label">评审范围</span>
            <select v-model="form.runMode">
              <option value="DOC_ONLY">仅审设计文档</option>
              <option value="DOC_WITH_REPO">设计文档 + 本地代码仓库对照审查</option>
            </select>
          </label>
        </div>

        <label v-if="form.runMode === 'DOC_WITH_REPO'" class="field">
          <span class="field-label">关联本地 Git 仓库路径（只读检查，不会改动代码）</span>
          <input v-model="form.repoPath" type="text" placeholder="例如：D:\workspace\demo-service 或 /workspace/demo-service">
        </label>

        <div class="editor-toolbar">
          <div class="editor-toolbar-left">
            <label class="file-upload-btn btn btn-xs btn-secondary">
              导入本地 .md 文件
              <input type="file" accept=".md,.markdown,.txt" hidden @change="onFileChange">
            </label>
            <span class="muted small">支持把 .md 文件直接拖进下方输入框</span>
          </div>
          <span class="muted small">{{ form.content.length }} 字符</span>
        </div>

        <label class="field">
          <textarea
            v-model="form.content"
            rows="15"
            required
            :class="{ 'drag-over': dragOver }"
            placeholder="在此粘贴 Markdown 技术方案（建议包含接口定义、表结构、缓存/消息队列、验收标准等）..."
            @dragover.prevent="dragOver = true"
            @dragleave="dragOver = false"
            @drop.prevent="onDrop"
          />
        </label>

        <div class="composer-footer">
          <label class="checkbox-field">
            <input v-model="form.force" type="checkbox">
            <span>强制重新评审（即使方案内容与之前完全一致，也重新跑一遍并生成新版本）</span>
          </label>
          <button class="btn btn-primary btn-lg" type="submit" :disabled="submitting">
            {{ submitting ? "正在启动..." : "开始 AI 联合评审" }}
          </button>
        </div>
      </form>
    </div>
  </section>
</template>
