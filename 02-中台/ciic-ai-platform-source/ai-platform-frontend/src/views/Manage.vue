<script setup lang="ts">
import { ref } from 'vue';
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router';
import CapabilityConfigurationWorkspace from '../components/CapabilityConfigurationWorkspace.vue';

const route = useRoute(), router = useRouter();
const workspace = ref<InstanceType<typeof CapabilityConfigurationWorkspace>>();
onBeforeRouteLeave(to => to.path === '/login' || workspace.value?.discardDraftChanges());
onBeforeRouteUpdate((to, from) => {
  const targetChanged = to.params.id !== from.params.id || to.query.interface !== from.query.interface || to.query.revision !== from.query.revision;
  return !targetChanged || workspace.value?.canNavigate();
});
</script>

<template>
  <CapabilityConfigurationWorkspace ref="workspace" :capability-id="String(route.params.id || '')"
    :interface-id="typeof route.query.interface === 'string' ? route.query.interface : undefined"
    :revision-id="typeof route.query.revision === 'string' ? route.query.revision : undefined"
    :initial-pane="typeof route.query.pane === 'string' ? route.query.pane : undefined"
    @created="router.push('/manage/' + $event)" />
</template>
