<template>
  <aside class="canvas-panel" :class="{ 'is-streaming': streaming }">
    <header class="canvas-header">
      <div class="canvas-heading">
        <span class="canvas-mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
            <path d="M5 3.8h10.2L19 7.6v12.6H5z" />
            <path d="M15 3.8v4h4M8.5 12h7M8.5 15.5h5" />
          </svg>
        </span>
        <div>
          <strong>Canvas</strong>
          <span>{{ statusText }}</span>
        </div>
      </div>
      <button class="canvas-icon-btn" type="button" title="关闭 Canvas" @click="$emit('close')">×</button>
    </header>

    <div class="canvas-title-row">
      <input
        :value="title"
        class="canvas-title"
        maxlength="120"
        aria-label="文档标题"
        placeholder="未命名文档"
        @input="$emit('update:title', ($event.target as HTMLInputElement).value)"
      />
      <div class="canvas-actions">
        <button type="button" @click="copyDocument">复制</button>
        <details ref="exportMenu" class="canvas-export-menu">
          <summary :class="{ disabled: exportingFormat !== null }">
            {{ exportingFormat ? '导出中…' : '导出' }}
          </summary>
          <div class="canvas-export-options">
            <button type="button" @click="downloadDocument('docx')">Word 文档 (.docx)</button>
            <button type="button" @click="downloadDocument('pdf')">PDF 文档 (.pdf)</button>
            <button type="button" @click="downloadDocument('md')">Markdown (.md)</button>
          </div>
        </details>
        <button type="button" class="danger" @click="clearDocument">清空</button>
      </div>
    </div>

    <div v-if="editor" class="canvas-toolbar" role="toolbar" aria-label="文本格式">
      <button :class="{ active: editor.isActive('bold') }" title="粗体" @click="editor.chain().focus().toggleBold().run()"><b>B</b></button>
      <button :class="{ active: editor.isActive('italic') }" title="斜体" @click="editor.chain().focus().toggleItalic().run()"><i>I</i></button>
      <span class="divider"></span>
      <button :class="{ active: editor.isActive('heading', { level: 1 }) }" title="一级标题" @click="editor.chain().focus().toggleHeading({ level: 1 }).run()">H1</button>
      <button :class="{ active: editor.isActive('heading', { level: 2 }) }" title="二级标题" @click="editor.chain().focus().toggleHeading({ level: 2 }).run()">H2</button>
      <button :class="{ active: editor.isActive('bulletList') }" title="项目列表" @click="editor.chain().focus().toggleBulletList().run()">• 列表</button>
      <button :class="{ active: editor.isActive('orderedList') }" title="编号列表" @click="editor.chain().focus().toggleOrderedList().run()">1. 列表</button>
      <button :class="{ active: editor.isActive('blockquote') }" title="引用" @click="editor.chain().focus().toggleBlockquote().run()">“”</button>
      <span class="divider"></span>
      <button title="撤销" :disabled="!editor.can().undo()" @click="editor.chain().focus().undo().run()">↶</button>
      <button title="重做" :disabled="!editor.can().redo()" @click="editor.chain().focus().redo().run()">↷</button>
    </div>

    <div class="canvas-paper">
      <EditorContent :editor="editor" />
      <div v-if="!hasContent" class="canvas-empty">
        <strong>在聊天框中描述你想生成的内容</strong>
        <span>AI 的下一条回复会写入这里，你也可以直接开始编辑。</span>
      </div>
    </div>

    <footer class="canvas-footer">
      <span>{{ wordCount }} 字</span>
      <span v-if="streaming && syncAi" class="canvas-live"><i></i> {{ revisionMode ? 'AI 正在修改文档' : 'AI 正在写入' }}</span>
      <span v-else-if="streaming && !syncAi">已保护你的手动修改</span>
      <span v-else>已自动保存到当前设备</span>
    </footer>
  </aside>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { EditorContent, useEditor } from '@tiptap/vue-3'
import StarterKit from '@tiptap/starter-kit'
import { marked } from 'marked'
import DOMPurify from 'dompurify'
import { htmlToMarkdown } from '@/utils/canvasDocument'
import { appPath } from '@/utils/publicPath'
import { getSessionWorkspaceId } from '@/utils/workspaceSession'
import { authenticatedFetch } from '@/utils/auth'
import { mcToast } from '@/composables/useMcToast'

const props = defineProps<{
  modelValue: string
  title: string
  aiMarkdown?: string
  streaming?: boolean
  syncAi?: boolean
  revisionMode?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', value: string): void
  (e: 'update:title', value: string): void
  (e: 'user-edit'): void
  (e: 'close'): void
}>()

let applyingExternal = false
let aiUpdateTimer: ReturnType<typeof setTimeout> | null = null
const exportMenu = ref<HTMLDetailsElement | null>(null)
const exportingFormat = ref<'docx' | 'pdf' | null>(null)

const editor = useEditor({
  content: props.modelValue || '<p></p>',
  extensions: [StarterKit],
  editorProps: {
    attributes: {
      class: 'canvas-prose',
      spellcheck: 'true',
    },
  },
  onUpdate: ({ editor: current }) => {
    if (applyingExternal) return
    emit('update:modelValue', current.getHTML())
    emit('user-edit')
  },
})

const plainText = computed(() => editor.value?.getText().trim() || '')
const hasContent = computed(() => plainText.value.length > 0)
const wordCount = computed(() => Array.from(plainText.value.replace(/\s+/g, '')).length)
const statusText = computed(() => {
  if (props.streaming && props.syncAi) return props.revisionMode ? 'AI 正在修改文档' : 'AI 正在生成文档'
  if (props.streaming) return '手动编辑优先'
  return '可编辑文档'
})

function applyHtml(html: string) {
  if (!editor.value || editor.value.getHTML() === html) return
  applyingExternal = true
  editor.value.commands.setContent(html || '<p></p>', { emitUpdate: false })
  applyingExternal = false
}

watch(() => props.modelValue, value => {
  if (!props.syncAi) applyHtml(value)
})

watch(
  () => [props.aiMarkdown, props.syncAi] as const,
  ([markdown, enabled]) => {
    if (!enabled || !markdown) return
    if (aiUpdateTimer) clearTimeout(aiUpdateTimer)
    aiUpdateTimer = setTimeout(() => {
      const html = DOMPurify.sanitize(marked.parse(markdown) as string)
      applyHtml(html)
      emit('update:modelValue', editor.value?.getHTML() || html)
    }, props.streaming ? 90 : 0)
  },
  { immediate: true },
)

async function copyDocument() {
  await navigator.clipboard.writeText(htmlToMarkdown(editor.value?.getHTML() || ''))
}

function safeDownloadName(extension: string) {
  const base = (props.title || 'Canvas 文档').replace(/[\\/:*?"<>|]/g, '-').trim() || 'Canvas 文档'
  return `${base}.${extension}`
}

function saveBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  anchor.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 0)
}

async function downloadDocument(format: 'docx' | 'pdf' | 'md') {
  const markdown = htmlToMarkdown(editor.value?.getHTML() || '')
  exportMenu.value?.removeAttribute('open')
  if (!markdown) {
    mcToast.warning('文档为空，暂无法导出')
    return
  }
  if (format === 'md') {
    saveBlob(new Blob([markdown], { type: 'text/markdown;charset=utf-8' }), safeDownloadName('md'))
    mcToast.success('Markdown 已导出')
    return
  }
  exportingFormat.value = format
  try {
    const headers: Record<string, string> = { 'Content-Type': 'application/json' }
    const workspaceId = getSessionWorkspaceId()
    const locale = localStorage.getItem('mateclaw_locale')
    if (workspaceId) headers['X-Workspace-Id'] = workspaceId
    if (locale) headers['Accept-Language'] = locale

    const response = await authenticatedFetch(appPath('/api/v1/chat/canvas/export'), {
      method: 'POST',
      headers,
      body: JSON.stringify({ title: props.title, markdown, format }),
    })
    if (!response.ok) throw new Error(`Export failed: ${response.status}`)
    saveBlob(await response.blob(), safeDownloadName(format))
    mcToast.success(format === 'pdf' ? 'PDF 已导出' : 'Word 已导出')
  } catch (error: any) {
    console.error('[Canvas] Export failed:', error)
    mcToast.error(format === 'pdf' ? 'PDF 导出失败' : 'Word 导出失败')
  } finally {
    exportingFormat.value = null
  }
}

function clearDocument() {
  if (!window.confirm('确定清空当前 Canvas 文档吗？')) return
  applyHtml('<p></p>')
  emit('update:modelValue', '<p></p>')
  emit('user-edit')
}

onBeforeUnmount(() => {
  if (aiUpdateTimer) clearTimeout(aiUpdateTimer)
})
</script>

<style scoped>
.canvas-panel {
  width: clamp(420px, 43vw, 720px);
  min-width: 380px;
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--mc-bg-muted);
  border-left: 1px solid var(--mc-border-light);
  color: var(--mc-text-primary);
  overflow: hidden;
}
.canvas-header, .canvas-title-row, .canvas-toolbar, .canvas-footer { flex: 0 0 auto; }
.canvas-header { height: 58px; padding: 0 16px 0 18px; display: flex; align-items: center; justify-content: space-between; background: var(--mc-bg-elevated); border-bottom: 1px solid var(--mc-border-light); }
.canvas-heading { display: flex; align-items: center; gap: 10px; }
.canvas-heading > div { display: flex; flex-direction: column; gap: 2px; }
.canvas-heading strong { font-size: 15px; }
.canvas-heading span:not(.canvas-mark) { color: var(--mc-text-tertiary); font-size: 11px; }
.canvas-mark { width: 31px; height: 31px; display: grid; place-items: center; border-radius: 9px; color: var(--mc-primary); background: color-mix(in srgb, var(--mc-primary) 10%, var(--mc-bg-elevated)); }
.canvas-mark svg { width: 18px; height: 18px; }
.canvas-icon-btn { width: 32px; height: 32px; border: 0; border-radius: 8px; background: transparent; color: var(--mc-text-secondary); font-size: 23px; cursor: pointer; }
.canvas-icon-btn:hover { background: var(--mc-bg-muted); color: var(--mc-text-primary); }
.canvas-title-row { padding: 14px 18px 10px; display: flex; align-items: center; gap: 12px; }
.canvas-title { flex: 1; min-width: 0; border: 0; outline: 0; background: transparent; color: var(--mc-text-primary); font-size: 19px; font-weight: 720; }
.canvas-actions { display: flex; gap: 5px; }
.canvas-actions button, .canvas-toolbar button, .canvas-export-menu summary { border: 1px solid transparent; border-radius: 7px; background: transparent; color: var(--mc-text-secondary); cursor: pointer; }
.canvas-actions button { padding: 6px 8px; font-size: 11px; }
.canvas-actions button:hover, .canvas-toolbar button:hover:not(:disabled), .canvas-export-menu summary:hover { background: var(--mc-bg-elevated); border-color: var(--mc-border-light); color: var(--mc-text-primary); }
.canvas-actions .danger:hover { color: var(--mc-danger, #dc5961); }
.canvas-export-menu { position: relative; }
.canvas-export-menu summary { list-style: none; padding: 6px 8px; font-size: 11px; user-select: none; }
.canvas-export-menu summary::-webkit-details-marker { display: none; }
.canvas-export-menu summary.disabled { pointer-events: none; opacity: .55; }
.canvas-export-options { position: absolute; z-index: 20; top: calc(100% + 5px); right: 0; width: 158px; padding: 5px; border: 1px solid var(--mc-border-light); border-radius: 10px; background: var(--mc-bg-elevated); box-shadow: 0 10px 30px rgba(15, 23, 42, .14); }
.canvas-export-options button { display: block; width: 100%; padding: 8px 9px; text-align: left; white-space: nowrap; }
.canvas-toolbar { margin: 0 18px 10px; min-height: 40px; padding: 5px 7px; display: flex; align-items: center; gap: 3px; overflow-x: auto; background: var(--mc-bg-elevated); border: 1px solid var(--mc-border-light); border-radius: 10px; }
.canvas-toolbar button { min-width: 30px; height: 29px; padding: 0 7px; white-space: nowrap; font-size: 12px; }
.canvas-toolbar button.active { color: var(--mc-primary); background: color-mix(in srgb, var(--mc-primary) 12%, transparent); }
.canvas-toolbar button:disabled { opacity: .35; cursor: default; }
.canvas-toolbar .divider { width: 1px; height: 20px; margin: 0 3px; background: var(--mc-border-light); }
.canvas-paper { position: relative; flex: 1; min-height: 0; margin: 0 18px; overflow: auto; background: var(--mc-bg-elevated); border: 1px solid var(--mc-border-light); border-radius: 12px; box-shadow: 0 7px 22px rgba(15, 23, 42, .05); }
.canvas-paper :deep(.canvas-prose) { min-height: 100%; padding: 34px clamp(25px, 5vw, 58px) 80px; outline: none; color: var(--mc-text-primary); font-size: 15px; line-height: 1.75; }
.canvas-paper :deep(.canvas-prose h1) { margin: 0 0 22px; font-size: 28px; line-height: 1.25; }
.canvas-paper :deep(.canvas-prose h2) { margin: 28px 0 12px; font-size: 21px; }
.canvas-paper :deep(.canvas-prose h3) { margin: 22px 0 10px; font-size: 17px; }
.canvas-paper :deep(.canvas-prose p) { margin: 0 0 12px; }
.canvas-paper :deep(.canvas-prose ul), .canvas-paper :deep(.canvas-prose ol) { padding-left: 24px; }
.canvas-paper :deep(.canvas-prose blockquote) { margin: 16px 0; padding: 7px 14px; border-left: 3px solid var(--mc-primary); color: var(--mc-text-secondary); background: var(--mc-bg-muted); }
.canvas-paper :deep(.canvas-prose pre) { padding: 14px; overflow: auto; border-radius: 8px; background: #17202b; color: #f6f7f9; }
.canvas-empty { position: absolute; inset: 58px 34px auto; pointer-events: none; display: flex; flex-direction: column; gap: 8px; color: var(--mc-text-tertiary); }
.canvas-empty strong { color: var(--mc-text-secondary); font-size: 15px; }
.canvas-empty span { font-size: 13px; line-height: 1.6; }
.canvas-footer { height: 38px; padding: 0 20px; display: flex; align-items: center; justify-content: space-between; color: var(--mc-text-tertiary); font-size: 11px; }
.canvas-live { color: var(--mc-primary); }
.canvas-live i { width: 6px; height: 6px; display: inline-block; margin-right: 5px; border-radius: 50%; background: currentColor; animation: canvas-pulse 1.2s ease-in-out infinite; }
@keyframes canvas-pulse { 50% { opacity: .25; } }
@media (max-width: 980px) {
  .canvas-panel { position: absolute; inset: 0 0 0 auto; z-index: 45; width: min(92vw, 680px); min-width: 0; box-shadow: -12px 0 36px rgba(15, 23, 42, .16); }
}
@media (max-width: 640px) {
  .canvas-panel { width: 100%; }
  .canvas-title-row { align-items: flex-start; flex-direction: column; }
  .canvas-actions { width: 100%; }
  .canvas-paper { margin: 0 10px; }
  .canvas-toolbar { margin-inline: 10px; }
  .canvas-paper :deep(.canvas-prose) { padding: 26px 22px 70px; }
}
</style>
