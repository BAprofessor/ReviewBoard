<script setup>
import { computed, nextTick, ref } from "vue";
import { ROLE_LIST, ROLE_NAME_MAP, SEVERITY_LABEL, renderChunkHighlightedHtml } from "../utils/formatters";

const props = defineProps({
  chunks: { type: Array, default: () => [] },
  findings: { type: Array, default: () => [] },
  canonicalEntities: { type: Array, default: () => [] },
  focusedFindingId: { type: Number, default: null },
  selectedEntityFilter: { type: String, default: "" }
});
const emit = defineEmits(["update:focusedFindingId", "update:selectedEntityFilter"]);

const filterRole = ref(""), filterSeverity = ref(""), filterVerified = ref("");
const docPaneRef = ref(null), findingsPaneRef = ref(null), activeChunkId = ref(null);

const filteredFindings = computed(() =>
  props.findings.filter((f) =>
    (!filterRole.value || f.role === filterRole.value) &&
    (!filterSeverity.value || f.finalSeverity === filterSeverity.value) &&
    (!props.selectedEntityFilter || f.entityId === props.selectedEntityFilter) &&
    (!filterVerified.value || String(Boolean(f.evidenceVerified)) === filterVerified.value)
  )
);

const highlightsByChunk = computed(() => {
  const map = {};
  for (const f of props.findings) if (f.evidence?.chunkId) (map[f.evidence.chunkId] ||= []).push(f);
  return map;
});

const chunkSeqById = computed(() => Object.fromEntries(props.chunks.filter((c) => c?.chunkId != null).map((c) => [c.chunkId, c.seq])));

function clearFilters() {
  filterRole.value = ""; filterSeverity.value = ""; filterVerified.value = "";
  emit("update:selectedEntityFilter", ""); emit("update:focusedFindingId", null);
}

function handleDocClick(e) {
  const fid = Number(e.target.closest("mark.hl-mark")?.dataset.findingId);
  if (!fid) return;
  emit("update:focusedFindingId", fid);
  nextTick(() => findingsPaneRef.value?.querySelector(`[data-finding-id="${fid}"]`)?.scrollIntoView({ behavior: "smooth", block: "center" }));
}

function jumpToChunkHighlight(chunkId, findingId) {
  emit("update:focusedFindingId", findingId);
  nextTick(() => {
    const mark = docPaneRef.value?.querySelector(`mark.hl-mark[data-finding-id="${findingId}"]`);
    if (mark) return mark.scrollIntoView({ behavior: "smooth", block: "center" });
    const card = docPaneRef.value?.querySelector(`#chunk-card-${chunkId}`);
    if (card) {
      activeChunkId.value = chunkId;
      card.scrollIntoView({ behavior: "smooth", block: "center" });
      setTimeout(() => { if (activeChunkId.value === chunkId) activeChunkId.value = null; }, 1600);
    }
  });
}

const sevBadge = (sev) => (sev === "BLOCKER" ? "badge-blocker" : sev === "SUGGESTION" ? "badge-suggestion" : "badge-info");
</script>

<template>
  <div class="split-workbench">
    <div class="card split-pane">
      <div class="pane-header">
        <span>方案原文与对应标注</span>
        <span class="muted small">点击高亮句子可自动定位右侧问题</span>
      </div>
      <div ref="docPaneRef" class="pane-scroll doc-stream" @click="handleDocClick">
        <div v-if="!chunks.length" class="empty-hint">暂无分块内容</div>
        <div
          v-for="chunk in chunks" :key="chunk.chunkId" :id="`chunk-card-${chunk.chunkId}`"
          class="doc-chunk-block" :class="{ 'active-chunk': activeChunkId === chunk.chunkId }"
        >
          <div class="chunk-meta">
            <span><strong>段落 #{{ chunk.seq }}</strong> · {{ chunk.headingPath }}</span>
            <span>[字符 {{ chunk.charStart }}..{{ chunk.charEnd }}] {{ chunk.hasEmbedding ? "· 已建索引" : "" }}</span>
          </div>
          <pre class="chunk-text" v-html="renderChunkHighlightedHtml(chunk, highlightsByChunk[chunk.chunkId] || [], focusedFindingId)" />
        </div>
      </div>
    </div>

    <div class="card split-pane">
      <div class="pane-header">
        <span>发现的问题（{{ filteredFindings.length }}）</span>
        <button class="btn btn-xs btn-ghost" type="button" @click="clearFilters">重置筛选</button>
      </div>

      <div class="filter-bar">
        <select v-model="filterRole">
          <option value="">全部 AI</option>
          <option v-for="r in ROLE_LIST" :key="r.code" :value="r.code">{{ r.label }} AI</option>
        </select>
        <select v-model="filterSeverity">
          <option value="">全部严重程度</option>
          <option v-for="(label, code) in SEVERITY_LABEL" :key="code" :value="code">{{ label }}</option>
        </select>
        <select :value="selectedEntityFilter" @change="emit('update:selectedEntityFilter', $event.target.value)">
          <option value="">全部模块/对象</option>
          <option v-for="e in canonicalEntities" :key="e.entityId" :value="e.entityId">{{ e.entityId }} · {{ e.name }}</option>
          <option value="ENT_GLOBAL">ENT_GLOBAL · 全局</option>
        </select>
        <select v-model="filterVerified">
          <option value="">全部核对状态</option>
          <option value="true">仅原文已核对</option>
          <option value="false">仅未匹配/已降级</option>
        </select>
      </div>

      <div ref="findingsPaneRef" class="pane-scroll findings-list">
        <div v-if="!filteredFindings.length" class="empty-hint">当前筛选条件下暂无问题记录</div>
        <div
          v-for="f in filteredFindings" :key="f.id" class="finding-card"
          :class="[`sev-${(f.finalSeverity || 'info').toLowerCase()}`, { focused: focusedFindingId === f.id }]"
          :data-finding-id="f.id"
        >
          <div class="finding-card-head">
            <div class="finding-tags">
              <span class="badge" :class="sevBadge(f.finalSeverity)">{{ SEVERITY_LABEL[f.finalSeverity] || f.finalSeverity }}</span>
              <span class="badge badge-neutral">{{ ROLE_NAME_MAP[f.role] || f.role }}</span>
              <span class="badge badge-neutral">{{ f.entityId }}</span>
              <template v-if="f.evidenceVerified">
                <span v-if="typeof f.evidence?.similarityScore === 'number' && f.evidence.similarityScore < 1.0" class="badge badge-info">
                  原文模糊纠偏 ({{ f.evidence.similarityScore.toFixed(2) }})
                </span>
                <span v-else class="badge badge-done">原文精确核对</span>
              </template>
              <span v-else class="badge badge-degraded">⚠️ 原文未匹配{{ f.rawSeverity !== f.finalSeverity ? " · 已降级" : "" }}</span>
            </div>
            <span class="muted small">可信度 {{ Number(f.confidence || 0).toFixed(2) }}</span>
          </div>

          <div class="finding-claim">{{ f.claim }}</div>
          <div v-if="f.rationale" class="muted small finding-rationale">{{ f.rationale }}</div>
          <div v-if="f.suggestion" class="small finding-suggestion"><strong>改进建议：</strong>{{ f.suggestion }}</div>
          <div v-if="f.evidence?.quote" class="finding-quote">{{ f.evidence.quote }}</div>

          <div class="finding-foot">
            <span class="muted small">
              <template v-if="f.evidence?.chunkId">段落 #{{ chunkSeqById[f.evidence.chunkId] ?? f.evidence.chunkId }}</template>
              <template v-if="f.evidence?.filePath"> 文件 {{ f.evidence.filePath }}</template>
              <template v-if="typeof f.evidence?.charStart === 'number'"> [字符 {{ f.evidence.charStart }}..{{ f.evidence.charEnd }}]</template>
            </span>
            <button v-if="f.evidence?.chunkId" class="btn btn-xs btn-secondary" type="button" @click.stop="jumpToChunkHighlight(f.evidence.chunkId, f.id)">
              定位原文
            </button>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
