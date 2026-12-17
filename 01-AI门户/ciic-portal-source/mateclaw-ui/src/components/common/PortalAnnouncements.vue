<template>
  <button class="announcement-trigger" @click="openList" aria-label="打开公告栏">
    <svg aria-hidden="true" width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M4 10v5h4l10 5V5L8 10H4Z"/><path d="m8 15 2 6M21 9v7"/></svg> 公告栏 <span v-if="unseenCount" class="new-dot" aria-label="有新公告"></span>
  </button>

  <el-dialog v-model="visible" title="公告通知" width="min(960px, 94vw)" append-to-body destroy-on-close body-class="portal-announcement-dialog-body"
    :close-on-click-modal="false" @closed="onClosed">
    <div class="announcement-toolbar">
      <el-button @click="showList" :disabled="busy">全部公告</el-button>
      <el-button v-if="workspace.isGlobalAdmin" @click="openAdmin" :disabled="busy">公告管理</el-button>
      <span v-if="automatic" class="hint">新公告 · 本次展示后不再自动弹出</span>
    </div>
    <el-alert v-if="error" :title="error" type="error" :closable="false" class="announcement-error" />

    <section v-if="mode === 'detail' && selected" class="announcement-detail">
      <h2>{{ selected.title }}</h2>
      <p class="hint">{{ date(selected.publishedAt ?? selected.createdAt) }}</p>
      <div class="announcement-body">{{ selected.content }}</div>
      <section v-if="selected.images?.length" class="announcement-images" aria-label="公告图片">
        <ProtectedMediaImage v-for="(key, index) in selected.images" :key="key"
          :path="announcementApi.imagePath(selected.id, index)" :alt="`公告图片 ${index + 1}`" />
      </section>
    </section>

    <section v-else-if="mode === 'list' || mode === 'admin'">
      <div v-if="mode === 'admin'" class="announcement-toolbar">
        <el-button type="primary" @click="newDraft">新建公告</el-button>
        <span class="hint">已发布内容固定；需要更正时撤回并新建，用户会收到新的通知。</span>
      </div>
      <p v-if="!items.length && !busy" class="empty">暂无公告</p>
      <div v-for="item in items" :key="item.id" class="announcement-row">
        <button class="announcement-title" :disabled="item.status === 'WITHDRAWN'" @click="read(item)">{{ item.title }}<small>{{ date(item.publishedAt ?? item.createdAt) }}</small></button>
        <template v-if="mode === 'admin'">
          <el-tag size="small">{{ statusLabel(item.status) }}</el-tag>
          <el-button v-if="item.status === 'DRAFT'" size="small" @click="editDraft(item)">编辑</el-button>
          <el-button v-if="item.status === 'DRAFT'" size="small" type="primary" :disabled="busy" @click="publish(item)">发布</el-button>
          <el-button v-if="item.status === 'PUBLISHED'" size="small" type="danger" :disabled="busy" @click="withdraw(item)">撤回</el-button>
        </template>
        <el-tag v-else-if="!item.autoShown" size="small" type="success">新公告</el-tag>
      </div>
      <div class="announcement-toolbar">
        <el-button :disabled="busy || page === 0" @click="loadPage(page - 1)">上一页</el-button>
        <span>第 {{ page + 1 }} 页</span>
        <el-button :disabled="busy || items.length < 50" @click="loadPage(page + 1)">下一页</el-button>
      </div>
    </section>

    <el-form v-else-if="mode === 'edit'" label-position="top" @submit.prevent="save">
      <el-form-item label="公告标题"><el-input v-model="draft.title" maxlength="160" show-word-limit /></el-form-item>
      <el-form-item label="正文"><el-input v-model="draft.content" type="textarea" :rows="9" maxlength="30000" show-word-limit /></el-form-item>
      <el-form-item label="公告图片">
        <input class="portal-media-file-picker" type="file" multiple accept="image/jpeg,image/png,image/webp,image/gif" aria-label="添加公告图片" :disabled="busy" @change="addImages" />
      </el-form-item>
      <p class="hint">支持 JPG、PNG、WebP、GIF，最多 8 张，每张不超过 8 MB。培训视频请到「使用说明 → 平台视频学习」管理。</p>
      <div v-if="draftId && draft.images.length" class="announcement-images draft-images">
        <div v-for="key in draft.images" :key="key">
          <ProtectedMediaImage :path="announcementApi.imagePath(draftId, originalImages.indexOf(key), true)" alt="已上传图片" />
          <el-button link type="danger" :disabled="busy" @click="draft.images = draft.images.filter(image => image !== key)">移除图片</el-button>
        </div>
      </div>
      <div v-for="(file, index) in newImages" :key="index" class="announcement-row">
        <span>{{ file.name }}</span>
        <el-button link type="danger" :disabled="busy" @click="newImages.splice(index, 1)">移除</el-button>
      </div>
      <div class="announcement-toolbar">
        <el-button type="primary" native-type="submit" :loading="busy">保存草稿</el-button>
        <el-button @click="openAdmin" :disabled="busy">取消</el-button>
      </div>
    </el-form>
    <template #footer><el-button @click="visible = false">关闭</el-button></template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { announcementApi, type Announcement, type AnnouncementInput } from '@/api/announcements'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import ProtectedMediaImage from './ProtectedMediaImage.vue'

const workspace = useWorkspaceStore()
const visible = ref(false)
const automatic = ref(false)
const mode = ref<'list' | 'detail' | 'admin' | 'edit'>('list')
const items = ref<Announcement[]>([])
const latest = ref<Announcement[]>([])
const selected = ref<Announcement | null>(null)
const busy = ref(false)
const error = ref('')
const page = ref(0)
const draftId = ref<string | null>(null)
const draft = ref<AnnouncementInput>({ title: '', content: '', images: [] })
const originalImages = ref<string[]>([])
const newImages = ref<File[]>([])
const unseenCount = computed(() => latest.value.filter(a => !a.autoShown).length)
let pollTimer: ReturnType<typeof setInterval> | undefined
let disposed = false
let checking = false
function date(value: Announcement['publishedAt']) {
  const milliseconds = typeof value === 'string' && /^-?\d+$/.test(value.trim())
    ? Number(value)
    : typeof value === 'number' ? value : NaN
  const timestamp = new Date(milliseconds)
  return Number.isNaN(timestamp.getTime()) ? '—' : timestamp.toLocaleString('zh-CN')
}
const statusLabel = (status: string) => ({ DRAFT: '草稿', PUBLISHED: '已发布', WITHDRAWN: '已撤回' }[status] || status)
const message = (e: unknown) => e instanceof Error ? e.message : '操作失败，请稍后重试'
const pageHidden = () => document.visibilityState === 'hidden'

function display(item: Announcement, auto = false) {
  selected.value = item
  automatic.value = auto
  mode.value = 'detail'
  visible.value = true
}
async function checkNew() {
  if (checking || disposed || pageHidden() || !localStorage.getItem('token')
      || localStorage.getItem('mustChangePassword') === 'true') return
  checking = true
  try {
    latest.value = (await announcementApi.pending()).data
    if (visible.value || disposed) return
    // Sequential claims let the database resolve races between tabs/devices.
    for (const item of latest.value.filter(a => !a.autoShown)) {
      if (visible.value || disposed || pageHidden()) break
      const claimed = (await announcementApi.claim(item.id)).data
      item.autoShown = true
      if (claimed && !disposed) { display(claimed, true); break }
    }
  } catch { /* Keep the rest of the portal usable if the announcement API is unavailable. */ }
  finally { checking = false }
}
async function loadPage(target = 0) {
  busy.value = true
  error.value = ''
  try { items.value = (await announcementApi.list(mode.value === 'admin', target)).data; page.value = target }
  catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
async function showList() {
  automatic.value = false
  selected.value = null
  mode.value = 'list'
  await loadPage()
}
async function openList() { visible.value = true; await showList() }
async function openAdmin() { selected.value = null; automatic.value = false; mode.value = 'admin'; await loadPage() }
async function read(item: Announcement) {
  error.value = ''
  try {
    if (item.status !== 'PUBLISHED') { editDraft(item); return }
    // Manual browsing also consumes this user's automatic display; the item stays browsable.
    const claimed = (await announcementApi.claim(item.id)).data
    display(claimed || (await announcementApi.detail(item.id)).data)
    item.autoShown = true
  } catch (e) { error.value = message(e) }
}
function addImages(event: Event) {
  const input = event.target as HTMLInputElement
  const selectedFiles = Array.from(input.files ?? [])
  input.value = ''
  error.value = ''
  if (draft.value.images.length + newImages.value.length + selectedFiles.length > 8) {
    error.value = '每条公告最多添加 8 张图片'
    return
  }
  if (selectedFiles.some(file => file.size > 8 * 1024 * 1024 || !/^image\/(jpeg|png|webp|gif)$/.test(file.type))) {
    error.value = '请选择不超过 8 MB 的 JPG、PNG、WebP 或 GIF 图片'
    return
  }
  newImages.value.push(...selectedFiles)
}
function newDraft() {
  error.value = ''
  draftId.value = null
  draft.value = { title: '', content: '', images: [] }
  originalImages.value = []
  newImages.value = []
  mode.value = 'edit'
}
function editDraft(item: Announcement) {
  if (item.status !== 'DRAFT' || !workspace.isGlobalAdmin) return
  draftId.value = item.id
  originalImages.value = [...(item.images ?? [])]
  newImages.value = []
  draft.value = { title: item.title, content: item.content, images: [...originalImages.value] }
  mode.value = 'edit'
}
async function save() {
  if (busy.value) return
  if (!draft.value.title.trim() || !draft.value.content.trim()) { error.value = '请填写标题和正文'; return }
  busy.value = true
  error.value = ''
  try {
    if (draftId.value) await announcementApi.edit(draftId.value, draft.value, newImages.value)
    else await announcementApi.create(draft.value, newImages.value)
    await openAdmin()
  } catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
async function publish(item: Announcement) {
  busy.value = true
  error.value = ''
  try { await announcementApi.publish(item.id); await loadPage(page.value) }
  catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
async function withdraw(item: Announcement) {
  busy.value = true
  error.value = ''
  try { await announcementApi.withdraw(item.id); await loadPage(page.value) }
  catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
function onClosed() { selected.value = null; void checkNew() }
function onVisibility() { if (document.visibilityState === 'visible') void checkNew() }
onMounted(() => {
  void checkNew()
  pollTimer = setInterval(() => { void checkNew() }, 60000)
  document.addEventListener('visibilitychange', onVisibility)
})
onBeforeUnmount(() => {
  disposed = true
  clearInterval(pollTimer)
  document.removeEventListener('visibilitychange', onVisibility)
})
</script>

<style scoped>
.announcement-trigger { display: inline-flex; align-items: center; gap: 6px; border: 0; background: transparent; color: var(--mc-text-secondary); font: inherit; font-size: 14px; font-weight: 600; white-space: nowrap; cursor: pointer; min-height: 36px; }
.announcement-trigger:hover { color: var(--mc-primary); }
.new-dot { width: 7px; height: 7px; border-radius: 50%; background: #e5484d; }
.announcement-toolbar { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; margin-bottom: 16px; }
.announcement-error { margin-bottom: 16px; }
.announcement-detail h2 { margin: 8px 0; overflow-wrap: anywhere; font-size: 22px; font-weight: 650; line-height: 1.4; color: var(--mc-text-primary); }
:global(.portal-announcement-dialog-body) { max-height: 65vh; overflow-y: auto; }
.announcement-body { white-space: pre-wrap; overflow-wrap: anywhere; font-size: 15px; line-height: 1.9; }
.hint { color: var(--mc-text-secondary); font-size: 13px; }
.announcement-images { display: grid; gap: 12px; grid-template-columns: repeat(auto-fit, minmax(min(260px, 100%), 1fr)); margin: 16px 0; }
.announcement-images :deep(img) { display: block; width: 100%; max-height: 56vh; object-fit: contain; border: 1px solid var(--mc-border-color, #ddd); border-radius: 8px; }
.draft-images { grid-template-columns: repeat(auto-fit, minmax(100px, 150px)); }
.draft-images :deep(img) { height: 86px; }
.announcement-row { display: flex; gap: 8px; align-items: center; padding: 14px 0; border-bottom: 1px solid var(--mc-border-color, #ddd); flex-wrap: wrap; }
.announcement-title { flex: 1; text-align: left; background: transparent; border: 0; color: var(--mc-text-primary); cursor: pointer; min-width: 160px; font-size: 15px; overflow-wrap: anywhere; }
.announcement-title small { display: block; margin-top: 6px; color: var(--mc-text-secondary); }
.empty { padding: 28px; text-align: center; color: var(--mc-text-secondary); }
</style>
