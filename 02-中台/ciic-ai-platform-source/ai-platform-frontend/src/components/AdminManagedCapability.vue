<script setup lang="ts">
import { computed, ref } from 'vue';
import { isAdmin } from '../state';
import CapabilityCapture from './CapabilityCapture.vue';
import GatewayRouteEditor from './GatewayRouteEditor.vue';
import GatewayBusinessRouteEditor from './GatewayBusinessRouteEditor.vue';
import LiveCapabilityRules from './LiveCapabilityRules.vue';
import NativeGrantManagement from './NativeGrantManagement.vue';
import PriceEditor from './PriceEditor.vue';
import Status from './Status.vue';

const props = defineProps<{ cap: any }>();
const emit = defineEmits<{ saved: [] }>();
const pane = ref('connection');
const resource = computed(() => props.cap.configurationResource);
const editable = computed(() => props.cap.accessMode !== 'ACCESS_REVIEW' && props.cap.canEditConfiguration !== false);
const protocol = computed(() => ({ MODEL: 'MODEL', MCP: 'MCP_STREAMABLE_HTTP' } as Record<string,string>)[props.cap.type] || 'HTTP');
const panes = computed(() => [
  { key:'connection', title:'接口与上游' },
  ...(resource.value?.pluginTarget && editable.value ? [{ key:'rules', title:'治理规则' }] : []),
  ...(props.cap.grantManagementEnabled ? [{ key:'grants', title:'使用授权' }] : []),
  { key:'capture', title:'调用记录' },
  ...(isAdmin.value && props.cap.type === 'MODEL' ? [{ key:'prices', title:'价格版本' }] : []),
]);

const displayedPane = computed(() => panes.value.some(option => option.key === pane.value) ? pane.value : 'connection');
</script>

<template>
  <section class="panel">
    <div class="statusline">
      <h2>接口设置</h2><Status :value="cap.status" />
      <RouterLink v-if="cap.canConfigureTrial && cap.trialInterfaceId" class="button" :to="`/manage/${cap.capabilityId}/trial/${cap.trialInterfaceId}`">配置网页试用</RouterLink>
    </div>
    <p v-for="item in cap.paths" :key="item.path" class="capability-path"><strong>调用路径</strong> <code>{{ item.path }}</code></p>
    <nav class="tabs" aria-label="接口配置">
      <button v-for="option in panes" :key="option.key" type="button"
        :class="{ active:displayedPane===option.key }" :aria-pressed="displayedPane===option.key" @click="pane=option.key">
        {{ option.title }}
      </button>
    </nav>
    <div v-if="displayedPane==='connection'">
      <p class="small muted">{{ cap.accessSummary }}</p>
      <div v-if="resource && editable" class="actions">
        <GatewayRouteEditor v-if="resource.kind === 'routes'" :name="resource.name" @saved="emit('saved')" />
        <GatewayBusinessRouteEditor v-else :name="resource.name" :kind="resource.kind" @saved="emit('saved')" />
        <RouterLink v-if="isAdmin" class="button" to="/admin/resources?section=consumers">管理访问凭据</RouterLink>
      </div>
      <p v-else-if="cap.accessMode === 'ACCESS_REVIEW'" class="notice warn">请先核实此接口的访问权限。</p>
      <p v-else-if="cap.canEditConfiguration === false" class="notice warn">当前访问规则下暂时无法修改接口配置。</p>
      <p v-else class="notice warn">请先核对服务状态，再修改接口配置。</p>
    </div>
    <LiveCapabilityRules v-if="displayedPane==='rules'" :key="resource.pluginTarget" :target="resource.pluginTarget"
      :name="cap.name" :path="cap.paths?.[0]?.path || ''" :protocol="protocol" @connection="pane='connection'" />
  </section>
  <PriceEditor v-if="displayedPane==='prices'" :key="cap.capabilityId" :capability-id="cap.capabilityId" />
  <NativeGrantManagement v-if="displayedPane==='grants'" :capability-id="cap.capabilityId"
    :direct-enabled="cap.administratorAccessListing === true" />
  <CapabilityCapture v-if="displayedPane==='capture'" :capability-id="cap.capabilityId" />
</template>

<style scoped>
.capability-path { display:flex; align-items:baseline; flex-wrap:wrap; gap:8px; font-size:13px; overflow-wrap:anywhere; }
.tabs { flex-wrap:wrap; }
</style>
