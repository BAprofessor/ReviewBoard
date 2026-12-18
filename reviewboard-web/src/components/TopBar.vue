<script setup>
import { onMounted, onUnmounted, ref } from "vue";
import { ROLE_NAME_MAP } from "../utils/formatters";

defineProps({ health: { type: Object, default: null }, healthFailed: Boolean, theme: { type: String, required: true } });
const emit = defineEmits(["open-compare", "toggle-theme", "new-review"]);

const popoverOpen = ref(false), healthWrapRef = ref(null);
const onOutside = (e) => { if (healthWrapRef.value && !healthWrapRef.value.contains(e.target)) popoverOpen.value = false; };
onMounted(() => document.addEventListener("click", onOutside));
onUnmounted(() => document.removeEventListener("click", onOutside));
</script>

<template>
  <header class="topbar">
    <div class="brand">
      <div class="brand-logo" aria-hidden="true">RB</div>
      <div>
        <div class="brand-title">ReviewBoard <span class="version-pill">v2.1</span></div>
        <div class="brand-sub">4AI 协同审查 · 原文证据自动核对 · 分歧自动裁决</div>
      </div>
    </div>

    <div class="topbar-actions">
      <div class="health-wrapper" ref="healthWrapRef">
        <button class="health-pill" type="button" title="点击查看当前模型与预算配置" @click.stop="popoverOpen = !popoverOpen">
          <span class="dot" :class="healthFailed ? 'down' : health ? (health.apiKeyConfigured ? 'up' : 'warn') : ''" />
          <span>
            {{ healthFailed ? "后端未连接" : health ? (health.apiKeyConfigured ? `服务正常 · ${health.embeddingModel}` : "服务正常（未配密钥，将简化运行）") : "检测服务中..." }}
          </span>
        </button>

        <div v-if="popoverOpen && health" class="popover">
          <div><strong>模型与预算设置</strong></div>
          <div>向量检索模型: <code>{{ health.embeddingModel }}</code></div>
          <div>预算提醒 / 上限: {{ Number(health.softLimit || 0).toLocaleString() }} / {{ Number(health.hardLimit || 0).toLocaleString() }}</div>
          <div>API Key 已配置: {{ health.apiKeyConfigured ? "是" : "否" }}</div>
          <hr>
          <div v-for="(model, role) in health.roleModels || {}" :key="role">
            <strong>{{ ROLE_NAME_MAP[role] || role }}</strong>: <code>{{ model }}</code>
          </div>
        </div>
      </div>

      <button class="btn btn-secondary" type="button" @click="emit('open-compare')">版本对比</button>
      <button class="btn btn-ghost" type="button" title="切换明暗主题" @click="emit('toggle-theme')">
        {{ theme === "light" ? "切换暗色" : "切换亮色" }}
      </button>
      <button class="btn btn-primary" type="button" @click="emit('new-review')">+ 新建评审</button>
    </div>
  </header>
</template>
