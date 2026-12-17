<template>
  <main class="initial-password-page">
    <ChangePasswordDialog :visible="true" required />
  </main>
</template>

<script setup lang="ts">
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'
</script>

<style scoped>
.initial-password-page { min-height: 100vh; background: var(--mc-bg-base, #f7f8fa); }
</style>
