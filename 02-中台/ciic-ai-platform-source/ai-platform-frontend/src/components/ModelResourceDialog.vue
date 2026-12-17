<script setup lang="ts">
import { upstreamAuthLabel } from '../upstream-auth-copy';
import { computed, onUnmounted, ref, useId, watch } from 'vue';
import { api, ApiError, errorMessage } from '../api';
import { useRemote } from '../useRemote';
import { serviceKeyCredential } from '../service-key';
import Modal from './Modal.vue';
import ResourceConfigurationFields from './ResourceConfigurationFields.vue';

const props = defineProps<{ provider?: string }>();
const emit = defineEmits<{ close: []; saved: [name: string] }>();
const editing = computed(() => Boolean(props.provider));
const base = '/platform/gateway/configurations/ai-providers';
const title = computed(() => editing.value ? '编辑 AI 服务提供者' : '新增 AI 服务提供者');
const formId = useId();
const form = useRemote(signal => api(base + '/' + (props.provider ? encodeURIComponent(props.provider) : '_template'), { signal }));
const configuration = ref<Record<string, any>>({});
const providerFields = ref<{ validate(): void }>();
const name = ref(''), token = ref('');
const addressMode = ref<'BASE_URL' | 'ENDPOINT'>('BASE_URL');
const authMode = ref<'FIXED_UPSTREAM_CREDENTIAL' | 'PASS_THROUGH'>('FIXED_UPSTREAM_CREDENTIAL');
const accessOptions = computed(() => !editing.value && form.data.value?.providerAccessOptions === true);
const displayNames = computed(() => !editing.value && form.data.value?.providerDisplayNames === true);
const openAiOptions = computed(() => accessOptions.value && configuration.value.type === 'openai');
const passthrough = computed(() => openAiOptions.value && authMode.value === 'PASS_THROUGH');
const saving = ref(false), error = ref(''), conflict = ref(false);
let idempotencyKey: string | undefined;

watch(form.data, value => { configuration.value = value?.editableConfiguration ?? value?.configuration ?? {}; });
watch([configuration, name, token, addressMode, authMode], () => { idempotencyKey = undefined; }, { deep: true, flush: 'sync' });
watch(passthrough, () => { token.value = ''; });
void form.load();

function close() {
  if (!saving.value) emit('close');
}

async function save() {
  if (saving.value) return;
  const resourceName = props.provider ?? name.value.trim();
  saving.value = true;
  error.value = '';
  conflict.value = false;
  try {
    providerFields.value?.validate();
    const credential = passthrough.value
      ? serviceKeyCredential(token.value)
      : token.value.trim().replace(/^Bearer(?:\s+|$)/i, '');
    if (!editing.value) {
      if (displayNames.value) {
        if (!resourceName || resourceName.length > 100 || /\p{Cc}/u.test(resourceName)) {
          throw new Error('请填写 1–100 个字符的提供者名称。');
        }
      } else if (passthrough.value) {
        if (!/^[a-z0-9](?:[a-z0-9-]{0,48}[a-z0-9])?$/.test(resourceName) || resourceName.startsWith('platform-')) {
          throw new Error('透传提供者名称须使用 1–50 个小写英文字母、数字或连字符，首尾使用字母或数字。');
        }
      } else if (!/^[A-Za-z0-9][A-Za-z0-9._-]{0,252}$/.test(resourceName)) {
        throw new Error('名称须以英文字母或数字开头，可用英文、数字、点、下划线和连字符。');
      }
    }
    if (!editing.value && !passthrough.value && (!credential || /\s/.test(credential))) {
      throw new Error('请填写一个有效的上游 Token。');
    }
    const providerAccess = accessOptions.value ? {
      ...(openAiOptions.value ? { addressMode: addressMode.value } : {}),
      authMode: passthrough.value ? 'PASS_THROUGH' : 'FIXED_UPSTREAM_CREDENTIAL',
      ...(passthrough.value && credential ? { trialCredential: credential } : {}),
    } : {};
    const operation = await api<{ state: string; name?: string }>(base + (editing.value ? '/' + encodeURIComponent(resourceName) : ''), {
      method: editing.value ? 'PUT' : 'POST',
      body: editing.value ? { configuration: configuration.value } : {
        ...(displayNames.value ? { displayName: resourceName } : { name: resourceName }),
        configuration: configuration.value, ...providerAccess,
        ...(passthrough.value ? {} : { credential }),
      },
      version: editing.value ? form.data.value?.configurationVersion : undefined,
      idem: idempotencyKey ??= crypto.randomUUID(),
    });
    if (operation.state !== 'SUCCEEDED') throw new Error('暂未确认保存结果，请刷新列表查看提供者配置。');
    token.value = '';
    emit('saved', operation.name ?? resourceName);
  } catch (failure) {
    error.value = errorMessage(failure);
    conflict.value = failure instanceof ApiError && failure.code === 'VERSION_CONFLICT';
  } finally {
    saving.value = false;
  }
}

onUnmounted(() => { token.value = ''; });
</script>

<template>
  <Modal :title="title" @close="close">
    <p v-if="form.loading.value" role="status" class="muted">正在读取配置…</p>
    <template v-else-if="form.error.value">
      <p role="alert" class="error">{{ form.error.value }}</p>
      <button type="button" @click="form.load">重新读取</button>
    </template>
    <form v-else-if="form.data.value" :id="formId" @submit.prevent="save">
      <fieldset :disabled="saving || form.data.value.editable === false">
        <p v-if="editing" class="muted">{{ form.data.value.displayName || provider }}</p>
        <label v-else class="field">
          提供者名称
          <input v-model="name" required :maxlength="displayNames ? 100 : passthrough ? 50 : 253" autocomplete="off"
                 :placeholder="displayNames ? '例如 集团 MaaS 平台' : '例如 group-maas'"
                 aria-label="提供者名称" :aria-describedby="formId + '-name-help'">
          <small :id="formId + '-name-help'">{{ displayNames ? '支持中文，最多 100 个字符。' : passthrough ? '使用小写英文字母、数字和连字符。' : '以英文字母或数字开头，可用点、下划线和连字符。' }}</small>
        </label>
        <ResourceConfigurationFields ref="providerFields" v-model="configuration" kind="ai-providers" :creation="!editing"
          :provider-address-mode="openAiOptions ? addressMode : undefined">
          <template v-if="openAiOptions" #provider-address-mode>
            <label class="field">
              地址填写方式
              <select v-model="addressMode" aria-label="地址填写方式">
                <option value="BASE_URL">Base URL</option>
                <option value="ENDPOINT">完整接口地址</option>
              </select>
            </label>
          </template>
        </ResourceConfigurationFields>
        <label v-if="openAiOptions" class="field">
          上游鉴权
          <select v-model="authMode" aria-label="上游鉴权">
            <option value="FIXED_UPSTREAM_CREDENTIAL">{{ upstreamAuthLabel('FIXED_UPSTREAM_CREDENTIAL') }}</option>
            <option value="PASS_THROUGH">{{ upstreamAuthLabel('PASS_THROUGH') }}</option>
          </select>
          <small v-if="passthrough">正式调用在网关验权后，原样转发调用方的 Authorization。</small>
          <small v-else>网关调用此提供者时使用此处填写的上游 Token。</small>
        </label>
        <label v-if="!editing" class="field">
          {{ passthrough ? '联调 Key' : '上游 Token' }}
          <input v-model="token" :aria-label="passthrough ? '联调 Key' : '上游 Token'" type="password"
            :required="!passthrough" :maxlength="passthrough ? 263 : 4096" autocomplete="new-password"
            :placeholder="passthrough ? '粘贴联调 Key' : undefined">
          <small v-if="passthrough">仅用于上线检查和网页试用。可在上游服务列表补填或更换。</small>
        </label>
      </fieldset>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
      <button v-if="conflict" type="button" @click="form.load">读取最新配置</button>
    </form>
    <template #footer>
      <div class="actions">
        <button type="button" :disabled="saving" @click="close">取消</button>
        <button v-if="form.data.value && !form.error.value && form.data.value.editable !== false" type="submit" :form="formId" class="primary"
                :disabled="saving || form.loading.value">{{ saving ? '正在保存…' : editing ? '保存修改' : '创建提供者' }}</button>
      </div>
    </template>
  </Modal>
</template>

<style scoped>
fieldset { border: 0; padding: 0; min-width: 0; margin: 0; }
</style>
