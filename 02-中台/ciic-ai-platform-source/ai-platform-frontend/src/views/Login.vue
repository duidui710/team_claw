<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { api, apiRoot, errorMessage } from '../api';
import { login } from '../state';
import Icon from '../components/Icon.vue';

const router = useRouter();
const route = useRoute();
const username = ref('');
const password = ref('');
const busy = ref(false);
const error = ref('');
const mode = ref<'password' | 'user-center'>();
const modeError = ref('');
const oidcError = computed(() => {
  switch (route.query.oidc) {
    case 'access_denied': return '此账号没有中台访问权限，请联系管理员。';
    case 'identity_unavailable': return '暂时无法校验用户中心账号，请稍后重试。';
    case 'login_failed': return '用户中心登录未完成，请重新尝试。';
    default: return '';
  }
});
async function loadMode() {
  modeError.value = '';
  try {
    const result = await api<{mode: 'password' | 'user-center'}>('/auth/mode');
    mode.value = result.mode;
  } catch (reason) {
    modeError.value = errorMessage(reason);
  }
}
onMounted(loadMode);
function startUserCenterLogin() {
  window.location.assign(apiRoot() + '/auth/oidc/start/user-center');
}
async function submit() {
  if (busy.value) return;
  busy.value = true;
  error.value = '';
  try {
    await login(username.value, password.value);
    password.value = '';
    const destination = route.query.redirect;
    if (typeof destination === 'string' && /^\/(?!\/)/.test(destination) && !destination.includes('\\')) {
      const resolved = router.resolve(destination);
      if (resolved.path !== '/login' && resolved.matched.length && !resolved.meta.public) {
        await router.replace(resolved.fullPath);
        return;
      }
    }
    await router.replace('/market');
  } catch (reason) {
    error.value = errorMessage(reason);
    password.value = '';
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <main class="login-page">
    <div class="login-context">
      <span class="brand-mark" aria-hidden="true"><Icon name="brand" /></span>
      <div>
        <h1>AI 能力中台</h1>
        <p>查找和试用集团能力，管理应用授权与调用</p>
      </div>
    </div>
    <div class="login-entry">
      <div class="login-form">
        <h2 id="login-title">登录工作空间</h2>
        <form v-if="mode === 'password'" aria-labelledby="login-title" @submit.prevent="submit">
          <label class="field">账号<input v-model="username" autocomplete="username" required maxlength="100"></label>
          <label class="field">密码<input v-model="password" type="password" autocomplete="current-password" required maxlength="128"></label>
          <p v-if="error" class="error" role="alert">{{ error }}</p>
          <button type="submit" class="primary" :disabled="busy">{{ busy ? '正在登录…' : '登录' }}</button>
        </form>
        <template v-else-if="mode === 'user-center'">
          <p v-if="oidcError" class="error" role="alert">{{ oidcError }}</p>
          <button type="button" class="primary" @click="startUserCenterLogin">使用用户中心登录</button>
        </template>
        <template v-else-if="modeError">
          <p class="error" role="alert">{{ modeError }}</p>
          <button type="button" class="primary" @click="loadMode">重试</button>
        </template>
        <p v-else role="status">正在读取登录方式…</p>
      </div>
    </div>
  </main>
</template>
