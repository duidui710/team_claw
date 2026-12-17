<template>
  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" aria-hidden="true">
    <path v-for="(path, index) in paths" :key="index" :d="path" />
  </svg>
</template>
<script setup lang="ts">
import { computed } from 'vue'
import { portalIconPaths } from '@/utils/portalLinks'
const props = defineProps<{ icon: string }>()
const paths = computed(() => portalIconPaths[props.icon] || portalIconPaths.link)
</script>
