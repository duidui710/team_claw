<template>
  <section class="portal-links-settings">
    <header class="links-heading"><div><h2>门户快捷链接</h2><p>配置页面右上角的跳转入口，保存后对全门户生效。左下角 AI 创新平台入口保持独立。</p></div></header>
    <p v-if="error" class="links-error" role="alert">{{ error }} <button v-if="!loaded" @click="load">重试</button></p>
    <p v-if="loading">正在加载配置…</p>
    <fieldset :disabled="loading || saving || !loaded">
      <article v-for="(link, index) in links" :key="link.id" class="link-card">
        <header class="link-heading"><strong><PortalLinkIcon :icon="link.icon" />{{ link.name || '新链接' }}</strong>
          <div class="link-actions">
            <button type="button" :disabled="index === 0" @click="move(index, -1)" aria-label="上移">↑</button>
            <button type="button" :disabled="index === links.length - 1" @click="move(index, 1)" aria-label="下移">↓</button>
            <button type="button" @click="links.splice(index, 1)">删除</button>
          </div>
        </header>
        <div class="link-fields">
          <label>显示名称<input v-model="link.name" maxlength="40" placeholder="例如：AI 创新平台" /></label>
          <label>图标<select v-model="link.icon"><option v-for="option in portalIconOptions" :key="option.value" :value="option.value">{{ option.label }}</option></select></label>
          <label class="wide">悬浮提示<input v-model="link.tooltip" maxlength="200" placeholder="鼠标悬浮时显示的内容，可留空" /></label>
          <label class="wide">跳转地址<input v-model="link.url" maxlength="2048" placeholder="https://example.com 或 /help" /></label>
        </div>
        <div class="link-options">
          <label><input v-model="link.enabled" type="checkbox" />显示此入口</label>
          <label><input v-model="link.newTab" type="checkbox" />新标签页打开</label>
          <label><input v-model="link.adminOnly" type="checkbox" />仅管理员可见</label>
        </div>
      </article>
      <p v-if="!links.length && loaded">暂无快捷链接，点击下方按钮添加。</p>
      <footer class="links-footer">
        <button type="button" :disabled="links.length >= 24" @click="add">＋ 添加链接</button>
        <button type="button" class="save-links" @click="save">{{ saving ? '保存中…' : '保存配置' }}</button>
      </footer>
    </fieldset>
    <p v-if="saved" class="saved-hint" role="status">配置已保存，右上角入口已更新。</p>
  </section>
</template>
<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { usePortalLinksStore } from '@/stores/usePortalLinksStore'
import { portalIconOptions, validatePortalLinks, type PortalLink } from '@/utils/portalLinks'
import PortalLinkIcon from '@/components/common/PortalLinkIcon.vue'
const store = usePortalLinksStore()
const links = ref<PortalLink[]>([])
const loading = ref(false)
const saving = ref(false)
const loaded = ref(false)
const saved = ref(false)
const error = ref('')
async function load() {
  loading.value = true; error.value = ''
  try { links.value = (await store.load()).map(link => ({ ...link })); loaded.value = true }
  catch { error.value = '快捷链接加载失败，请重试；未读取成功前不能保存。' }
  finally { loading.value = false }
}
function add() {
  if (links.value.length >= 24) return
  const id = globalThis.crypto?.randomUUID?.() || `link-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
  links.value.push({ id, name: '', icon: 'link', tooltip: '', url: '', newTab: true, adminOnly: false, enabled: true })
  saved.value = false
}
function move(index: number, offset: number) {
  const target = index + offset
  if (target < 0 || target >= links.value.length) return
  const item = links.value.splice(index, 1)[0]!
  links.value.splice(target, 0, item)
}
async function save() {
  if (!loaded.value || saving.value) return
  error.value = validatePortalLinks(links.value); saved.value = false
  if (error.value) return
  saving.value = true
  try {
    const value = links.value.map(link => ({ ...link, name: link.name.trim(), tooltip: link.tooltip.trim(), url: link.url.trim() }))
    links.value = (await store.save(value)).map(link => ({ ...link }))
    saved.value = true
  } catch (e) { error.value = e instanceof Error ? e.message : '保存失败，请重试' }
  finally { saving.value = false }
}
onMounted(load)
</script>
<style scoped>
.portal-links-settings { max-width: 1000px; }
.links-heading h2 { margin: 0 0 8px; font-size: 21px; }
.links-heading p { color: var(--mc-text-secondary); font-size: 13px; line-height: 1.6; }
fieldset { border: 0; margin: 20px 0 0; padding: 0; min-width: 0; }
.link-card { padding: 18px; margin-bottom: 16px; border: 1px solid var(--mc-border); border-radius: 12px; background: var(--mc-bg-elevated); }
.link-heading, .link-heading strong, .link-actions, .links-footer { display: flex; align-items: center; gap: 10px; }
.link-heading { justify-content: space-between; flex-wrap: wrap; }
.link-heading strong { min-width: 0; overflow-wrap: anywhere; }
.link-heading svg { width: 18px; height: 18px; flex-shrink: 0; }
.link-fields { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; margin-top: 18px; }
.link-fields label { display: grid; gap: 6px; min-width: 0; font-size: 13px; }
.wide { grid-column: 1 / -1; }
.link-fields input, .link-fields select { box-sizing: border-box; width: 100%; min-width: 0; border: 1px solid var(--mc-border); border-radius: 7px; padding: 9px 10px; background: var(--mc-bg-base); color: var(--mc-text-primary); font: inherit; }
.link-options { display: flex; flex-wrap: wrap; gap: 16px; margin-top: 16px; font-size: 12px; }
.link-options label { display: flex; align-items: center; gap: 5px; }
button { border: 1px solid var(--mc-border); border-radius: 7px; padding: 7px 11px; background: var(--mc-bg-elevated); color: var(--mc-text-primary); cursor: pointer; }
button:disabled { cursor: not-allowed; opacity: .45; }
.links-footer { justify-content: space-between; }
.save-links { background: var(--mc-primary); color: white; border-color: var(--mc-primary); }
.links-error { color: var(--mc-danger, #b42318); font-size: 13px; }
.saved-hint { color: var(--mc-text-secondary); font-size: 13px; }
@media (max-width: 640px) { .link-fields { grid-template-columns: 1fr; } .link-card { padding: 12px; } }
</style>
