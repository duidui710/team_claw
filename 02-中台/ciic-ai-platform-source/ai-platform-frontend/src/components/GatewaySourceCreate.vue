<script setup lang="ts">
import { upstreamAuthModes } from '../upstream-auth-copy';
import { computed, nextTick, onMounted, ref, useId, watch } from 'vue';
import { api, ApiError, errorMessage, gatewayEditingAvailable } from '../api';
import Modal from './Modal.vue';
import ServiceDiscoveryFields from './ServiceDiscoveryFields.vue';
import { lineValues } from './configurationFields';

const emit = defineEmits<{ saved: [sourceName: string] }>();
const props = defineProps<{ withAccess?: boolean; controlled?: boolean }>();
const available = ref(false);
const show = ref(false);
const busy = ref(false);
const displayName = ref('');
const configuration = ref<any>({});
const error = ref('');
const feedback = ref<HTMLElement>();
const advancedError = ref('');
const selectedAuth = ref<string>();
const credential = ref('');
const formId = useId();
const multiDomain = computed(() => configuration.value.type === 'dns' &&
  lineValues(String(configuration.value.domain || '')).length > 1);
const supportsAccess = computed(() => props.withAccess && ['dns', 'static'].includes(configuration.value.type) &&
  ['', 'http', 'https'].includes(String(configuration.value.protocol || '').toLowerCase()) && !multiDomain.value);
const authMode = computed(() => selectedAuth.value ?? (supportsAccess.value ? 'GATEWAY_ONLY' : ''));
let requestId: string | undefined;

watch([displayName, configuration, authMode, credential], () => { requestId = undefined; }, { flush: 'sync' });

onMounted(async () => { if (!props.controlled) available.value = await gatewayEditingAvailable('source'); });

function open(source?: {name:string;host:string;port:number;scheme:string;authMode:string}) {
  displayName.value = source?.name || '';
  configuration.value = { type: 'dns', domain: source?.host || '', port: source?.port || 443, protocol: source?.scheme.toLowerCase() || 'https', properties: {} };
  error.value = '';
  advancedError.value = '';
  selectedAuth.value = source?.authMode;
  credential.value = '';
  show.value = true;
}
defineExpose({ open });

function close() {
  if (busy.value) return;
  credential.value = '';
  show.value = false;
}

function selectAuth(event: Event) {
  selectedAuth.value = (event.target as HTMLSelectElement).value;
  credential.value = '';
}

function updateAdvanced(event: Event) {
  try {
    const value = JSON.parse((event.target as HTMLTextAreaElement).value);
    if (!value || Array.isArray(value) || typeof value !== 'object') throw Error();
    configuration.value = value;
    advancedError.value = '';
  } catch {
    advancedError.value = '扩展配置格式有误，请修正后保存。';
  }
}

async function create() {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  try {
    if (advancedError.value) throw Error(advancedError.value);
    if (props.withAccess && !supportsAccess.value) {
      throw Error('请填写单个 HTTP 或 HTTPS 服务地址。集群服务请通过「接入已有业务服务」选择。');
    }
    const body = {
      displayName: displayName.value.trim(),
      configuration: configuration.value,
      ...(supportsAccess.value && authMode.value ? {
        access: {
          authMode: authMode.value,
          credential: authMode.value === 'FIXED_UPSTREAM_CREDENTIAL' ? credential.value.trim() || null : null,
        },
      } : {}),
    };
    requestId ??= crypto.randomUUID();
    const saved = await api<{ sourceName: string }>('/platform/gateway/service-sources', { method: 'POST', body, idem: requestId });
    credential.value = '';
    show.value = false;
    emit('saved', saved.sourceName);
  } catch (e) {
    if (e instanceof ApiError && ['SOURCE_CREATE_ROLLED_BACK', 'SOURCE_UPDATE_ROLLED_BACK'].includes(e.code)) requestId = undefined;
    error.value = errorMessage(e);
    await nextTick();
    feedback.value?.focus();
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <button v-if="!controlled && available" class="primary" @click="open()">登记服务</button>
  <Modal v-if="show" title="新增业务服务" @close="close">
    <form :id="formId" @submit.prevent="create">
      <fieldset :disabled="busy">
        <label class="field">
          服务名称
          <input v-model="displayName" required maxlength="100" placeholder="例如 集团 MaaS 服务">
        </label>
        <ServiceDiscoveryFields v-model="configuration" :single-http="withAccess"/>
        <template v-if="withAccess">
          <label class="field">
            调用上游时的认证
            <select :value="authMode" aria-label="调用上游时的认证" @change="selectAuth">
                <option v-for="mode in upstreamAuthModes" :key="mode.value" :value="mode.value">{{mode.label}}</option>
            </select>
            <small>{{upstreamAuthModes.find(mode=>mode.value===authMode)?.help}}</small>
          </label>
          <label v-if="authMode==='FIXED_UPSTREAM_CREDENTIAL'" class="field">
            固定上游凭据
            <input v-model="credential" type="password" autocomplete="new-password" maxlength="4096" required placeholder="如 Bearer …">
          </label>
        </template>
        <details v-else>
          <summary>扩展连接参数</summary>
          <textarea :value="JSON.stringify(configuration,null,2)" rows="12" class="configuration" aria-label="服务扩展参数" spellcheck="false" @change="updateAdvanced"/>
          <p v-if="advancedError" class="error">{{ advancedError }}</p>
        </details>
      </fieldset>
      <p v-if="error" ref="feedback" tabindex="-1" class="error" role="alert">{{ error }}</p>
    </form>
    <template #footer>
      <div class="actions">
        <button type="button" :disabled="busy" @click="close">取消</button>
        <button type="submit" :form="formId" class="primary" :disabled="busy">{{ busy ? '正在登记…' : '登记服务' }}</button>
      </div>
    </template>
  </Modal>
</template>

<style scoped>
fieldset { border: 0; padding: 0; min-width: 0; }
.configuration { box-sizing: border-box; width: 100%; padding: 12px; font: 12px/1.7 ui-monospace, monospace; border: 1px solid #d9e4e4; border-radius: 10px; background: #f4f8f8; }
details { margin: 16px 0; }
summary { cursor: pointer; font-weight: 600; }
</style>
