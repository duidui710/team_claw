<script setup lang="ts">
import { ref } from 'vue';
import { api, errorMessage } from '../api';
import Modal from './Modal.vue';
import NativePluginFields from './NativePluginFields.vue';
import SharedRuleTargets from './SharedRuleTargets.vue';

defineProps<{ routes: InstanceType<typeof SharedRuleTargets>['$props']['routes'] }>();
const emit = defineEmits<{ close: []; saved: [value: { name: string; ruleId: string }] }>();
const policies = [
  { key: 'request-block', name: '请求屏蔽' },
  { key: 'ip-restriction', name: 'IP 访问控制' },
  { key: 'cors', name: '浏览器跨域访问' },
];
const policy = ref(policies[0].key);
const name = ref('');
const conditions = ref<Record<string, string[]>>({});
const settings = ref<Record<string, unknown>>({});
const enabled = ref(true);
const saving = ref(false);
const error = ref('');
const fields = ref<InstanceType<typeof NativePluginFields>>();
let previous = '';
let idempotencyKey = '';

async function save() {
  saving.value = true;
  error.value = '';
  try {
    fields.value?.validate();
    if (!Object.values(conditions.value).some(values => values.length)) throw new Error('请至少选择一个生效目标。');
    const body = { policy: policy.value, name: name.value.trim(), conditions: conditions.value, settings: settings.value, enabled: enabled.value };
    const signature = JSON.stringify(body);
    if (signature !== previous) {
      previous = signature;
      idempotencyKey = crypto.randomUUID();
    }
    const result = await api<{ name: string; ruleId: string }>('/platform/gateway/configurations/shared-rules',
      { method: 'POST', body, idem: idempotencyKey });
    emit('saved', result);
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <Modal title="新建共享规则" @close="!saving && emit('close')">
    <form @submit.prevent="save">
      <label class="field">规则名称<input v-model="name" autocomplete="off" required maxlength="80"></label>
      <label class="field">规则类型
        <select v-model="policy" aria-label="规则类型" @change="settings = {}">
          <option v-for="item in policies" :key="item.key" :value="item.key">{{ item.name }}</option>
        </select>
      </label>
      <SharedRuleTargets v-model="conditions" :routes="routes" />
      <label class="toggle"><input v-model="enabled" type="checkbox">保存后启用</label>
      <NativePluginFields :key="policy" ref="fields" v-model="settings" :name="policy" :enabled="enabled" />
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <div class="actions">
        <button type="button" :disabled="saving" @click="emit('close')">取消</button>
        <button class="primary" :disabled="saving" type="submit">{{ saving ? '正在保存…' : '保存共享规则' }}</button>
      </div>
    </form>
  </Modal>
</template>
