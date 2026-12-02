<script setup>
defineProps({
  open: { type: Boolean, default: false },
  title: { type: String, default: "确认操作" },
  message: { type: String, default: "" },
  confirmText: { type: String, default: "确认" },
  loading: { type: Boolean, default: false }
});

const emit = defineEmits(["confirm", "cancel"]);
</script>

<template>
  <div v-if="open" class="modal-backdrop" role="dialog" aria-modal="true" @click.self="emit('cancel')">
    <div class="modal-card modal-card-sm">
      <div class="modal-header">
        <h2>{{ title }}</h2>
      </div>
      <div class="muted">{{ message }}</div>
      <div class="modal-actions">
        <button class="btn btn-secondary" type="button" :disabled="loading" @click="emit('cancel')">取消</button>
        <button class="btn btn-danger-solid" type="button" :disabled="loading" @click="emit('confirm')">
          {{ loading ? "处理中..." : confirmText }}
        </button>
      </div>
    </div>
  </div>
</template>
