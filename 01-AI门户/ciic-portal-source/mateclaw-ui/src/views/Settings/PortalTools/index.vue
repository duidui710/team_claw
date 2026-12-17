<template>
  <section class="portal-tools-settings">
    <header class="page-heading">
      <h2>首页快捷工具</h2>
      <p>选择新对话页底部显示的工具。首次使用默认显示目录前 4 个，最多可选 8 个。</p>
    </header>

    <p v-if="error" class="error" role="alert">{{ error }} <button v-if="!loaded" type="button" @click="load">重试</button></p>
    <p v-if="loading">正在加载工具配置…</p>

    <template v-if="loaded">
      <section class="settings-section">
        <div class="section-heading">
          <div><h3>我的首页展示</h3><p>仅影响你的账号；可调整卡片顺序，不会修改工具内容。</p></div>
          <span>{{ selection.length }} / 8</span>
        </div>
        <div v-if="catalog.length" class="choice-list">
          <label v-for="tool in catalog" :key="tool.id" class="choice-row">
            <input type="checkbox" :checked="selection.includes(tool.id)" :disabled="savingSelection || (!selection.includes(tool.id) && selection.length >= 8)" @change="toggle(tool.id)" />
            <span class="choice-copy"><strong>{{ tool.name }}</strong><small>{{ tool.url ? '网页链接 · ' : '' }}{{ tool.description }}</small></span>
            <span class="choice-position" v-if="selection.includes(tool.id)">
              <button type="button" :disabled="selection.indexOf(tool.id) === 0" :aria-label="`将${tool.name}上移`" @click.prevent="moveSelection(tool.id, -1)">↑</button>
              <button type="button" :disabled="selection.indexOf(tool.id) === selection.length - 1" :aria-label="`将${tool.name}下移`" @click.prevent="moveSelection(tool.id, 1)">↓</button>
            </span>
          </label>
        </div>
        <p v-else class="empty">暂无可选工具，请联系管理员添加。</p>
        <button class="primary-action" type="button" :disabled="savingSelection || !selectionChanged" @click="saveSelection">
          {{ savingSelection ? '保存中…' : '保存我的展示' }}
        </button>
        <span v-if="selectionSaved" class="success" role="status">已保存，下次进入新对话页也会保留。</span>
      </section>

      <section v-if="isGlobalAdmin" class="settings-section">
        <div class="section-heading"><div><h3>工具目录管理</h3><p>仅全局管理员可增删改。保存后，所有用户的“全部工具”目录都会更新。</p></div><span>{{ draft.length }} / 50</span></div>
        <article v-for="(tool, index) in draft" :key="tool.id" class="editor-card">
          <header><strong>{{ tool.name || '新工具' }}</strong><div class="editor-actions">
            <button type="button" :disabled="index === 0" @click="moveTool(index, -1)">上移</button>
            <button type="button" :disabled="index === draft.length - 1" @click="moveTool(index, 1)">下移</button>
            <button type="button" class="danger" @click="draft.splice(index, 1)">删除</button>
          </div></header>
          <div class="editor-fields">
            <label>名称<input v-model="tool.name" maxlength="40" placeholder="例如：合同审查助手" /></label>
            <label>分类<select v-model="tool.category"><option value="business">业务类</option><option value="office">办公助手类</option></select></label>
            <label class="wide">说明<input v-model="tool.description" maxlength="160" placeholder="在卡片上显示的简短说明" /></label>
            <label class="wide">点击动作<select v-model="tool.action"><option value="prompt">填入聊天提示词</option><option value="link">打开网页链接</option></select></label>
            <label v-if="tool.action === 'link'" class="wide">网页地址
              <input v-model="tool.url" type="url" maxlength="2048" placeholder="https://example.com/" />
              <small>支持 HTTP 和 HTTPS，点击卡片后在新标签页打开。</small>
            </label>
            <label v-else class="wide">点击后填入聊天框的提示词<textarea v-model="tool.prompt" maxlength="2000" rows="3" placeholder="例如：请帮我审查以下合同…" /></label>
          </div>
        </article>
        <div class="catalog-actions">
          <button type="button" :disabled="draft.length >= 50" @click="addTool">＋ 添加工具</button>
          <button class="primary-action" type="button" :disabled="savingCatalog" @click="saveCatalog">{{ savingCatalog ? '保存中…' : '保存工具目录' }}</button>
        </div>
        <span v-if="catalogSaved" class="success" role="status">工具目录已保存。</span>
      </section>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { usePortalToolsStore, type PortalTool } from '@/stores/usePortalToolsStore'
import { portalToolUrl } from '@/utils/portalToolLink'

type ToolDraft = Omit<PortalTool, 'url'> & { url: string; action: 'prompt' | 'link' }
function toDraft(tool: PortalTool): ToolDraft {
  return { ...tool, url: tool.url || '', action: tool.url ? 'link' : 'prompt' }
}

const store = usePortalToolsStore()
const workspaceStore = useWorkspaceStore()
const isGlobalAdmin = computed(() => workspaceStore.isGlobalAdmin)
const catalog = computed(() => store.tools)
const selection = ref<string[]>([])
const draft = ref<ToolDraft[]>([])
const loaded = ref(false)
const loading = ref(false)
const savingSelection = ref(false)
const savingCatalog = ref(false)
const selectionSaved = ref(false)
const catalogSaved = ref(false)
const error = ref('')
const selectionChanged = computed(() => JSON.stringify(selection.value) !== JSON.stringify(store.selectedIds))

async function load() {
  loading.value = true
  loaded.value = false
  error.value = ''
  try {
    await store.load()
    selection.value = [...store.selectedIds]
    draft.value = store.tools.map(toDraft)
    loaded.value = true
  } catch (e) {
    error.value = e instanceof Error ? e.message : '工具配置加载失败'
  } finally { loading.value = false }
}

function toggle(id: string) {
  selectionSaved.value = false
  if (selection.value.includes(id)) selection.value = selection.value.filter(item => item !== id)
  else if (selection.value.length < 8) selection.value = [...selection.value, id]
}

function moveSelection(id: string, offset: number) {
  const index = selection.value.indexOf(id)
  const target = index + offset
  if (index < 0 || target < 0 || target >= selection.value.length) return
  const next = [...selection.value]
  ;[next[index], next[target]] = [next[target]!, next[index]!]
  selection.value = next
  selectionSaved.value = false
}

async function saveSelection() {
  savingSelection.value = true
  error.value = ''
  try { selection.value = [...await store.saveSelection(selection.value)]; selectionSaved.value = true }
  catch (e) { error.value = e instanceof Error ? e.message : '保存失败' }
  finally { savingSelection.value = false }
}

function addTool() {
  if (draft.value.length >= 50) return
  const id = globalThis.crypto?.randomUUID?.() || `tool-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
  draft.value.push({ id, name: '', description: '', category: 'office', prompt: '', url: '', action: 'prompt' })
  catalogSaved.value = false
}

function moveTool(index: number, offset: number) {
  const target = index + offset
  if (target < 0 || target >= draft.value.length) return
  const item = draft.value.splice(index, 1)[0]!
  draft.value.splice(target, 0, item)
  catalogSaved.value = false
}

async function saveCatalog() {
  if (!isGlobalAdmin.value) return
  const clean: PortalTool[] = []
  catalogSaved.value = false
  for (const { action, id, name, description, category, prompt, url } of draft.value) {
    if (!name.trim()) { error.value = '每个工具都需要名称'; return }
    const link = action === 'link' ? portalToolUrl(url) : null
    if (action === 'link' && !link) { error.value = '请填写有效的 HTTP 或 HTTPS 网页地址'; return }
    if (action === 'prompt' && !prompt.trim()) { error.value = '请填写聊天提示词'; return }
    clean.push({ id, name: name.trim(), description: description.trim(), category, prompt: action === 'prompt' ? prompt.trim() : '', url: link })
  }
  savingCatalog.value = true
  error.value = ''
  try {
    await store.saveTools(clean)
    draft.value = store.tools.map(toDraft)
    selection.value = [...store.selectedIds]
    catalogSaved.value = true
  } catch (e) { error.value = e instanceof Error ? e.message : '保存失败' }
  finally { savingCatalog.value = false }
}

onMounted(load)
</script>

<style scoped>
.portal-tools-settings { max-width: 980px; }
.page-heading h2 { margin: 0 0 7px; font-size: 22px; }
.page-heading p, .section-heading p { margin: 0; color: var(--mc-text-secondary); font-size: 13px; line-height: 1.6; }
.settings-section { margin-top: 26px; padding: 20px; border: 1px solid var(--mc-border); border-radius: 14px; background: var(--mc-bg-elevated); }
.section-heading, .editor-card header, .catalog-actions { display: flex; justify-content: space-between; align-items: center; gap: 12px; }
.section-heading { margin-bottom: 18px; }
.section-heading h3 { margin: 0 0 5px; font-size: 17px; }
.section-heading > span { color: var(--mc-text-secondary); white-space: nowrap; }
.choice-list { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-bottom: 17px; }
.choice-row { display: flex; align-items: center; gap: 10px; min-width: 0; padding: 12px; border: 1px solid var(--mc-border); border-radius: 9px; cursor: pointer; }
.choice-row:has(input:checked) { border-color: var(--mc-primary); background: color-mix(in srgb, var(--mc-primary) 5%, transparent); }
.choice-copy { display: grid; gap: 3px; min-width: 0; flex: 1; }
.choice-copy strong, .choice-copy small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.choice-copy small { color: var(--mc-text-secondary); }
.choice-position, .editor-actions { display: flex; gap: 5px; }
.editor-card { margin-bottom: 12px; padding: 15px; border: 1px solid var(--mc-border); border-radius: 10px; }
.editor-card header { flex-wrap: wrap; }
.editor-fields { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin-top: 14px; }
.editor-fields label { display: grid; gap: 6px; font-size: 13px; }
.editor-fields .wide { grid-column: 1 / -1; }
.editor-fields input, .editor-fields select, .editor-fields textarea { box-sizing: border-box; width: 100%; min-width: 0; padding: 9px 10px; border: 1px solid var(--mc-border); border-radius: 7px; background: var(--mc-bg-base); color: var(--mc-text-primary); font: inherit; }
.catalog-actions { margin-top: 16px; }
button { padding: 7px 11px; border: 1px solid var(--mc-border); border-radius: 7px; background: var(--mc-bg-elevated); color: var(--mc-text-primary); cursor: pointer; }
button:disabled { opacity: .5; cursor: not-allowed; }
.primary-action { background: var(--mc-primary); border-color: var(--mc-primary); color: #fff; }
.danger, .error { color: var(--mc-danger, #b42318); }
.error { margin-top: 16px; }
.success { margin-left: 12px; color: #168351; font-size: 13px; }
.empty { color: var(--mc-text-secondary); }
@media (max-width: 700px) { .choice-list, .editor-fields { grid-template-columns: 1fr; } .settings-section { padding: 13px; } }
</style>
