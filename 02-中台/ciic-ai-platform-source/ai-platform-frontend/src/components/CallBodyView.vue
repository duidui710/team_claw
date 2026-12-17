<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { ApiError, errorMessage } from '../api';
import { clientArchiveSides, modelDialoguePart, readArchiveChunks, readClientArchive, verifiedArchiveBatch, type ArchiveBody } from '../callArchive';
import { currentTrialMessages, previewCallContent, readRecordedDialogue } from '../callContent';
import CallDialogue from './CallDialogue.vue';

const props = defineProps<{ callId: string; modelChat: boolean; trialTurn?: boolean; finished: boolean; captureState: string }>();
const bodies = ref<ArchiveBody[]>([]);
const inline = ref<unknown>();
const busy = ref(false), error = ref('');
let reading: AbortController | undefined;

const sections = computed(() => clientArchiveSides.map(side => {
  const body = bodies.value.find(item => item.part.location === side.location);
  const complete = !!body && body.read === body.part.chunkCount;
  const messages = body?.read && props.modelChat && modelDialoguePart(body.part)
    ? readRecordedDialogue(body.text, body.part.mediaType, complete) : [];
  const preview = body?.read && !messages.length ? previewCallContent(body.text, body.part.mediaType, complete) : undefined;
  if (props.trialTurn && side.location === 'REQUEST_CLIENT') {
    return { ...side, body, preview, messages: currentTrialMessages(messages) };
  }
  return { ...side, body, preview, messages };
}));
const hasDialogue = computed(() => sections.value.some(section => section.messages.length));
const partialDialogue = computed(() => props.modelChat && bodies.value.some(body => modelDialoguePart(body.part)
  && (body.part.state === 'PARTIAL' || body.read < (body.part.chunkCount ?? 0))));
const dialogue = computed(() => sections.value.flatMap(section => section.messages.length ? section.messages : [{
  role: section.title, text: section.body?.read ? '可查看原文。' : `暂无可读${section.title}。`, reasoning: undefined,
}]));
const inlineText = computed(() => {
  if (inline.value === undefined) return '';
  const text = typeof inline.value === 'string' ? inline.value : JSON.stringify(inline.value);
  return previewCallContent(text, 'application/json', true).formatted ?? text;
});
const canRead = computed(() => !!error.value || (inline.value === undefined &&
  (!bodies.value.length || bodies.value.some(body => !body.read))));

function clear() {
  reading?.abort();
  reading = undefined;
  busy.value = false;
  error.value = '';
  bodies.value = [];
  inline.value = undefined;
}
async function read(operation: (signal: AbortSignal) => Promise<void>) {
  if (document.hidden || busy.value) return;
  const controller = new AbortController();
  reading = controller;
  busy.value = true;
  error.value = '';
  try {
    await operation(controller.signal);
  } catch (failure) {
    if (controller.signal.aborted) return;
    if (failure instanceof ApiError && [401, 403, 404, 410].includes(failure.status)) {
      bodies.value = [];
      inline.value = undefined;
    }
    error.value = failure instanceof ApiError && failure.code === 'BODY_MISSING' && !props.finished
      ? '调用内容正在归档，请稍后读取。' : errorMessage(failure);
  } finally {
    if (reading === controller) {
      busy.value = false;
      reading = undefined;
    }
  }
}
function openContents() {
  clear();
  return read(async signal => {
    const result = await readClientArchive(props.callId, signal);
    for (const body of result.bodies) {
      const part = body.part;
      const dialogue = props.modelChat && modelDialoguePart(part);
      const count = dialogue ? part.chunkCount ?? 0 : part.byteCount != null && part.byteCount <= 65536 ? 64 : 1;
      try {
        await readArchiveChunks(props.callId, body, count, signal);
      } catch (failure) {
        if (!(failure instanceof ApiError && failure.code === 'CHUNK_MISSING')) throw failure;
      }
    }
    if (signal.aborted) return;
    inline.value = result.inline;
    bodies.value = result.bodies;
  });
}
function download(body: ArchiveBody, filename: string) {
  return read(async signal => {
    const chunks: Uint8Array<ArrayBuffer>[] = [];
    const count = body.part.chunkCount ?? 0;
    while (chunks.length < count) {
      const bytes = await verifiedArchiveBatch(props.callId, body.part, chunks.length, count - chunks.length, signal);
      if (signal.aborted) return;
      chunks.push(...bytes);
    }
    const url = URL.createObjectURL(new Blob(chunks, { type: body.part.mediaType || 'application/octet-stream' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = props.callId + '-' + filename + '.txt';
    link.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  });
}
function conceal() {
  if (document.hidden) clear();
}
watch(() => [props.callId, props.finished, props.captureState], () => {
  if (props.finished || props.captureState === 'PARTIAL' || props.captureState === 'COMPLETE') void openContents();
}, { immediate: true });
document.addEventListener('visibilitychange', conceal);
onUnmounted(() => {
  clear();
  document.removeEventListener('visibilitychange', conceal);
});
</script>

<template>
  <section class="panel call-body-view" :aria-busy="busy">
    <div class="body-heading">
      <h2>{{ modelChat && (hasDialogue || !bodies.length && inline === undefined) ? '对话' : '调用内容' }}</h2>
      <button v-if="canRead && !busy" type="button" @click="openContents">{{ error || bodies.length ? '重新读取' : '读取内容' }}</button>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="partialDialogue" class="muted small">本轮对话仅读取到部分内容。</p>
    <CallDialogue v-if="hasDialogue" :messages="dialogue" />
    <pre v-else-if="inline !== undefined" class="body-text" tabindex="0" aria-label="调用内容">{{ inlineText }}</pre>
    <div v-else-if="bodies.length" class="request-response">
      <section v-for="section in sections" :key="section.location">
        <h3>{{ section.title }}</h3>
        <pre v-if="section.preview?.formatted !== undefined" class="body-text" tabindex="0" :aria-label="`${section.title}内容`">{{ section.preview.formatted }}</pre>
        <p v-else class="muted">{{ section.body?.read ? '内容较长，请查看原文。' : `暂无可读${section.title}。` }}</p>
      </section>
    </div>
    <p v-else-if="!busy && !error" class="muted">{{ finished ? '本次调用暂无可读内容。' : '调用内容正在归档。' }}</p>
    <details v-if="bodies.some(body => body.read > 0)" class="originals" :key="callId">
      <summary>查看原文</summary>
      <section v-for="section in sections" :key="section.location" class="original-side">
        <template v-if="section.body?.read">
          <div class="original-heading">
            <h3>{{ section.title }}</h3>
            <button type="button" :disabled="busy" :aria-label="`下载${section.title}原文`" @click="download(section.body, section.filename)">下载原文</button>
          </div>
          <pre class="body-text" tabindex="0" :aria-label="`${section.title}原文`">{{ section.body.text }}</pre>
          <button v-if="section.body.read < (section.body.part.chunkCount ?? 0)" type="button" class="read-more"
            :disabled="busy" :aria-label="`继续读取${section.title}`" @click="read(signal => readArchiveChunks(callId, section.body!, 64, signal))">继续读取</button>
        </template>
      </section>
    </details>
    <p v-if="busy" class="muted" role="status">正在读取…</p>
  </section>
</template>

<style scoped>
.body-heading, .original-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.body-heading { margin-bottom: 12px; }
.body-heading h2, .original-heading h3 { margin: 0; }
.request-response { display: grid; gap: 16px; }
.request-response h3 { margin: 0 0 7px; }
.originals { margin-top: 12px; padding-top: 10px; border-top: 1px solid var(--line); }
.originals summary { width: fit-content; cursor: pointer; font-size: 13px; }
.original-side:empty { display: none; }
.original-side { margin-top: 12px; }
.original-heading { margin-bottom: 8px; }
.body-text { max-height: 26rem; overflow: auto; margin: 0; padding: 12px 14px; border: 1px solid var(--line); border-radius: var(--control-radius); background: var(--surface-inset); font: 12px/1.65 var(--font-mono); white-space: pre-wrap; overflow-wrap: anywhere; }
.read-more { margin-top: 8px; }
</style>
