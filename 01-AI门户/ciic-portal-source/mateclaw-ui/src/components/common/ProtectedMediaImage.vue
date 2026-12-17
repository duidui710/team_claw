<template>
  <img v-if="src" :src="src" :alt="alt" />
  <slot v-else />
</template>

<script setup lang="ts">
import { ref, watch } from 'vue'
import { fetchAuthenticatedBlob } from '@/api'

const props = defineProps<{ path: string; alt: string }>()
const src = ref('')
watch(() => props.path, async (path, _, cleanup) => {
  let active = true
  let url = ''
  src.value = ''
  cleanup(() => {
    active = false
    if (url) URL.revokeObjectURL(url)
  })
  try {
    const blob = await fetchAuthenticatedBlob(path)
    if (active && blob.type.startsWith('image/')) src.value = url = URL.createObjectURL(blob)
  } catch { /* Keep the placeholder if the image is unavailable. */ }
}, { immediate: true })
</script>
