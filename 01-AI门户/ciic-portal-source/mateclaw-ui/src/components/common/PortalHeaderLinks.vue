<template>
  <template v-for="link in visibleLinks" :key="link.id">
    <a v-if="link.newTab || !link.url.startsWith('/')" :href="href(link.url)"
      :target="link.newTab ? '_blank' : undefined" rel="noopener noreferrer"
      class="portal-nav-link" :title="link.tooltip || link.name">
      <PortalLinkIcon :icon="link.icon" /><span>{{ link.name }}</span>
    </a>
    <router-link v-else :to="link.url" class="portal-nav-link" :title="link.tooltip || link.name">
      <PortalLinkIcon :icon="link.icon" /><span>{{ link.name }}</span>
    </router-link>
  </template>
</template>
<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { usePortalLinksStore } from '@/stores/usePortalLinksStore'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { appPath } from '@/utils/publicPath'
import { isSafePortalUrl } from '@/utils/portalLinks'
import PortalLinkIcon from './PortalLinkIcon.vue'
const store = usePortalLinksStore()
const workspace = useWorkspaceStore()
const visibleLinks = computed(() => store.links.filter(link => link.enabled && isSafePortalUrl(link.url) && (!link.adminOnly || workspace.isGlobalAdmin)))
const href = (url: string) => url.startsWith('/') ? appPath(url) : url
onMounted(() => { void store.load().catch(() => { /* keep safe built-in links */ }) })
</script>
<style scoped>
.portal-nav-link { display: inline-flex; align-items: center; gap: 6px; color: var(--mc-text-secondary); text-decoration: none; white-space: nowrap; font-size: 14px; font-weight: 600; min-height: 36px; }
.portal-nav-link:hover { color: var(--mc-primary); }
.portal-nav-link svg { width: 17px; height: 17px; flex-shrink: 0; }
@media (max-width: 640px) { .portal-nav-link span { display: none; } }
</style>
