<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { api, command, errorMessage } from '../api';
import { finishRuleMutation, routePluginPath } from '../routeGovernance';
import { websitePolicies } from '../websiteGovernance';
import WebsitePolicyFields from './WebsitePolicyFields.vue';

const props = defineProps<{ target: string; plugin: string; embedded?: boolean }>();
const emit = defineEmits<{ saved: [] }>();
const fields = ref<InstanceType<typeof WebsitePolicyFields>>();
const configuration = ref<any>();
const version = ref<string>();
const working = ref(false);
const error = ref('');
const endpoint = () => routePluginPath(props.target, props.plugin);
onMounted(async () => {
  try {
    const view = await api(endpoint());
    if (!view.editable) throw new Error('此规则由其他范围管理。');
    configuration.value = view.editableConfiguration;
    version.value = view.configurationVersion;
  } catch (reason) {
    error.value = errorMessage(reason);
  }
});
async function save() {
  if (!configuration.value || working.value) return;
  working.value = true;
  error.value = '';
  try {
    if (configuration.value.enabled) fields.value?.validate();
    await finishRuleMutation(await command(endpoint(), { configuration: configuration.value }, version.value, 'PUT'));
    emit('saved');
  } catch (reason) {
    error.value = errorMessage(reason);
  } finally {
    working.value = false;
  }
}
defineExpose({ save });
</script>

<template>
  <p class="small muted">仅在所选网页入口配置。{{ websitePolicies[plugin]?.scope }}</p>
  <p v-if="!configuration && !error" role="status">正在读取规则…</p>
  <form v-if="configuration" @submit.prevent="save">
    <fieldset :disabled="working">
      <label class="check"><input v-model="configuration.enabled" role="switch" type="checkbox">启用{{websitePolicies[plugin]?.title}}</label>
      <WebsitePolicyFields v-if="configuration.enabled" ref="fields" :plugin="plugin" v-model="configuration.settings" />
      <button v-if="!embedded" class="primary" type="submit">{{ working ? '正在保存…' : '保存规则' }}</button>
      <p v-else-if="working" role="status">正在应用规则…</p>
    </fieldset>
  </form>
  <p v-if="error" role="alert" class="error">{{ error }}</p>
</template>

<style scoped>
fieldset { border:0; padding:0; min-width:0; }
</style>
