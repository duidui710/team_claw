<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRoute } from 'vue-router';
import { errorMessage } from './api';
import { isAdmin, logout, notify, toast, user } from './state';
import Icon from './components/Icon.vue';

const route = useRoute();
const showMenu = ref(false);
const menuButton = ref<HTMLButtonElement>();
const menuGroups = computed(() => [
  { label: '', links: [
    { path: '/market', label: 'AI 能力市场', icon: 'market' },
    { path: '/applications', label: '我的应用', icon: 'apps' },
    { path: '/observations', label: '调用与用量', icon: 'observations' },
  ] },
  { label: '能力供给', links: [
    { path: '/manage', label: '能力管理', icon: 'manage' },
    { path: '/upstreams', label: '上游服务管理', icon: 'upstreams' },
    { path: '/reviews', label: '申请与审核', icon: 'reviews' },
  ] },
  ...(isAdmin.value ? [{ label: '', links: [{ path: '/admin', label: '平台管理', icon: 'admin' }] }] : []),
]);

function active(path: string) {
  if (path === '/market' && /^\/(capabilities|trial)\//.test(route.path)) return true;
  if (path === '/manage' && route.path.startsWith('/trial-config/')) return true;
  if (path === '/observations' && route.path.startsWith('/calls/')) return true;
  return route.path === path || route.path.startsWith(path + '/');
}

function closeMenu() {
  if (!showMenu.value) return;
  showMenu.value = false;
  menuButton.value?.focus();
}

async function leave() {
  try { await logout(); }
  catch (error) { notify(errorMessage(error)); }
}
</script>

<template>
  <RouterView v-if="route.meta.public" />
  <template v-else-if="user">
    <aside class="workspace-rail" @keydown.esc="closeMenu">
      <div class="rail-top">
        <RouterLink to="/market" class="workspace-brand" @click="showMenu = false">
          <span class="brand-mark" aria-hidden="true"><Icon name="brand" /></span>
          AI 能力中台
        </RouterLink>
        <button ref="menuButton" type="button" class="menu-toggle" aria-controls="workspace-nav"
                :aria-expanded="showMenu" @click="showMenu = !showMenu">
          {{ showMenu ? '收起菜单' : '菜单' }}
        </button>
      </div>
      <nav id="workspace-nav" class="workspace-nav" :class="{ 'is-open': showMenu }" aria-label="主导航">
        <div v-for="(group, index) in menuGroups" :key="index" class="rail-group">
          <p v-if="group.label" class="rail-label">{{ group.label }}</p>
          <RouterLink v-for="link in group.links" :key="link.path" :to="link.path"
                      :class="{ active: active(link.path) }" :aria-current="active(link.path) ? (route.path === link.path ? 'page' : 'true') : undefined"
                      @click="showMenu = false">
            <Icon :name="link.icon" />{{ link.label }}
          </RouterLink>
        </div>
      </nav>
    </aside>
    <main class="workspace-main">
      <header class="workspace-bar">
        <div class="workspace-context"><span>集团工作空间</span><span v-if="route.meta.title" class="workspace-location">{{ route.meta.title }}</span></div>
        <div class="workspace-account">
          <span class="account-name" :title="user.username || undefined"><Icon name="user" />{{ user.username || '当前用户' }}</span>
          <button type="button" class="sign-out" @click="leave">退出</button>
        </div>
      </header>
      <div class="page-content"><RouterView /></div>
    </main>
  </template>
  <div v-if="toast" id="toast" role="status">{{ toast }}</div>
</template>
