<script setup lang="ts">
import { computed, nextTick, onUnmounted, reactive, ref } from 'vue';
import { command, errorMessage, invokeModelTrial } from '../api';
import { readModelTrialReply } from '../modelTrialReply';
import type { CallTiming } from '../callPerformance';
import type { PublishedCallGuide } from '../published-call-guide';
import Icon from './Icon.vue';
import PerformanceFacts from './PerformanceFacts.vue';

const props = defineProps<{
  name: string;
  capabilityId: string;
  interfaceId: string;
  guide?: PublishedCallGuide;
  policy: { enabled: boolean; invocationAvailable: boolean; chatModelConfigured?: boolean; thinkingAvailable?: boolean; maxRequestBytes: number };
}>();
type Turn = {
  id: number;
  prompt: string;
  answer: string;
  reasoning: string;
  state: 'waiting' | 'thinking' | 'answering' | 'complete' | 'stopped' | 'failed';
  error?: string;
  callId?: string;
  timing: CallTiming;
};
const turns = ref<Turn[]>([]);
const prompt = ref('');
const thinking = ref<'default'|'on'|'off'>('default');
const running = ref(false);
const inputError = ref('');
const thread = ref<HTMLElement>();
const composer = ref<HTMLTextAreaElement>();
let sessionId = crypto.randomUUID();
let request: AbortController | undefined;
let follow = true;
const ready = computed(() => props.policy.enabled && props.policy.invocationAvailable && props.policy.chatModelConfigured === true);
const canSend = computed(() => ready.value && !running.value && prompt.value.trim().length > 0);
const recordedTurns = computed(() => turns.value.filter(turn => turn.callId));
const sessionCall = computed(() => recordedTurns.value.at(-1)?.callId);

function updateFollow() {
  const element = thread.value;
  if (element) follow = element.scrollHeight - element.scrollTop - element.clientHeight < 56;
}
function scrollToReply() {
  void nextTick(() => {
    if (follow && thread.value) thread.value.scrollTop = thread.value.scrollHeight;
  });
}
function newConversation() {
  turns.value = [];
  prompt.value = '';
  inputError.value = '';
  sessionId = crypto.randomUUID();
  follow = true;
  composer.value?.focus();
}
function sendOnEnter(event: KeyboardEvent) {
  if (event.shiftKey || event.isComposing || event.keyCode === 229) return;
  event.preventDefault();
  void send();
}

async function failedResponse(response: Response, callId: string | undefined) {
  if (!callId) {
    const data = await response.json().catch(() => ({}));
    const message = data.error?.message || data.message;
    if (typeof message === 'string') return message;
  } else {
    await response.body?.pipeTo(new WritableStream()).catch(() => {});
  }
  if (response.status === 401) return '模型服务拒绝了试用凭据，请联系能力提供者。';
  if (response.status === 429) return '当前试用请求较多，请稍后再试。';
  return '模型暂未完成请求，请查看会话调用。';
}

async function send() {
  if (!canSend.value) return;
  inputError.value = '';
  const text = prompt.value.trim();
  const messages = turns.value.filter(turn => turn.state === 'complete').flatMap(turn => [
    { role: 'user', content: turn.prompt },
    { role: 'assistant', content: turn.answer },
  ]);
  const body = JSON.stringify({ messages: [...messages, { role: 'user', content: text }],
    ...(props.policy.thinkingAvailable && thinking.value !== 'default' ? { thinking: thinking.value === 'on' } : {}) });
  if (new TextEncoder().encode(body).byteLength > props.policy.maxRequestBytes) {
    inputError.value = '本次对话超过试用上限，请缩短提示词或开启新对话。';
    return;
  }

  const turn = reactive<Turn>({ id: turns.value.length + 1, prompt: text, answer: '', reasoning: '', state: 'waiting', timing: {} });
  turns.value.push(turn);
  prompt.value = '';
  running.value = true;
  follow = true;
  scrollToReply();
  const current = new AbortController();
  request = current;
  let started: number | undefined;
  try {
    const permit = await command<{permissionId: string}>('/trial-permissions', {
      capabilityId: props.capabilityId, interfaceId: props.interfaceId,
    });
    if (current.signal.aborted) {
      await command('/trial-permissions/' + encodeURIComponent(permit.permissionId), undefined, undefined, 'DELETE');
      return;
    }
    const response = await invokeModelTrial(permit.permissionId, body, current.signal, sessionId,
      () => { started = performance.now(); });
    turn.callId = response.headers.get('X-Platform-Call-Id') || undefined;
    if (!response.ok) throw new Error(await failedResponse(response, turn.callId));
    const cacheHit = response.headers.get('X-Platform-Response-Cache')?.toUpperCase() === 'HIT';
    await readModelTrialReply(response, (text, receivedAt) => {
      if (!cacheHit && started !== undefined && receivedAt !== undefined) turn.timing.firstTextMs ??= receivedAt - started;
      turn.state = 'answering';
      turn.answer += text;
      scrollToReply();
    }, text => {
      turn.reasoning += text;
      if (turn.state === 'waiting') turn.state = 'thinking';
      scrollToReply();
    }, usage => { if (!cacheHit) turn.timing.usage = usage; }, receivedAt => {
      if (cacheHit || started === undefined) return;
      const elapsed = receivedAt - started;
      turn.timing.firstOutputMs ??= elapsed;
      turn.timing.outputSpanMs = elapsed - turn.timing.firstOutputMs;
    });
    turn.state = 'complete';
  } catch (error) {
    if (!current.signal.aborted) {
      turn.state = 'failed';
      turn.error = errorMessage(error);
    }
  } finally {
    if (started !== undefined) turn.timing.durationMs = performance.now() - started;
    if (current.signal.aborted) turn.state = 'stopped';
    if (request === current) {
      request = undefined;
      running.value = false;
      scrollToReply();
    }
  }
}

onUnmounted(() => {
  request?.abort();
  request = undefined;
});
</script>

<template>
  <section class="model-trial">
    <div class="model-trial-heading">
      <div>
        <RouterLink class="back-link" :to="'/capabilities/' + capabilityId">返回能力详情</RouterLink>
        <h1>{{ name }}</h1>
        <p v-if="guide?.model" class="small muted">调用模型 <code>{{ guide.model }}</code></p>
      </div>
      <div v-if="turns.length" class="trial-heading-actions">
        <RouterLink v-if="sessionCall && !running" class="button" target="_blank" rel="noopener" title="在新标签页打开"
          :to="{path:'/calls/'+sessionCall+'/session',query:{receipt:'1',rounds:recordedTurns.length}}">查看会话调用</RouterLink>
        <button type="button" :disabled="running" @click="newConversation">新对话</button>
      </div>
    </div>

    <div class="chat-window">
      <div v-if="!turns.length" class="chat-empty">
        <span class="model-symbol"><Icon name="MODEL" /></span>
        <h2>模型试用</h2>
        <p v-if="!policy.enabled || !policy.invocationAvailable">当前接口尚未开放网页试用。</p>
        <p v-else-if="!ready">请能力提供者为此接口设置一个试用模型。</p>
        <p v-else>在下方输入提示词，开始对话</p>
      </div>
      <div v-else ref="thread" class="chat-thread" aria-label="对话记录" tabindex="0" @scroll.passive="updateFollow">
        <div v-for="turn in turns" :key="turn.id" class="chat-turn">
          <div class="user-turn">
            <span class="speaker">你</span>
            <p class="user-message">{{ turn.prompt }}</p>
          </div>
          <div class="model-turn">
            <span class="speaker">{{ name }}</span>
            <details v-if="turn.reasoning" class="thought-details" open>
              <summary>思考过程</summary>
              <div class="thought-text">{{ turn.reasoning }}</div>
            </details>
            <p v-if="turn.answer" class="answer">{{ turn.answer }}</p>
            <p v-if="turn.state === 'waiting' || turn.state === 'thinking' || turn.state === 'answering'"
              class="reply-status" role="status">{{ turn.state === 'waiting' ? '正在等待模型回复…' : turn.state === 'thinking' ? '模型正在思考…' : '正在生成…' }}</p>
            <p v-if="turn.state === 'stopped'" class="reply-status" role="status">已停止接收回复。</p>
            <p v-if="turn.error" class="error" role="alert">{{ turn.error }}</p>
            <PerformanceFacts :timing="turn.timing" trial model :complete="turn.state==='complete'" />
          </div>
        </div>
      </div>

      <form class="chat-composer" @submit.prevent="send">
        <label for="model-trial-prompt" class="prompt-label">提示词</label>
        <div class="composer-input">
          <textarea id="model-trial-prompt" ref="composer" v-model="prompt" rows="2" :disabled="!ready"
            placeholder="输入你的问题或任务" @input="inputError = ''" @keydown.enter="sendOnEnter"></textarea>
          <div class="composer-actions">
            <span class="shortcuts"><kbd>Enter</kbd> 发送 <span aria-hidden="true">·</span> <kbd>Shift</kbd> + <kbd>Enter</kbd> 换行</span>
            <button v-if="running" type="button" @click="request?.abort()">停止生成</button>
            <button v-else type="submit" class="primary" :disabled="!canSend">发送</button>
          </div>
        </div>
        <p v-if="inputError" class="error" role="alert">{{ inputError }}</p>
        <div v-if="ready" class="composer-footer">
          <span>调用实际模型，可能产生费用。</span>
          <div v-if="policy.thinkingAvailable" class="thinking-setting">
            <label for="model-trial-thinking">思考模式</label>
            <select id="model-trial-thinking" v-model="thinking" :disabled="running">
              <option value="default">模型默认</option>
              <option value="on">开启</option>
              <option value="off">关闭</option>
            </select>
          </div>
        </div>
      </form>
    </div>
  </section>
</template>

<style scoped>
.model-trial { max-width: 1200px; margin: 0 auto; }
.model-trial-heading { display: flex; justify-content: space-between; align-items: end; flex-wrap: wrap; gap: 12px; margin-bottom: 20px; }
.trial-heading-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.back-link { display: inline-block; margin-bottom: 8px; font-size: 13px; }
.model-trial h1 { margin: 0; overflow-wrap: anywhere; }
.chat-window { background: var(--surface); border: 1px solid var(--line); border-radius: 12px; overflow: hidden; }
.chat-empty { min-height: clamp(240px, 37vh, 380px); display: grid; padding: 32px 20px; justify-items: center; align-content: center; text-align: center; color: var(--muted); }
.model-symbol { display: grid; place-items: center; width: 42px; height: 42px; margin-bottom: 16px; border: 1px solid var(--line); border-radius: 10px; background: var(--primary-wash); color: var(--primary); }
.model-symbol .ui-icon { width: 25px; height: 25px; }
.chat-empty h2 { margin: 0 0 6px; font-size: 20px; color: var(--ink); }
.chat-empty p { margin: 0; }
.chat-thread { min-height: clamp(240px, 37vh, 380px); max-height: min(55vh, 590px); overflow: auto; overscroll-behavior: contain; scrollbar-gutter: stable; padding: 26px 0 20px; }
.chat-turn { width: min(100% - 48px, 760px); margin: 0 auto; padding-bottom: 24px; }
.chat-turn + .chat-turn { border-top: 1px solid var(--line); padding-top: 24px; }
.user-turn { display: flex; align-items: flex-end; flex-direction: column; margin-bottom: 18px; }
.speaker { display: block; margin-bottom: 6px; color: var(--muted); font-weight: 600; font-size: 13px; }
.user-message, .answer { white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.75; font-size: 15px; margin: 0; }
.user-message { max-width: 88%; padding: 10px 15px; border-radius: 10px 10px 3px 10px; background: var(--primary-wash); color: var(--ink); }
.model-turn .speaker { color: var(--ink); }
.thought-details { margin: 8px 0 14px; padding-left: 12px; border-left: 2px solid var(--line); color: var(--muted); }
.thought-details summary { padding: 4px 0; width: fit-content; cursor: pointer; font-size: 13px; font-weight: 600; }
.thought-text { margin-top: 4px; font-size: 14px; line-height: 1.65; white-space: pre-wrap; overflow-wrap: anywhere; }
.reply-status { font-size: 13px; }
.reply-status { margin: 8px 0 0; color: var(--muted); }
.chat-composer { border-top: 1px solid var(--line); padding: 16px clamp(16px, 3vw, 32px) 18px; background: var(--surface-inset); }
.prompt-label { display: inline-block; margin-bottom: 5px; color: var(--ink); font-weight: 600; }
.composer-input { background: var(--surface); border: 1px solid var(--control-line); border-radius: 8px; }
.composer-input:focus-within { border-color: var(--primary); box-shadow: 0 0 0 2px var(--primary-wash); }
.composer-input textarea { min-height: 0; display: block; resize: vertical; border: 0; outline: 0; padding: 10px 13px 4px; border-radius: 8px 8px 0 0; font: inherit; }
.composer-actions, .composer-footer { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px 16px; }
.composer-actions { padding: 6px 9px 9px 13px; }
.composer-actions button { min-width: 76px; }
.composer-footer, .shortcuts { font-size: 12px; color: var(--muted); }
.composer-footer { margin-top: 8px; }
.thinking-setting { display: flex; align-items: center; gap: 8px; }
.thinking-setting select { padding: 4px 9px; min-height: 28px; font-size: inherit; }
.shortcuts kbd { padding: 2px 4px; border: 1px solid var(--line); border-radius: 4px; font-size: 11px; }
.shortcuts > span { margin-inline: 4px; }
@media (max-width: 650px) {
  .chat-turn { width: calc(100% - 32px); }
  .shortcuts { display: none; }
  .composer-actions { justify-content: flex-end; }
}
</style>
