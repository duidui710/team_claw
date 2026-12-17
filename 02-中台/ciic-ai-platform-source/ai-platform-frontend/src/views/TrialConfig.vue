<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { api, ApiError, command, errorMessage } from '../api';
import { followOperation, operationLabel, operationTerminal, trialTargetFields, type Operation } from '../operation-tracking';
import { announceMarketUpdate, notify } from '../state';
import { useRemote } from '../useRemote';
import RemoteState from '../components/RemoteState.vue';
import UpstreamSelect from '../components/UpstreamSelect.vue';
import { providerPath, type InterfaceSpecification, type SelectedUpstream } from '../interface-specifications';

type Policy = { enabled: boolean; sideEffect: boolean; ttlSeconds: number; maxRequestBytes: number };
type KeyCheck = { method: string; expectedStatus: number; body?: string; readOnly: boolean };
type Target = {
  revisionId: string;
  state: string;
  nativeState?: string;
  operationId?: string;
  invocationAvailable: boolean;
  configuration?: { upstreamId: string; upstreamPath: string; upstreamModel?: string; authMode?: string };
  keyCheck?: KeyCheck;
};

const route = useRoute();
const capability = computed(() => '/market/capabilities/' + route.params.cap);
const base = computed(() => `/capabilities/${route.params.cap}/interfaces/${route.params.iface}`);
const trialLink = computed(() => `/trial/${route.params.cap}/${route.params.iface}`);
const form = ref<Policy>({ enabled: false, sideEffect: false, ttlSeconds: 60, maxRequestBytes: 1048576 });
const upstream = ref('');
const path = ref('');
const model = ref('');
const target = ref<Target>();
const pendingKeyCheck = ref<KeyCheck>();
const keyCheck = ref<KeyCheck>({ method: 'POST', expectedStatus: 200, body: '', readOnly: false });
const keyCheckError = ref('');
const error = ref('');
const busy = ref(false);
const advanced = ref(false);
const tracking = ref(false);
const trackingError = ref('');
const operation = ref<Operation>();
let controller: AbortController | undefined;
let generation = 0;

const r = useRemote(async signal => {
  const scope = base.value;
  const capPath = capability.value;
  const capId = String(route.params.cap);
  const ifaceId = String(route.params.iface);
  const cap = await api(capPath, { signal });
  if (!cap.canManage) throw new ApiError(403, 'FORBIDDEN', '请由此能力的管理员设置网页试用。');
  if (!cap.canConfigureTrial) throw new ApiError(409, 'TRIAL_CAPABILITY_UNAVAILABLE', '当前暂时无法调整试用设置。');
  const [policy, interfaces, current, protocols] = await Promise.all([
    api<Policy>(scope + '/trial-policy', { signal }).catch(reason => {
      if (reason instanceof ApiError && reason.code === 'TRIAL_CAPABILITY_UNAVAILABLE') return undefined;
      throw reason;
    }),
    api<any[]>(capPath + '/interfaces', { signal }),
    readTarget(scope, signal),
    api<InterfaceSpecification[]>('/interface-protocols', { signal }).catch(() => []),
  ]);
  const iface = interfaces.find(item => item.interfaceId === ifaceId);
  const revisionId = cap.activeRevisionId;
  let declaration: any;
  if (revisionId && cap.managementMode !== 'EDIT_CONFIGURATION') {
    try {
      const revision = await api('/capabilities/' + capId + '/revisions/' + revisionId, { signal });
      declaration = revision.configuration?.interfaces?.find((item: any) => item.interfaceId === ifaceId);
    } catch (reason) {
      if (signal.aborted) throw reason;
      // An existing trial or a manually selected target is still editable without revision defaults.
    }
  }
  const requiresModel = declaration ? !!declaration.aiRouting : !!iface?.logicalModel && !cap.trialSupported;
  let defaults = { upstream: '', path: '', model: '', name: '', useIntegrationKey: false };
  if (!current && declaration && !requiresModel && declaration.upstreamId) {
    try {
      const service = await api('/upstreams/' + encodeURIComponent(declaration.upstreamId), { signal });
      if (!service.archived && (service.authMode !== 'PASS_THROUGH' || service.hasCredential)) {
        defaults = {
          upstream: declaration.upstreamId, path: declaration.upstreamPath || '', model: '',
          name: service.name || '', useIntegrationKey: service.authMode === 'PASS_THROUGH',
        };
      }
    } catch (reason) {
      if (signal.aborted) throw reason;
    }
  }
  const canEnableWithDefaults = iface?.protocol === 'MODEL' && !!iface.callGuide?.model && !!policy && !policy.enabled
    && !current && !!defaults.upstream && !!defaults.path;
  return { policy, current, requiresModel, restTools: Array.isArray(declaration?.restMcp?.tools) ? declaration.restMcp.tools : undefined, defaults, canEnableWithDefaults, revisionId,
    contract: protocols.find(protocol => protocol.code === iface?.protocol) };
});

const selectedUpstream = ref<SelectedUpstream>();
const perToolPaths = computed(() => !!r.data.value?.restTools);
const providerUpstream = computed(() => selectedUpstream.value?.aiProvider
  && selectedUpstream.value.upstreamId === upstream.value && r.data.value?.contract ? selectedUpstream.value : undefined);
const resolvedProviderPath = computed(() => providerUpstream.value
  ? providerPath(providerUpstream.value, r.data.value?.contract) : '');
watch([providerUpstream, resolvedProviderPath], ([provider, resolved]) => {
  if (provider && !perToolPaths.value) path.value = resolved;
});

const configured = computed(() => r.data.value?.policy);
const locked = computed(() => busy.value || tracking.value);
const quickEnable = computed(() => !!r.data.value?.canEnableWithDefaults && !advanced.value);
const targetMatches = computed(() => {
  const fields = trialTargetFields(target.value);
  return fields.upstream === upstream.value && (perToolPaths.value || fields.path === path.value.trim()) &&
    fields.model === model.value.trim();
});
const policyChanged = computed(() => {
  const p = configured.value;
  return !!p && (p.enabled !== form.value.enabled || p.sideEffect !== form.value.sideEffect ||
    p.ttlSeconds !== form.value.ttlSeconds || p.maxRequestBytes !== form.value.maxRequestBytes);
});
const needsTarget = computed(() => !target.value || !targetMatches.value || target.value.state !== 'CONFIGURED' ||
  ['FAILED', 'BLOCKED', 'CANCELLED'].includes(target.value.nativeState || '') ||
  !!operation.value && ['FAILED', 'BLOCKED', 'CANCELLED'].includes(operation.value.state));
const canSave = computed(() => !locked.value && (form.value.enabled
  ? !!upstream.value && (perToolPaths.value || !!path.value.trim()) && (!r.data.value?.requiresModel || !!model.value.trim()) &&
    (policyChanged.value || needsTarget.value || !target.value?.invocationAvailable)
  : policyChanged.value));
const status = computed(() => {
  if (tracking.value) return '正在验证试用';
  if (!configured.value) return '试用配置暂不可编辑';
  if (target.value?.invocationAvailable) return '网页试用已启用';
  if (configured.value?.enabled && target.value?.state === 'STALE') return '发布版本或策略已更新，请重新验证试用';
  if (configured.value?.enabled) return '网页试用待验证';
  return '网页试用未启用';
});

watch(() => [target.value?.revisionId, target.value?.keyCheck], () => {
  keyCheck.value = target.value?.keyCheck ? { ...target.value.keyCheck } :
    { method: 'POST', expectedStatus: 200, body: '', readOnly: false };
  keyCheckError.value = '';
});

async function readTarget(scope: string, signal?: AbortSignal) {
  try {
    return await api<Target>(scope + '/trial-gateway', { signal });
  } catch (reason) {
    if (!(reason instanceof ApiError && reason.status === 404)) throw reason;
  }
}

async function load() {
  const current = ++generation;
  controller?.abort();
  busy.value = false;
  advanced.value = false;
  tracking.value = false;
  operation.value = undefined;
  target.value = undefined;
  pendingKeyCheck.value = undefined;
  error.value = '';
  trackingError.value = '';
  await r.load();
  const data = r.data.value;
  if (current !== generation || !data) return;
  if (data.policy) setFormPolicy(data.policy);
  target.value = data.current;
  const fields = data.current ? trialTargetFields(data.current) : data.defaults;
  upstream.value = fields.upstream;
  path.value = fields.path;
  model.value = data.requiresModel ? fields.model : '';
  if (data.current?.operationId && !['ACTIVATED', 'PREPARED', 'FAILED', 'CANCELLED', 'BLOCKED'].includes(data.current.nativeState || '')) {
    void track(data.current.operationId);
  }
}
function setFormPolicy({ enabled, sideEffect, ttlSeconds, maxRequestBytes }: Policy) {
  form.value = { enabled, sideEffect, ttlSeconds, maxRequestBytes };
}
watch(base, load, { immediate: true });
onUnmounted(() => { generation++; controller?.abort(); });

async function track(id: string) {
  controller?.abort();
  const run = generation;
  const scope = base.value;
  const capabilityId = String(route.params.cap);
  const next = new AbortController();
  controller = next;
  tracking.value = true;
  trackingError.value = '';
  try {
    const result = await followOperation(
      signal => api('/capability-operations/' + id, { signal }),
      value => { operation.value = value; },
      next.signal,
    );
    const value = await readTarget(scope, next.signal);
    if (next.signal.aborted || run !== generation) return;
    target.value = value;
    if (!configured.value) {
      const policy = await api<Policy>(scope + '/trial-policy', { signal: next.signal });
      if (next.signal.aborted || run !== generation || !r.data.value) return;
      r.data.value.policy = policy;
      setFormPolicy(policy);
    }
    if (result.state === 'SUCCEEDED' && value?.invocationAvailable) {
      announceMarketUpdate(capabilityId);
      notify('网页试用已启用。');
    }
  } catch (reason) {
    if (!next.signal.aborted && run === generation) {
      trackingError.value = '暂时无法读取验证结果。' + errorMessage(reason);
    }
  } finally {
    if (controller === next) tracking.value = false;
  }
}

async function save() {
  const useDefaults = quickEnable.value;
  if (useDefaults && !locked.value && !target.value?.invocationAvailable) form.value.enabled = true;
  if (!canSave.value || !configured.value) return;
  const run = generation;
  const scope = base.value;
  const capPath = capability.value;
  const capabilityId = String(route.params.cap);
  const revisionId = r.data.value?.revisionId;
  const policy = { ...form.value };
  const usePublishedToolPaths = perToolPaths.value;
  const newTarget = { upstreamId: upstream.value, upstreamPath: usePublishedToolPaths ? null : path.value.trim(), upstreamModel: model.value.trim() || null };
  const latestVersion = async () => {
    const cap = await api(capPath);
    if ((useDefaults || usePublishedToolPaths) && cap.activeRevisionId !== revisionId) {
      throw Error(usePublishedToolPaths ? '发布版本已更新，请刷新并核对工具路径后再保存。' : '发布版本已更新，请刷新后再开启试用。');
    }
    return cap.version;
  };
  busy.value = true;
  error.value = '';
  try {
    if (policy.enabled && (policyChanged.value || needsTarget.value)) {
      if (!usePublishedToolPaths && !newTarget.upstreamPath?.startsWith('/')) throw Error('上游接口路径须以 / 开头。');
      const service = await api('/upstreams/' + encodeURIComponent(newTarget.upstreamId));
      if (run !== generation) return;
      if (service.archived) throw Error('所选服务已归档，请重新选择。');
      if (service.authMode === 'PASS_THROUGH' && !service.hasCredential) {
        throw Error('请在所选接入中配置联调 Key 后再启用试用。');
      }
      if (r.data.value?.requiresModel && service.authMode !== 'FIXED_UPSTREAM_CREDENTIAL') {
        throw Error('模型部署池的试用需要选择已配置独立凭据的服务。');
      }
    }
    if (policyChanged.value) {
      const version = await latestVersion();
      if (run !== generation) return;
      const value = await api<Policy>(scope + '/trial-policy', { method: 'PUT', version, body: policy });
      if (run !== generation || !r.data.value) return;
      r.data.value.policy = value;
      const updated = await readTarget(scope);
      if (run !== generation) return;
      target.value = updated;
    }
    if (!policy.enabled) {
      announceMarketUpdate(capabilityId);
      notify('网页试用设置已保存。');
      return;
    }
    if (needsTarget.value) {
      const carriedCheck = targetMatches.value ? target.value?.keyCheck ?? pendingKeyCheck.value : undefined;
      const version = await latestVersion();
      if (run !== generation) return;
      const value = await command<Target>(scope + '/trial-gateway', newTarget, version, 'PUT');
      if (run !== generation) return;
      target.value = value;
      pendingKeyCheck.value = carriedCheck;
      operation.value = undefined;
    }
    const current = target.value;
    if (!current || current.invocationAvailable) return;
    const revisionPath = scope + '/trial-gateway-revisions/' + current.revisionId;
    if (pendingKeyCheck.value) {
      const value = await api<Target>(revisionPath + '/key-check', { method: 'PUT', body: pendingKeyCheck.value });
      if (run !== generation) return;
      target.value = value;
      pendingKeyCheck.value = undefined;
    }
    if (current.operationId) {
      void track(current.operationId);
      return;
    }
    const version = await latestVersion();
    if (run !== generation) return;
    const accepted = await command<Operation>(revisionPath + '/prepare', {}, version);
    announceMarketUpdate(capabilityId);
    if (run !== generation) return;
    operation.value = accepted;
    target.value = { ...current, operationId: accepted.operationId };
    void track(accepted.operationId);
  } catch (reason) {
    if (run !== generation) return;
    error.value = errorMessage(reason);
    // A timeout can occur after the server accepted one of the steps.
    const latest = await Promise.allSettled([api<Policy>(scope + '/trial-policy'), readTarget(scope)]);
    if (run !== generation || !r.data.value) return;
    if (latest[0].status === 'fulfilled') r.data.value.policy = latest[0].value;
    if (latest[1].status === 'fulfilled') target.value = latest[1].value;
    const current = target.value;
    if (current?.operationId && !current.invocationAvailable &&
      !['FAILED', 'BLOCKED', 'CANCELLED', 'PREPARED', 'ACTIVATED'].includes(current.nativeState || '')) {
      void track(current.operationId);
    }
  } finally {
    if (run === generation) busy.value = false;
  }
}

async function saveKeyCheck() {
  if (locked.value || !target.value || !keyCheck.value.readOnly) return;
  const run = generation;
  busy.value = true;
  keyCheckError.value = '';
  try {
    const value = await api<Target>(base.value + '/trial-gateway-revisions/' + target.value.revisionId + '/key-check',
      { method: 'PUT', body: keyCheck.value });
    if (run !== generation) return;
    target.value = value;
    pendingKeyCheck.value = undefined;
    notify('联调 Key 校验请求已保存。');
  } catch (reason) {
    if (run === generation) keyCheckError.value = errorMessage(reason);
  } finally {
    if (run === generation) busy.value = false;
  }
}
</script>

<template>
  <div class="head">
    <h1>试用配置</h1>
    <RouterLink :to="{ path: '/manage/' + route.params.cap, query: { pane: 'trial' } }">返回能力管理</RouterLink>
  </div>
  <RemoteState :loading="r.loading.value" :error="r.error.value" @retry="load">
    <section v-if="r.data.value" class="panel trial-configuration">
      <div class="trial-status">
        <strong role="status">{{status}}</strong>
        <RouterLink v-if="target?.invocationAvailable" class="button" :to="trialLink">立即试用</RouterLink>
      </div>
      <p v-if="tracking" class="small muted">验证完成后，市场会显示「立即试用」。</p>
      <form @submit.prevent="save">
        <div v-if="quickEnable" class="trial-defaults">
          <p>沿用已发布的接入 <strong>{{r.data.value.defaults.name}}</strong>
            <template v-if="r.data.value.defaults.useIntegrationKey">和已登记的联调 Key</template>。</p>
          <code>{{r.data.value.defaults.path}}</code>
          <button type="button" :disabled="locked" @click="advanced=true">调整试用设置</button>
        </div>
        <fieldset v-else :disabled="locked || !configured">
          <label class="check"><input v-model="form.enabled" type="checkbox">允许网页试用</label>
          <div class="grid two target-fields">
            <UpstreamSelect v-model="upstream" label="试用服务" :disabled="locked" :required="form.enabled"
              :require-fixed-credential="r.data.value.requiresModel" for-trial @resolved="selectedUpstream=$event"/>
            <label v-if="!perToolPaths" class="field">上游接口路径
              <input v-model="path" :readonly="!!providerUpstream" :required="form.enabled" placeholder="/v1/chat/completions">
              <small v-if="providerUpstream && !path">此提供者的地址与接口协议不匹配。</small>
            </label>
          </div>
          <label v-if="r.data.value.requiresModel" class="field">实际模型名称
            <input v-model="model" :required="form.enabled" maxlength="128">
          </label>
          <div v-if="perToolPaths">
            <p class="small muted">试用沿用发布版本中各工具的 HTTP 路径。请确认试用服务提供以下路径：</p>
            <ul class="small"><li v-for="tool in r.data.value.restTools" :key="tool.name">{{tool.name}} · <code>{{tool.path}}</code></li></ul>
          </div>
          <p class="small muted"><template v-if="!perToolPaths">可沿用已发布的服务和路径。</template>透传接入使用已保存的联调 Key。</p>
          <details>
            <summary>试用限制</summary>
            <label class="check"><input v-model="form.sideEffect" type="checkbox">请求可能产生业务副作用</label>
            <div class="grid two">
              <label class="field">许可时长（秒）
                <input v-model.number="form.ttlSeconds" type="number" min="10" max="300" required>
              </label>
              <label class="field">最大请求字节
                <input v-model.number="form.maxRequestBytes" type="number" min="1" max="16777216" required>
              </label>
            </div>
          </details>
        </fieldset>
        <p v-if="error" class="error" role="alert">{{error}}</p>
        <p v-if="operation && !tracking && operation.state!=='SUCCEEDED' && operationTerminal(operation.state)" class="error" role="alert">
          {{operationLabel(operation)}}<template v-if="operation.errorCode">（{{operation.errorCode}}）</template>
        </p>
        <p v-if="trackingError" class="notice warn" role="status">
          {{trackingError}}
          <button v-if="target?.operationId" type="button" @click="track(target.operationId)">重新读取验证结果</button>
        </p>
        <p v-if="!configured && !tracking && !trackingError" class="muted">
          <button type="button" @click="load">重新读取试用配置</button>
        </p>
        <div v-if="!quickEnable || !target?.invocationAvailable" class="actions trial-submit">
          <button type="submit" class="primary" :disabled="quickEnable ? locked : !canSave">
            {{busy?'正在保存…':tracking?'正在验证…':quickEnable?'开启网页试用':form.enabled?'保存并验证试用':'保存设置'}}
          </button>
        </div>
      </form>
      <details v-if="target?.configuration?.authMode==='PASS_THROUGH' && target.state==='CONFIGURED'" class="key-check">
        <summary>联调 Key 校验请求</summary>
        <p class="small muted">更换 Key 时，此请求用于验证新 Key 能调用当前试用上游。与发布使用相同路径且试用无副作用时，可沿用发布预检。</p>
        <form @submit.prevent="saveKeyCheck">
          <fieldset :disabled="locked">
            <div class="grid two">
              <label class="field">校验请求方法<select v-model="keyCheck.method"><option>POST</option><option>GET</option></select></label>
              <label class="field">预期成功状态码<input v-model.number="keyCheck.expectedStatus" type="number" min="200" max="299" required></label>
            </div>
            <label class="field">校验 JSON 请求体<textarea v-model="keyCheck.body" rows="4" maxlength="4096"></textarea></label>
            <label class="check"><input v-model="keyCheck.readOnly" type="checkbox" required>确认校验请求无业务副作用</label>
          </fieldset>
          <p v-if="keyCheckError" class="error" role="alert">{{keyCheckError}}</p>
          <button :disabled="locked||!keyCheck.readOnly">保存 Key 校验请求</button>
        </form>
      </details>
    </section>
  </RemoteState>
</template>

<style scoped>
.trial-configuration { max-width: 980px; }
.trial-status { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:12px; border-bottom:1px solid var(--line); padding-bottom:14px; margin-bottom:16px; }
.target-fields { align-items:start; }
.trial-defaults p { margin: 0 0 6px; }
.trial-defaults code { display: block; overflow-wrap: anywhere; color: var(--muted); }
.trial-defaults button { margin-top: 12px; }
fieldset { min-width:0; padding:0; margin:0; border:0; }
summary { cursor:pointer; font-weight:600; }
details > form, details > .check { margin-top:12px; }
.trial-submit { margin-top:18px; }
.key-check { border-top:1px solid var(--line); margin-top:20px; padding-top:16px; }
</style>
