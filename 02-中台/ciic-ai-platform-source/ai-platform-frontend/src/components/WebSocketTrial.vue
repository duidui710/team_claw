<script setup lang="ts">
import { onBeforeUnmount, ref } from 'vue';
import { api, apiRoot, errorMessage } from '../api';

const props = defineProps<{ capabilityId: string; interfaceId: string; available: boolean; sideEffect: boolean; realtime?:boolean }>();
const protocol = ref('');
const upstreamProtocol = ref('');
const acknowledged = ref(false);
const status = ref('尚未连接');
const error = ref('');
const callId = ref('');
const input = ref('');
const connecting = ref(false);
const connected = ref(false);
const answer = ref('');
const replying = ref(false);
const records = ref<{ id: number; direction: string; data: string }[]>([]);
let socket: WebSocket | undefined;
let attempt: AbortController | undefined;
let sequence = 0;

function show(direction: string, data: string | ArrayBuffer) {
  const preview = typeof data === 'string' ? data.slice(0, 4096)
    : [...new Uint8Array(data).subarray(0, 128)].map(byte => byte.toString(16).padStart(2, '0')).join(' ')
      + ` （${data.byteLength} 字节）`;
  records.value = [...records.value.slice(-49), { id: ++sequence, direction, data: preview }];
}

async function connect() {
  if (connecting.value || connected.value) return;
  const current = new AbortController();
  const subprotocol = protocol.value;
  const confirmedEffect = acknowledged.value;
  attempt = current;
  connecting.value = true;
  status.value = '正在连接';
  error.value = '';
  callId.value = '';
  records.value = [];
  answer.value = '';
  replying.value = false;
  upstreamProtocol.value = '';
  try {
    const request = <T,>(path: string, body: unknown) => api<T>(path, {
      method: 'POST', body, idem: crypto.randomUUID(),
      signal: AbortSignal.any([current.signal, AbortSignal.timeout(30000)]),
    });
    const permission = await request<{ permissionId: string }>('/trial-permissions',
      { capabilityId: props.capabilityId, interfaceId: props.interfaceId });
    if (attempt !== current) return;
    const path = '/trial-permissions/' + encodeURIComponent(permission.permissionId) + '/websocket';
    const { ticket } = await request<{ ticket: string }>(path, { subprotocol, acknowledged: confirmedEffect });
    if (attempt !== current) return;
    const origin = location.origin.replace(/^http/, 'ws');
    const active = new WebSocket(origin + apiRoot() + path, ['platform-trial.v1', ticket]);
    socket = active;
    socket.binaryType = 'arraybuffer';
    active.onmessage = event => {
      if (attempt !== current || active !== socket) return;
      if (!callId.value) {
        try {
          const confirmed = JSON.parse(event.data);
          if (!/^call[-_][a-f0-9]{32}$/.test(confirmed.callId)) throw new Error();
          callId.value = confirmed.callId;
          upstreamProtocol.value = confirmed.subprotocol;
          status.value = '已连接';
          connected.value = true;
          connecting.value = false;
        } catch {
          error.value = '未收到试用会话信息。';
          active.close(1000);
        }
      } else if(props.realtime&&typeof event.data==='string') {
        try{
          const value=JSON.parse(event.data);
          if(value.type==='response.output_text.delta'&&typeof value.delta==='string')answer.value+=value.delta;
          if(value.type==='response.done')replying.value=false;
          if(value.type==='error'){replying.value=false;error.value='实时服务返回错误，请查看调用记录。'}
        }catch{error.value='实时服务返回了无效事件。'}
      } else show('接收', event.data);
    };
    active.onerror = () => { if (attempt === current && active === socket) error.value = '连接中断，请检查试用目标与子协议。'; };
    active.onclose = event => {
      if (attempt !== current || active !== socket) return;
      attempt = undefined;
      socket = undefined;
      connected.value = false;
      connecting.value = false;
      replying.value = false;
      status.value = event.code === 1000 ? '连接已关闭' : `连接结束 · ${event.code}`;
    };
  } catch (failure) {
    if (attempt !== current) return;
    clearConnection();
    connecting.value = false;
    status.value = '连接失败';
    error.value = errorMessage(failure);
  }
}

function clearConnection() {
  const pending = attempt;
  const active = socket;
  attempt = undefined;
  socket = undefined;
  pending?.abort();
  if (active && active.readyState < WebSocket.CLOSING) active.close(1000);
}

function stop() {
  if (connecting.value) {
    clearConnection();
    connecting.value = false;
    error.value = '';
    status.value = '已取消连接';
  } else if (connected.value) {
    socket?.close(1000);
  }
}

function send(data: string | ArrayBuffer) {
  if (socket?.readyState !== WebSocket.OPEN || !connected.value) return;
  socket.send(data);
  show('发送', data);
}
function sendInput() {
  if(!props.realtime){send(input.value);return}
  if(!input.value.trim()||replying.value||socket?.readyState!==WebSocket.OPEN||!connected.value)return;
  socket.send(JSON.stringify({type:'conversation.item.create',
    item:{type:'message',role:'user',content:[{type:'input_text',text:input.value.trim()}]}}));
  socket.send(JSON.stringify({type:'response.create',response:{output_modalities:['text']}}));
  replying.value=true;
  answer.value='';
}
async function binary(event: Event) {
  const element = event.target as HTMLInputElement;
  const file = element.files?.[0];
  element.value = '';
  const active = socket;
  if (file && active) {
    const data = await file.arrayBuffer();
    if (socket === active) send(data);
  }
}
onBeforeUnmount(clearConnection);
</script>

<template>
  <div class="split">
    <section class="panel">
      <h2>连接</h2>
      <label v-if="!realtime" class="field">子协议（可选）<input v-model="protocol" maxlength="127" :disabled="connecting || connected" autocomplete="off"></label>
      <label v-if="sideEffect" class="check"><input v-model="acknowledged" type="checkbox" :disabled="connecting || connected">我确认此试用可能产生业务副作用</label>
      <div class="actions">
        <button class="primary" type="button" :disabled="!available || connecting || connected || sideEffect && !acknowledged" @click="connect">建立连接</button>
        <button type="button" :disabled="!connecting && !connected" @click="stop">{{ connecting ? '取消连接' : '关闭连接' }}</button>
      </div>
      <form @submit.prevent="sendInput">
        <label class="field">{{realtime?'提示词':'文本消息'}}<textarea v-model="input" rows="5" :disabled="!connected"></textarea></label>
        <button type="submit" :disabled="!connected||replying||realtime&&!input.trim()">{{realtime?'发送':'发送文本'}}</button>
      </form>
      <label v-if="!realtime" class="field">发送二进制文件<input type="file" :disabled="!connected" @change="binary"></label>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
    </section>
    <section class="panel">
      <h2>{{realtime?'实时回复':'消息'}}</h2>
      <p role="status">{{ status }}<span v-if="upstreamProtocol"> · {{ upstreamProtocol }}</span></p>
      <ol v-if="records.length" class="socket-messages" aria-label="消息收发记录">
        <li v-for="item in records" :key="item.id"><small>{{ item.direction }}</small><pre>{{ item.data }}</pre></li>
      </ol>
      <p v-if="answer" class="realtime-answer">{{answer}}</p>
      <RouterLink v-if="callId" target="_blank" rel="noopener" title="在新标签页打开" :to="{path:'/calls/'+callId,query:{receipt:'1'}}">查看本次调用记录</RouterLink>
    </section>
  </div>
</template>

<style scoped>
.socket-messages { list-style: none; margin: 12px 0; padding: 0; max-height: 460px; overflow: auto; }
.socket-messages li { padding: 8px 0; border-bottom: 1px solid var(--line); }
.socket-messages pre { margin: 4px 0; white-space: pre-wrap; overflow-wrap: anywhere; }
form { margin: 14px 0; }
.realtime-answer { white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
