<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue';

const props = withDefaults(defineProps<{ title: string; dismissible?: boolean }>(), { dismissible: true });
const emit = defineEmits<{ close: [] }>();
const dialog = ref<HTMLElement>();
let previous: HTMLElement | undefined;

function targets() {
  return [...(dialog.value?.querySelectorAll<HTMLElement>(
    'button, input, select, textarea, a[href], summary, [tabindex]',
  ) || [])].filter(item => item.tabIndex >= 0 && !item.matches(':disabled') && item.getClientRects().length);
}

function onKey(event: KeyboardEvent) {
  if (dialog.value !== [...document.querySelectorAll('.modal[aria-modal="true"]')].at(-1)) return;
  if (event.key === 'Escape') {
    event.preventDefault();
    if (props.dismissible) emit('close');
  }
  if (event.key !== 'Tab') return;
  const items = targets();
  const first = items[0];
  const last = items.at(-1);
  const active = document.activeElement;
  if (!items.length || !items.includes(active as HTMLElement)) {
    event.preventDefault();
    (event.shiftKey ? last : first)?.focus();
  } else if ((event.shiftKey && active === first) || (!event.shiftKey && active === last)) {
    event.preventDefault();
    (event.shiftKey ? last : first)?.focus();
  }
}

onMounted(() => {
  if (document.activeElement instanceof HTMLElement) previous = document.activeElement;
  document.addEventListener('keydown', onKey);
  (targets()[0] || dialog.value)?.focus();
});
onUnmounted(() => {
  document.removeEventListener('keydown', onKey);
  if (previous?.isConnected) previous.focus();
});
</script>

<template>
  <Teleport to="body">
    <div class="modal-bg">
      <section ref="dialog" class="modal" role="dialog" aria-modal="true" :aria-label="title" tabindex="-1">
        <div class="head"><h2>{{ title }}</h2><button type="button" class="close" aria-label="关闭" :disabled="!dismissible" @click="emit('close')">×</button></div>
        <div class="modal-content"><slot /></div>
        <div v-if="$slots.footer" class="modal-footer"><slot name="footer" /></div>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.modal { display: flex; flex-direction: column; overflow: hidden; }
.modal > .head { display:grid; grid-template-columns:minmax(0,1fr) auto; align-items:center; gap:12px; text-align:left; flex-shrink:0; }
.modal > .head h2 { margin:0; overflow-wrap:anywhere; }
.modal-content { overflow-y: auto; min-height: 0; padding-right: 3px; overscroll-behavior: contain; }
.modal-footer { flex-shrink:0; border-top:1px solid var(--line); margin-top:12px; padding-top:12px; }
</style>
