<script setup lang="ts">
import { defineAsyncComponent } from 'vue'
import { usesUserCenter } from '@/utils/auth'
const Management = usesUserCenter
  ? defineAsyncComponent(() => import('./mdm/Management.vue'))
  : defineAsyncComponent(() => import('./LegacyMdmManagement.vue'))
</script>
<template><Management /></template>
