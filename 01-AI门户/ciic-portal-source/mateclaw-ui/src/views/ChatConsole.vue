<template>
  <div class="mc-page-shell chat-console-shell">
    <div class="mc-page-frame chat-console-frame">
      <div class="chat-layout mc-surface-card">
        <!-- 移动端会话面板遮罩 -->
        <Transition name="fade">
          <div v-if="isMobile && convPanelOpen" class="conv-backdrop" @click="convPanelOpen = false"></div>
        </Transition>

    <!-- 会话侧边栏 -->
    <ConversationSidebar
      :conversations="conversations"
      :current-conversation-id="currentConversationId"
      :agents="agents"
      :selected-agent-id="selectedAgentId"
      :collapsed="false"
      :mobile-open="convPanelOpen"
      :is-mobile="isMobile"
      :active-workspace-view="workspaceView"
      @select="selectConversation"
      @new-chat="newConversation"
      @open-knowledge="openKnowledge"
      @agent-picked="onAgentPicked"
      @toggle-collapse="toggleConvPanel"
      @refresh="loadConversations"
      @deleted="onConversationsDeleted"
    />

    <!-- 主聊天区域 -->
    <div
      v-if="workspaceView === 'chat'"
      class="chat-area"
      :class="{ 'is-empty-chat': messages.length === 0 && !isGenerating && !blockingPrompt }"
      @dragenter.prevent="onDragEnter"
      @dragover.prevent
      @dragleave="onDragLeave"
      @drop.prevent="onDrop"
    >
      <!-- 拖拽上传遮罩 -->
      <Transition name="fade">
        <div v-if="isDragging" class="drop-overlay">
          <div class="drop-overlay__content">
            <el-icon><UploadFilled /></el-icon>
            <span>{{ $t('chat.dropToUpload') }}</span>
          </div>
        </div>
      </Transition>
      <!-- 使用组件化的 MessageList -->
      <MessageList
        ref="messageListRef"
        :messages="messages"
        :loading="isGenerating"
        :assistant-icon="currentAgent?.icon || '智'"
        :user-icon="userInitial"
        :title="blockingPrompt ? modelPromptText.title : $t('app.title')"
        :subtitle="blockingPrompt ? modelPromptText.desc : $t('chat.subtitle')"
        :suggestions="blockingPrompt ? [] : suggestions"
        @regenerate="handleRegenerate"
        @suggestion-click="handleWelcomeSuggestion"
        @toggle-thinking="handleToggleThinking"
        @approve="handleApprove"
        @approve-always="handleApproveAlways"
        @deny="handleDeny"
      >
        <!-- Issue #81 v2 R2: blocking-only popup. Recoverable cases use the
             non-blocking <RecoverableModelBanner> below instead. -->
        <template v-if="blockingPrompt" #empty>
          <div class="model-prompt">
            <div class="model-prompt-title">{{ modelPromptText.title }}</div>
            <div class="model-prompt-desc">{{ modelPromptText.desc }}</div>
            <div class="model-prompt-actions">
              <button class="btn-primary" :disabled="catalogLoading" @click="loadModelState">
                {{ catalogLoading ? $t('common.loading') : $t('common.retry') }}
              </button>
              <button v-if="workspaceAccess.isGlobalAdmin && !catalogFailed" class="btn-secondary" @click="handlePrimaryAction">
                {{ primaryActionLabel }}
              </button>
              <button
                v-if="bestSwitchTarget"
                class="btn-secondary"
                @click="switchToBestTarget"
              >
                {{ $t('chat.promptAction.switchToModel', { name: bestSwitchTarget.label }) }}
              </button>
            </div>
          </div>
        </template>
      </MessageList>

      <!-- Issue #81: non-blocking banner — active provider is unhealthy but the
           backend fallback chain has a LIVE provider to take over. -->
      <RecoverableModelBanner
        v-if="recoverablePrompt && activeProvider && bestFallbackName"
        :provider-name="activeProvider.name"
        :fallback-name="bestFallbackName"
        @dismiss="recoverableDismissed = true"
      />

      <!-- Cron job in-flight placeholder — visible while T2 hasn't committed
           the assistant message yet. Populated by pollActivity → /cron-jobs/active-runs. -->
      <div v-if="activeCronRuns.length > 0" class="cron-running-bar">
        <div v-for="run in activeCronRuns" :key="run.runId" class="cron-running-item">
          <span class="cron-running-spinner">🌀</span>
          <span class="cron-running-text">
            <strong>{{ run.jobName || $t('chat.cronRunning.fallbackName') }}</strong>
            <span class="cron-running-meta">
              · {{ $t('chat.cronRunning.executing') }}
              <template v-if="run.startedAt"> · {{ elapsedLabel(run.startedAt) }}</template>
            </span>
          </span>
        </div>
      </div>

      <!-- 流式处理 Loading 栏（消息和输入框之间） -->
      <StreamLoadingBar
        :is-loading="isGenerating && !blockingPrompt"
        :tool-count="toolCallCount"
        :completion-tokens="currentGeneratingTokens"
        :prompt-tokens="currentPromptTokens"
        :phase="streamPhase"
        :phase-info="phaseInfo"
        :running-tool-name="currentRunningToolName"
        :has-queued="hasQueued"
        :lifecycle-stage="lifecycleStage"
        :compact-status="compactStatus"
      />

      <!-- Multimodal routing hint: shown when pending attachments require a
           modality the primary model lacks. -->
      <MultimodalRoutingHint
        :attachments="pendingAttachments"
        :selected-knowledge-bases="selectedKnowledgeBases"
        :capabilities="agentCapabilities"
      />

      <!-- 上下文占用（估算）：点击展开分项面板 -->
      <div v-if="contextUsage" class="ctx-usage-row">
        <ContextUsagePanel :usage="contextUsage" />
      </div>

      <!-- 使用组件化的 ChatInput -->
      <ChatInput
        ref="chatInputRef"
        v-model="inputText"
        :loading="isGenerating && !hasPendingApproval"
        :disabled="blockingPrompt || !currentAgent"
        :skills-enabled="!!currentAgent && !currentAgent.skillsDisabled"
        :placeholder="$t('chat.messagePlaceholder')"
        :hint="currentRuntimeModel"
        :attachments="pendingAttachments"
        :uploading="uploadingAttachment"
        :max-length="10240"
        :pending-approval="activePendingApproval"
        :stream-phase="streamPhase"
        :queued-message="queuedMessage"
        :queue-size="queueSize"
        @submit="handleSendMessage"
        @stop="handleStopStream"
        @cancel-queued="handleCancelQueued"
        @file-select="handleFileSelect"
        @attachment-remove="removeAttachment"
        @select-knowledge-base="openKnowledgeBasePicker"
        @knowledge-base-remove="removeSelectedKnowledgeBase"
        @approve="handleApprove"
        @approve-always="handleApproveAlways"
        @deny="handleDeny"
        :enable-talk-mode="!!selectedAgentId"
        :thinking-enabled="thinkingEnabled"
        :thinking-supported="currentModelSupportsThinking"
        @toggle-thinking="thinkingEnabled = !thinkingEnabled"
        @talk="showTalkMode = true"
      >
        <template #footer-left>
          <ModelSelector
            class="portal-input-model"
            :providers="modelSelectorProviders"
            :active-value="activeModelValue"
            :active-label="activeModelLabel"
            :saving="modelSaving"
            :show-all-states="true"
            @open="loadModelState"
            :empty-hint="providersUnavailable
              ? $t('chat.noAvailableModel')
              : undefined"
            :show-configure-link="workspaceAccess.isGlobalAdmin"
            @select="selectModel"
            @navigate-fix="onModelSelectorFix"
          />
          <button
            type="button"
            class="portal-web-search"
            :class="{ active: effectiveWebSearchEnabled, disabled: !systemSettings.searchEnabled }"
            :aria-pressed="effectiveWebSearchEnabled"
            :disabled="!systemSettings.searchEnabled"
            :title="!systemSettings.searchEnabled
              ? $t('portal.webSearchGloballyDisabledHint', '系统设置已关闭联网搜索')
              : webSearchEnabled
              ? $t('portal.webSearchEnabledHint', '已开启：AI 可按需使用联网搜索')
              : $t('portal.webSearchDisabledHint', '已关闭：严格禁止本轮联网查询')"
            @click="toggleWebSearch"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" aria-hidden="true">
              <circle cx="12" cy="12" r="9"/>
              <path d="M3 12h18M12 3c2.4 2.5 3.7 5.5 3.7 9S14.4 18.5 12 21M12 3C9.6 5.5 8.3 8.5 8.3 12S9.6 18.5 12 21"/>
            </svg>
            {{ $t('portal.webSearch', '联网搜索') }}
          </button>
          <button
            v-if="canvasFeatureVisible"
            type="button"
            class="portal-web-search portal-canvas"
            :class="{ active: canvasEnabled }"
            :aria-pressed="canvasEnabled"
            :title="canvasEnabled
              ? $t('portal.canvasEnabledHint', '已开启：AI 回复会写入可编辑文档')
              : $t('portal.canvasDisabledHint', '打开可编辑文档画布')"
            @click="toggleCanvas"
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" aria-hidden="true">
              <path d="M5 3.8h10.2L19 7.6v12.6H5z" />
              <path d="M15 3.8v4h4M8.5 12h7M8.5 15.5h5" />
            </svg>
            {{ $t('portal.canvas', 'Canvas') }}
          </button>
        </template>
      </ChatInput>

      <el-dialog
        v-model="knowledgeBasePickerOpen"
        width="560px"
        class="knowledge-base-picker-dialog"
        :title="$t('chat.selectKnowledgeBases', '选择知识库')"
        append-to-body
      >
        <p class="kb-picker-help">
          {{ $t('chat.selectKnowledgeBasesHelp', '所选知识库只用于下一条消息，并会忽略“自动用于问答”开关。') }}
        </p>
        <div v-loading="knowledgeBasePickerLoading" class="kb-folder-list">
          <button
            v-if="wikiStore.knowledgeBases.length > 0"
            type="button"
            class="kb-folder-heading"
            :aria-expanded="knowledgeFolderExpanded"
            @click="knowledgeFolderExpanded = !knowledgeFolderExpanded"
          >
            <svg
              class="kb-folder-chevron"
              :class="{ collapsed: !knowledgeFolderExpanded }"
              viewBox="0 0 20 20"
              fill="none"
              stroke="currentColor"
              stroke-width="1.8"
              aria-hidden="true"
            >
              <path d="m5.5 7.5 4.5 4.5 4.5-4.5" />
            </svg>
            <span>{{ $t('chat.knowledgeBaseFolders', '文件夹') }}</span>
            <span class="kb-folder-heading__count">（{{ wikiStore.knowledgeBases.length }}）</span>
          </button>
          <div v-show="knowledgeFolderExpanded" class="kb-folder-items">
            <button
              v-for="kb in wikiStore.knowledgeBases"
              :key="String(kb.id)"
              type="button"
              class="kb-folder-row"
              :class="{ selected: knowledgeBaseDraftIds.includes(String(kb.id)) }"
              @click="toggleKnowledgeBaseDraft(String(kb.id))"
            >
              <span class="kb-folder-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
                  <path d="M3.5 6.8a2 2 0 0 1 2-2h4.2l2 2h6.8a2 2 0 0 1 2 2v8.7a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2V6.8Z" />
                </svg>
              </span>
              <strong class="kb-folder-name">{{ kb.name }}</strong>
              <span class="kb-folder-count">{{ kb.rawCount || 0 }} {{ $t('chat.files', '个文件') }}</span>
              <span class="kb-folder-time">{{ formatKnowledgeBaseTime(kb.updateTime) }}</span>
              <span class="kb-folder-check" aria-hidden="true">
                {{ knowledgeBaseDraftIds.includes(String(kb.id)) ? '✓' : '' }}
              </span>
            </button>
          </div>
          <div v-if="!knowledgeBasePickerLoading && wikiStore.knowledgeBases.length === 0" class="kb-picker-empty">
            {{ $t('chat.noKnowledgeBases', '当前工作区还没有知识库') }}
          </div>
        </div>
        <template #footer>
          <button type="button" class="kb-picker-btn" @click="knowledgeBasePickerOpen = false">
            {{ $t('common.cancel', '取消') }}
          </button>
          <button
            type="button"
            class="kb-picker-btn kb-picker-btn--primary"
            :disabled="knowledgeBaseDraftIds.length === 0"
            @click="confirmKnowledgeBaseSelection"
          >
            {{ $t('common.confirm', '确定') }}（{{ knowledgeBaseDraftIds.length }}）
          </button>
        </template>
      </el-dialog>

      <section v-if="messages.length === 0 && !isGenerating && !blockingPrompt" class="featured-tools">
        <div class="featured-tools__heading">
          <h2>{{ $t('portal.featuredTools', '精品工具') }}</h2>
          <button type="button" class="featured-tools__all" @click="openToolsCenter">
            {{ $t('portal.allTools', '全部工具') }}
          </button>
        </div>
        <div class="featured-tools__grid">
          <button
            v-for="tool in featuredPortalTools"
            :key="tool.id"
            class="featured-tool-card"
            type="button"
            @click="activateFeaturedTool(tool)"
          >
            <strong>{{ tool.name }}<span v-if="tool.url" aria-label="在新标签页打开"> ↗</span></strong>
            <span>{{ tool.description }}</span>
          </button>
        </div>
      </section>
    </div>

        <div v-else-if="workspaceView === 'wiki'" class="chat-subpage">
          <WikiPanel
            embedded
            :return-to-chat="wikiOpenedFromCitation"
            @back="closeKnowledge"
          />
        </div>
        <div v-else class="chat-subpage">
          <PortalTools embedded @select="usePortalTool" @close="closeToolsCenter" />
        </div>

        <CanvasEditor
          v-if="workspaceView === 'chat' && canvasEnabled"
          v-model="canvasHtml"
          v-model:title="canvasTitle"
          :ai-markdown="canvasAiMarkdown"
          :streaming="isGenerating && canvasCaptureActive"
          :sync-ai="canvasSyncAi"
          :revision-mode="canvasRevisionActive"
          @user-edit="handleCanvasUserEdit"
          @close="closeCanvas"
        />

        <!-- 运行总览侧栏：计划进度 + 子 Agent 实时状态 -->
        <RunOverviewPanel
          v-if="workspaceView === 'chat' && !canvasEnabled && (messages.length > 0 || isGenerating)"
          :messages="messages"
          :is-generating="isGenerating"
          :agent-type="currentAgent?.agentType"
        />

        <!-- Talk Mode 覆盖层 -->
        <TalkMode
          v-if="workspaceView === 'chat' && showTalkMode"
          :visible="showTalkMode"
          :agent-id="selectedAgentId"
          :conversation-id="currentConversationId"
          @close="showTalkMode = false"
        />
      </div>
    </div>
  </div>
</template>

<script lang="ts">
let cachedAgents: import('@/types').Agent[] = []
</script>

<script setup lang="ts">
import { ElMessage } from 'element-plus/es/components/message/index'
import { ref, computed, onMounted, onBeforeUnmount, onActivated, onDeactivated, watch, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { appBase } from '@/utils/publicPath'
import { useSystemSettingsStore } from '@/stores/useSystemSettingsStore'
import { onlyDefaultAgent } from '@/utils/defaultAgent'
import { mcToast } from '@/composables/useMcToast'
import { UploadFilled } from '@element-plus/icons-vue'
import { conversationApi, agentApi, modelApi, chatApi, cronJobApi, approvalApi } from '@/api/index'
import { copyToClipboard } from '@/utils/clipboard'
import { useFileDrop } from '@/composables/useFileDrop'
import { useIsMobile, useMediaQuery, BREAKPOINTS } from '@/composables/useBreakpoint'
import { useChat } from '@/composables/chat/useChat'
import RunOverviewPanel from '@/components/chat/RunOverviewPanel.vue'
import { reconstructErrorInfo } from '@/types/chatError'
import { reconcileMessages, extractMessages } from '@/utils/messageReconcile'
import type { Conversation, Agent, ModelConfig, ProviderInfo, ProviderModelInfo, ActiveModelsInfo, ChatAttachment, MessageContentPart, Message, ToolCallMeta, StreamPhase } from '@/types'

// 导入组件化组件
import MessageList from '@/components/chat/MessageList.vue'
import RecoverableModelBanner from '@/components/chat/RecoverableModelBanner.vue'
import ConversationSidebar from '@/components/chat/ConversationSidebar.vue'
import ChatInput from '@/components/chat/ChatInput.vue'
import MultimodalRoutingHint from '@/components/chat/MultimodalRoutingHint.vue'
import StreamLoadingBar from '@/components/chat/StreamLoadingBar.vue'
import ContextUsagePanel from '@/components/chat/ContextUsagePanel.vue'
import TalkMode from '@/components/chat/TalkMode.vue'
import ModelSelector from '@/components/chat/ModelSelector.vue'
import CanvasEditor from '@/components/chat/CanvasEditor.vue'
import { productFeatures } from '@/config/productFeatures'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { usePortalToolsStore, type PortalTool } from '@/stores/usePortalToolsStore'
import { openPortalToolLink } from '@/utils/portalToolLink'
import { useChatCatalogRefresh } from '@/composables/useChatCatalogRefresh'
import { chatCatalogProviders, catalogHasModel, type ChatModelCatalog } from '@/utils/chatModelCatalog'
import PortalTools from '@/views/PortalTools.vue'
import { useEChartsRenderer } from '@/composables/useEChartsRenderer'
import { useKatexRenderer } from '@/composables/useKatexRenderer'
import { useMermaidRenderer, handleMermaidDownload } from '@/composables/useMermaidRenderer'
import WikiPanel from '@/views/Wiki/index.vue'
import { useWikiStore } from '@/stores/useWikiStore'
import { canvasStorageKey, htmlToMarkdown, isSafeCanvasRevision, normalizeCanvasMarkdown } from '@/utils/canvasDocument'

// ============ Talk Mode ============
const showTalkMode = ref(false)
const workspaceView = ref<'chat' | 'wiki' | 'tools'>('chat')
const wikiOpenedFromCitation = ref(false)
const wikiStore = useWikiStore()
const knowledgeBasePickerOpen = ref(false)
const knowledgeBasePickerLoading = ref(false)
const knowledgeFolderExpanded = ref(true)
const knowledgeBaseDraftIds = ref<string[]>([])
const selectedKnowledgeBases = ref<Array<{ id: string; name: string }>>([])

function formatKnowledgeBaseTime(value: string | null | undefined) {
  if (!value) return ''
  const timestamp = new Date(value).getTime()
  if (Number.isNaN(timestamp)) return ''

  const diffMs = timestamp - Date.now()
  const absMs = Math.abs(diffMs)
  const relative = new Intl.RelativeTimeFormat(locale.value.startsWith('zh') ? 'zh-CN' : 'en', {
    numeric: 'auto',
  })

  if (absMs < 60_000) return relative.format(0, 'second')
  if (absMs < 3_600_000) return relative.format(Math.round(diffMs / 60_000), 'minute')
  if (absMs < 86_400_000) return relative.format(Math.round(diffMs / 3_600_000), 'hour')
  if (absMs < 2_592_000_000) return relative.format(Math.round(diffMs / 86_400_000), 'day')
  if (absMs < 31_536_000_000) return relative.format(Math.round(diffMs / 2_592_000_000), 'month')
  return relative.format(Math.round(diffMs / 31_536_000_000), 'year')
}

async function openKnowledgeBasePicker() {
  knowledgeBaseDraftIds.value = selectedKnowledgeBases.value.map(kb => kb.id)
  knowledgeBasePickerOpen.value = true
  knowledgeBasePickerLoading.value = true
  try {
    await wikiStore.fetchKnowledgeBases()
  } catch (error) {
    console.error('[ChatConsole] Failed to load knowledge bases:', error)
    mcToast.error(t('chat.loadKnowledgeBasesFailed', '知识库加载失败'))
  } finally {
    knowledgeBasePickerLoading.value = false
  }
}

function toggleKnowledgeBaseDraft(id: string) {
  const index = knowledgeBaseDraftIds.value.indexOf(id)
  if (index >= 0) knowledgeBaseDraftIds.value.splice(index, 1)
  else knowledgeBaseDraftIds.value.push(id)
}

function confirmKnowledgeBaseSelection() {
  const selected = new Set(knowledgeBaseDraftIds.value)
  selectedKnowledgeBases.value = wikiStore.knowledgeBases
    .filter(kb => selected.has(String(kb.id)))
    .map(kb => ({ id: String(kb.id), name: kb.name }))
  knowledgeBasePickerOpen.value = false
  nextTick(() => chatInputRef.value?.focus())
}

function removeSelectedKnowledgeBase(id: string) {
  selectedKnowledgeBases.value = selectedKnowledgeBases.value.filter(kb => kb.id !== id)
}

function openKnowledge() {
  wikiOpenedFromCitation.value = false
  workspaceView.value = 'wiki'
  if (isMobile.value) convPanelOpen.value = false
}

function closeKnowledge() {
  workspaceView.value = 'chat'
  wikiOpenedFromCitation.value = false
}

function openToolsCenter() {
  workspaceView.value = 'tools'
  if (isMobile.value) convPanelOpen.value = false
}

function closeToolsCenter() {
  workspaceView.value = 'chat'
}

async function handleOpenChatWiki(event: Event) {
  const detail = (event as CustomEvent<{ kbId?: string; slug?: string }>).detail
  const kbId = detail?.kbId
  const slug = detail?.slug
  if (!kbId || !slug) return
  wikiOpenedFromCitation.value = true
  workspaceView.value = 'wiki'
  if (isMobile.value) convPanelOpen.value = false
  try {
    // snowflake-precision-ok: keep the KB id as the original string at runtime.
    await wikiStore.selectKB(kbId as unknown as number, 'browse')
    await wikiStore.loadPage(kbId as unknown as number, slug)
  } catch (error) {
    console.error('[ChatConsole] Failed to open wiki citation:', error)
    closeKnowledge()
    mcToast.error('知识页面打开失败')
  }
}

// ============ 移动端 & 响应式状态 ============
const convPanelOpen = ref(false)
const convPanelCollapsed = ref(localStorage.getItem('mc-conv-collapsed') === 'true')
const userExplicitConvCollapse = ref(localStorage.getItem('mc-conv-collapsed') === 'true')

const isMobile = useIsMobile()
const compactViewport = useMediaQuery(BREAKPOINTS.compact)

// Leaving the mobile breakpoint closes the conversation drawer.
watch(isMobile, (mobile) => {
  if (!mobile) convPanelOpen.value = false
})

// Auto-collapse the conversation panel on narrow desktop unless the user
// toggled it explicitly.
watch(compactViewport, (compact) => {
  if (!userExplicitConvCollapse.value) convPanelCollapsed.value = compact
}, { immediate: true })

function toggleConvPanel() {
  convPanelCollapsed.value = !convPanelCollapsed.value
  userExplicitConvCollapse.value = convPanelCollapsed.value
  localStorage.setItem('mc-conv-collapsed', String(convPanelCollapsed.value))
}

// ============ 配置和常量 ============
type WelcomeSuggestion = {
  id: 'file' | 'task'
  title: string
  description: string
}

const suggestions = computed<WelcomeSuggestion[]>(() => [
  // 隐藏处理文件和完成任务工具
  // {
  //   id: 'file',
  //   title: t('chat.portalProcessFile', '处理文件'),
  //   description: t('chat.portalProcessFileDesc', '上传或选择文件，AI 帮你总结、提取、对比、改写'),
  // },
  // {
  //   id: 'task',
  //   title: t('chat.portalCompleteTask', '完成任务'),
  //   description: t('chat.portalCompleteTaskDesc', '告诉我你的目标和期望结果，我帮你拆解并完成'),
  // },
])

const portalToolsStore = usePortalToolsStore()
const featuredPortalTools = computed(() => portalToolsStore.featuredTools)

// ============ 状态 ============
const router = useRouter()
const route = useRoute()
const { t, locale } = useI18n()
const systemSettings = useSystemSettingsStore()

const agents = ref<Agent[]>(cachedAgents.length > 0 ? [...cachedAgents] : [])
const conversations = ref<Conversation[]>([])
const selectedAgentId = ref<string | number>('')
const currentConversationId = ref<string>('')
const inputText = ref('')
const modelSaving = ref(false)
// Monotonic counter for in-flight setModel PUTs. The finally handler
// only clears modelSaving when its captured seq is still the latest, so a
// stale-finishing earlier PUT can't unlock the selector while a newer one
// is still in flight, and (crucially) switching conversations mid-PUT
// can't permanently lock the selector by leaving modelSaving stuck true.
let modelSaveSeq = 0
// Issue #81 v2 R2: split the single showModelPrompt boolean into two flags so
// the chat surface can either hard-block (blockingPrompt) or warn but let the
// backend fallback chain take over (recoverablePrompt). Driven by
// recomputePromptFlags() — see the watcher below.
const blockingPrompt = ref(false)
const recoverablePrompt = ref(false)
const recoverableDismissed = ref(false)
const defaultModel = ref<ModelConfig | null>(null)
const providers = ref<ProviderInfo[]>([])
const workspaceAccess = useWorkspaceStore()
// Only administrators may navigate from an empty catalog to provider settings.
const providersUnavailable = computed(() => !workspaceAccess.isGlobalAdmin)
// Safe global catalog metadata, shared by administrator and ordinary accounts.
const enabledModels = ref<ModelConfig[]>([])
// The model the CURRENT conversation uses. Per-conversation — switching it
// never leaks into other conversations (see selectModel / applyConversationModel).
const activeModels = ref<ActiveModelsInfo | null>(null)
// Global default model — seeds the selector for conversations with no pin yet.
const globalDefaultModel = ref<{ providerId: string; model: string } | null>(null)
const pendingAttachments = ref<ChatAttachment[]>([])
const uploadingAttachment = ref(false)

// Per-agent capability snapshot for the multimodal routing hint above the
// input box. Refetched whenever the active agent changes; cached locally to
// avoid an extra request per attachment change.
const agentCapabilities = ref<import('@/types').AgentCapabilities | null>(null)

// 思考模式：只有两个状态 — 开或关
const thinkingEnabled = ref(localStorage.getItem('mateclaw_thinking') !== 'off')
const thinkingLevel = computed(() => thinkingEnabled.value ? 'high' : 'off')
watch(thinkingEnabled, (v) => localStorage.setItem('mateclaw_thinking', v ? 'on' : 'off'))

// Per-user chat preference. Members can request web search for their turns,
// while provider credentials and the global availability switch remain
// administrator-owned system configuration.
const webSearchEnabled = ref(localStorage.getItem('mateclaw_chat_web_search') === 'on')
const effectiveWebSearchEnabled = computed(() =>
  systemSettings.searchEnabled && webSearchEnabled.value
)

watch(() => systemSettings.searchEnabled, (enabled) => {
  if (!enabled) {
    webSearchEnabled.value = false
    localStorage.setItem('mateclaw_chat_web_search', 'off')
  }
}, { immediate: true })

function toggleWebSearch() {
  if (!systemSettings.searchEnabled) return
  webSearchEnabled.value = !webSearchEnabled.value
  localStorage.setItem('mateclaw_chat_web_search', webSearchEnabled.value ? 'on' : 'off')
}

type StoredCanvasDocument = {
  version: 1
  title: string
  html: string
  updatedAt: number
}

// Temporarily hide Canvas without deleting saved documents or its implementation.
const canvasFeatureVisible = productFeatures.canvas
const canvasEnabled = ref(canvasFeatureVisible && localStorage.getItem('mateclaw_canvas_enabled') === 'on')
const canvasHtml = ref('')
const canvasTitle = ref('Canvas 文档')
const canvasAiMarkdown = ref('')
const canvasSyncAi = ref(false)
const canvasCaptureActive = ref(false)
const canvasRevisionActive = ref(false)
const canvasRevisionBase = ref('')
const canvasRevisionInstruction = ref('')
let canvasSaveTimer: ReturnType<typeof setTimeout> | null = null

function defaultCanvasTitle(): string {
  const conversation = conversations.value.find(item => item.conversationId === currentConversationId.value)
  const title = conversation?.title?.trim()
  return title && title !== '新会话' ? title : t('portal.canvasUntitled', 'Canvas 文档')
}

function canvasScopeId(conversationId = currentConversationId.value): string {
  // A brand-new conversation id exists only in the browser until the first
  // message is sent. The router intentionally drops that unsaved id on reload,
  // so keep pre-send Canvas work in the stable draft slot.
  return conversations.value.some(item => item.conversationId === conversationId)
    ? conversationId
    : ''
}

function loadCanvasDocument(conversationId = currentConversationId.value) {
  canvasAiMarkdown.value = ''
  canvasSyncAi.value = false
  canvasCaptureActive.value = false
  canvasRevisionActive.value = false
  canvasRevisionBase.value = ''
  canvasRevisionInstruction.value = ''
  try {
    const raw = localStorage.getItem(canvasStorageKey(canvasScopeId(conversationId)))
    if (!raw) {
      canvasHtml.value = ''
      canvasTitle.value = defaultCanvasTitle()
      return
    }
    const stored = JSON.parse(raw) as StoredCanvasDocument
    canvasHtml.value = typeof stored.html === 'string' ? stored.html : ''
    canvasTitle.value = stored.title || defaultCanvasTitle()
  } catch {
    canvasHtml.value = ''
    canvasTitle.value = defaultCanvasTitle()
  }
}

function persistCanvasDocument() {
  try {
    const payload: StoredCanvasDocument = {
      version: 1,
      title: canvasTitle.value || defaultCanvasTitle(),
      html: canvasHtml.value,
      updatedAt: Date.now(),
    }
    localStorage.setItem(canvasStorageKey(canvasScopeId()), JSON.stringify(payload))
  } catch (error) {
    console.warn('[Canvas] Failed to persist document:', error)
  }
}

function scheduleCanvasSave() {
  if (canvasSaveTimer) clearTimeout(canvasSaveTimer)
  canvasSaveTimer = setTimeout(persistCanvasDocument, 350)
}

function toggleCanvas() {
  if (!canvasFeatureVisible) return
  canvasEnabled.value = !canvasEnabled.value
  localStorage.setItem('mateclaw_canvas_enabled', canvasEnabled.value ? 'on' : 'off')
  if (canvasEnabled.value) {
    loadCanvasDocument()
    const lastAssistant = messages.value.findLast(message => message.role === 'assistant')
    if (!canvasHtml.value && lastAssistant) {
      const text = canvasMessageText(lastAssistant)
      if (text) {
        canvasAiMarkdown.value = text
        canvasSyncAi.value = true
        setTimeout(() => { canvasSyncAi.value = false }, 180)
      }
    }
  }
}

function closeCanvas() {
  persistCanvasDocument()
  canvasEnabled.value = false
  canvasCaptureActive.value = false
  canvasSyncAi.value = false
  canvasRevisionActive.value = false
  canvasRevisionBase.value = ''
  canvasRevisionInstruction.value = ''
  localStorage.setItem('mateclaw_canvas_enabled', 'off')
}

function handleCanvasUserEdit() {
  if (canvasCaptureActive.value) canvasSyncAi.value = false
  scheduleCanvasSave()
}

function onAgentPicked(value: string | number | null) {
  if (value == null) return
  if (String(value) !== String(selectedAgentId.value)) {
    selectedAgentId.value = value
    newConversation()
  }
}

function selectModel(value: string) {
  const [providerId, model] = value.split('::')
  if (!providerId || !model) return
  // Per-conversation model: switching here only affects THIS conversation.
  // We update the selector + the local list entry immediately so the UI is
  // responsive, then persist the pin to the server right away IF the
  // conversation already exists. Without the eager persist, IM channels
  // (Feishu / DingTalk / WeCom …) keep using whatever the conversation row
  // last had — they don't see the /chat/stream payload that the web path
  // pins on send — so the user "switches model in the chat box" but the
  // next IM inbound message still picks the old / default model.
  //
  // Snapshot the previous selection BEFORE the optimistic update so a
  // failed PUT can roll the UI back instead of stranding the user with a
  // model the backend isn't using.
  const prevLlm = activeModels.value?.activeLlm
  const prevActive: ActiveModelsInfo | null = prevLlm?.providerId && prevLlm?.model
    ? { activeLlm: { providerId: prevLlm.providerId, model: prevLlm.model } }
    : null
  const conv = conversations.value.find(c => c.conversationId === currentConversationId.value)
  const prevConvProvider = conv?.modelProvider
  const prevConvModel = conv?.modelName

  activeModels.value = { activeLlm: { providerId, model } }
  if (conv) {
    conv.modelProvider = providerId
    conv.modelName = model
  }
  // Only persist when the conversation is already in the server-side list.
  // A brand-new chat (newConversation() generated a local id that hasn't
  // been sent through /chat/stream yet) has no row to PUT against; that
  // case still relies on the first /chat/stream call writing the pin.
  if (conv && currentConversationId.value) {
    const cid = currentConversationId.value
    const mySeq = ++modelSaveSeq
    modelSaving.value = true
    conversationApi.setModel(cid, providerId, model)
      .catch((e: any) => {
        console.warn('[ChatConsole] Failed to persist model pin:', e)
        mcToast.warning(t('chat.modelSaveFailed'))
        // Roll back the visible selector + the cached conv pin so the UI
        // doesn't keep claiming a model the backend isn't using. Only do
        // it when the user is still on the same conversation AND hasn't
        // picked yet another model — otherwise we'd corrupt the more
        // recent state with this PUT's snapshot.
        const liveConv = conversations.value.find(c => c.conversationId === cid)
        if (liveConv && liveConv.modelProvider === providerId && liveConv.modelName === model) {
          liveConv.modelProvider = prevConvProvider
          liveConv.modelName = prevConvModel
        }
        if (currentConversationId.value !== cid) return
        const stillShowingFailedPick =
            activeModels.value?.activeLlm?.providerId === providerId
            && activeModels.value?.activeLlm?.model === model
        if (!stillShowingFailedPick) return
        activeModels.value = prevActive
      })
      .finally(() => {
        // Only the LATEST in-flight PUT clears the saving flag. An earlier
        // PUT finishing late must not flip saving to false while a newer
        // one is still pending (the selector would unlock during a live
        // request); and a conversation switch mid-PUT must not strand the
        // flag at true forever (which would lock the selector across
        // every conversation — the original bug this seq counter fixes).
        if (mySeq === modelSaveSeq) {
          modelSaving.value = false
        }
      })
  }
}

/**
 * Point the model selector at a conversation's pinned model, or the global
 * default when the conversation has no pin yet (fresh chat, IM, cron).
 */
function applyConversationModel(conv?: Conversation | null) {
  if (conv?.modelProvider && conv?.modelName && catalogHasModel(enabledModels.value, conv.modelProvider, conv.modelName)) {
    activeModels.value = { activeLlm: { providerId: conv.modelProvider, model: conv.modelName } }
  } else if (globalDefaultModel.value) {
    activeModels.value = { activeLlm: { ...globalDefaultModel.value } }
  }
}

/**
 * After a poll refreshes the conversation list, the currently-open
 * conversation may have drifted server-side: an admin may have rebound the
 * channel to a different agent, or pinned a different model via another
 * tab / API call. Pull the new server-side state into the local selector +
 * agent header so the chat surface doesn't keep claiming the old binding.
 *
 * Skipped while a turn is generating — yanking the model / agent mid-stream
 * would orphan the active SSE subscription.
 */
function reconcileCurrentConversation() {
  if (!currentConversationId.value) return
  if (isGenerating.value) return
  // Don't fight an in-flight setModel write — the poll cycle may run BEFORE
  // the PUT lands, in which case the server still reports the old pin and
  // we'd flicker the UI back. Wait for the next tick.
  if (modelSaving.value) return
  const fresh = conversations.value.find(c => c.conversationId === currentConversationId.value)
  if (!fresh) return
  const canonicalAgent = agents.value[0]
  if (canonicalAgent && String(canonicalAgent.id) !== String(selectedAgentId.value)) {
    selectedAgentId.value = canonicalAgent.id
  }
  const pickedProvider = activeModels.value?.activeLlm?.providerId
  const pickedModel = activeModels.value?.activeLlm?.model
  const serverHasPin = catalogHasModel(enabledModels.value, fresh.modelProvider || undefined, fresh.modelName || undefined)
  if (serverHasPin) {
    if (fresh.modelProvider !== pickedProvider || fresh.modelName !== pickedModel) {
      activeModels.value = { activeLlm: { providerId: fresh.modelProvider!, model: fresh.modelName! } }
    }
  } else if (pickedProvider || pickedModel) {
    // Server-side pin was cleared (admin reset, model deleted, …) but the
    // local selector still shows the old pick. Drop back to whatever the
    // global default resolves to — applyConversationModel does the right
    // thing when conv has no pin.
    applyConversationModel(fresh)
  }
}

// 拖拽上传 — useFileDrop owns the hover/counter state; the directory-aware
// payload handling (electron paths vs web FileSystem entries) stays here.
const { isDragging, onDragEnter, onDragLeave, onDrop } = useFileDrop(processDroppedItems)

async function processDroppedItems(e: DragEvent) {
  const dtFiles = Array.from(e.dataTransfer?.files || [])
  const items = Array.from(e.dataTransfer?.items || [])

  const electronDirs: File[] = []
  const webDirEntries: FileSystemDirectoryEntry[] = []
  const regularFiles: File[] = []

  for (let i = 0; i < items.length; i++) {
    const entry = items[i].webkitGetAsEntry?.()
    const file = dtFiles[i]
    if (entry?.isDirectory) {
      if ((file as any)?.path) {
        // Electron: has absolute path
        electronDirs.push(file)
      } else {
        // Web: need to recursively collect files
        webDirEntries.push(entry as FileSystemDirectoryEntry)
      }
    } else if (file) {
      regularFiles.push(file)
    }
  }

  // Electron directories → record path reference
  if (electronDirs.length) {
    handleDirectoryAttach(electronDirs)
  }
  // Web directories → recursively collect files and upload
  if (webDirEntries.length) {
    const collected = await collectFilesFromEntries(webDirEntries)
    if (collected.length) {
      handleFileSelect(collected)
    }
  }
  // Regular files → normal upload
  if (regularFiles.length) {
    handleFileSelect(regularFiles)
  }
}

function handleDirectoryAttach(dirFiles: File[]) {
  if (!currentConversationId.value) {
    newConversation()
  }
  for (const dir of dirFiles) {
    const dirPath = (dir as any).path as string
    pendingAttachments.value.push({
      name: dirPath.split('/').pop() || dir.name,
      size: 0,
      url: '',
      storedName: '',
      path: dirPath,
      contentType: 'inode/directory',
    })
  }
}

async function collectFilesFromEntries(dirEntries: FileSystemDirectoryEntry[]): Promise<File[]> {
  const files: File[] = []

  async function readDir(dir: FileSystemDirectoryEntry) {
    const reader = dir.createReader()
    let batch: FileSystemEntry[]
    do {
      batch = await new Promise<FileSystemEntry[]>((resolve, reject) => {
        reader.readEntries(resolve, reject)
      })
      for (const entry of batch) {
        if (entry.isFile) {
          const file = await new Promise<File>((resolve, reject) => {
            (entry as FileSystemFileEntry).file(resolve, reject)
          })
          files.push(file)
        } else if (entry.isDirectory) {
          await readDir(entry as FileSystemDirectoryEntry)
        }
      }
    } while (batch.length > 0)  // readEntries returns empty when done
  }

  for (const dir of dirEntries) {
    await readDir(dir)
  }
  return files
}

const messageListRef = ref<InstanceType<typeof MessageList> | null>(null)
const chatInputRef = ref<InstanceType<typeof ChatInput> | null>(null)

// Post-render augmentations (ECharts, KaTeX, Mermaid) all watch the same
// MessageList container — placeholders emitted by useMarkdownRenderer get
// upgraded in place after Vue paints the rendered Markdown HTML.
const echartsContainerRef = computed(() => messageListRef.value?.$el as HTMLElement | null)
const { startObserving: startECharts, dispose: disposeECharts } = useEChartsRenderer(echartsContainerRef)
const { startObserving: startKatex, dispose: disposeKatex } = useKatexRenderer(echartsContainerRef)
const { startObserving: startMermaid, dispose: disposeMermaid } = useMermaidRenderer(echartsContainerRef)

// Last-attempt draft, restored into the input box when the SSE error event
// arrives async (sendChatMessage resolves on connect, the error fires later,
// so the catch in handleSendMessage cannot recover input by itself).
const pendingSendDraft = ref<{
  input: string
  attachments: any[]
  knowledgeBases: Array<{ id: string; name: string }>
} | null>(null)

// 使用 useChat composable
const {
  messages,
  isGenerating,
  streamPhase,
  phaseInfo,
  queuedMessage,
  hasQueued,
  queueSize,
  heartbeat,
  compactStatus,
  contextUsage,
  lifecycleStage,
  sendMessage: sendChatMessage,
  stopGeneration: stopChatGeneration,
  cancelQueued,
  reconnectStream: reconnectChatStream,
  resetForNewConversation,
} = useChat({
  baseUrl: appBase(),
  thinkingLevel,
  onStreamEnd: async (meta) => {
    const shouldFinishCanvasCapture = canvasCaptureActive.value
      && (!meta.conversationId || meta.conversationId === currentConversationId.value)
    // Restore the input/attachments if the turn ended in an error and the
    // user hasn't typed something else in the meantime.
    if (meta.reason === 'error' && pendingSendDraft.value) {
      const draft = pendingSendDraft.value
      if (!inputText.value) inputText.value = draft.input
      if (pendingAttachments.value.length === 0) pendingAttachments.value = draft.attachments
      if (selectedKnowledgeBases.value.length === 0) {
        selectedKnowledgeBases.value = draft.knowledgeBases
      }
    }
    if (meta.reason !== 'error') {
      pendingSendDraft.value = null
    }
    // 流结束后刷新会话列表（更新 lastActiveTime / 标题等）
    await loadConversations()
    if (meta.conversationId && meta.conversationId === currentConversationId.value) {
      // Skip DB refresh for awaiting_approval / interrupted / error:
      //  - awaiting_approval / interrupted: avoids overwriting local-only state
      //    or breaking message ordering.
      //  - error: the failed turn (e.g. SSE setup failure like "无权操作该会话")
      //    was never persisted, so refreshing would wipe the user's just-sent
      //    bubble and the failed assistant placeholder, leaving no trace of
      //    the attempt in the chat window.
      if (meta.reason !== 'awaiting_approval'
          && meta.reason !== 'interrupted'
          && meta.reason !== 'error') {
        await refreshCurrentConversationMessages(meta.conversationId)
      }
    }

    // The persisted message refresh above is the most reliable source of the
    // completed answer. Keep Canvas sync enabled until the editor has consumed
    // this final snapshot; disabling it before the refresh could drop the last
    // (or even the whole) answer when streaming mutations were batched.
    if (shouldFinishCanvasCapture) {
      if (canvasSyncAi.value && meta.reason !== 'error') {
        const lastAssistant = messages.value.findLast(message => message.role === 'assistant')
        const finalText = lastAssistant ? canvasMessageText(lastAssistant) : ''
        const candidate = normalizeCanvasMarkdown(finalText)
        if (canvasRevisionActive.value
            && !isSafeCanvasRevision(canvasRevisionBase.value, candidate, canvasRevisionInstruction.value)) {
          canvasCaptureActive.value = false
          canvasSyncAi.value = false
          canvasRevisionActive.value = false
          canvasRevisionBase.value = ''
          canvasRevisionInstruction.value = ''
          canvasAiMarkdown.value = ''
          mcToast.warning('AI 未返回完整修订文档，已保留 Canvas 原文')
          scheduleCanvasSave()
          return
        }
        if (candidate) canvasAiMarkdown.value = candidate
        window.setTimeout(() => {
          canvasCaptureActive.value = false
          canvasSyncAi.value = false
          canvasRevisionActive.value = false
          canvasRevisionBase.value = ''
          canvasRevisionInstruction.value = ''
          scheduleCanvasSave()
        }, 240)
      } else {
        canvasCaptureActive.value = false
        canvasSyncAi.value = false
        canvasRevisionActive.value = false
        canvasRevisionBase.value = ''
        canvasRevisionInstruction.value = ''
        scheduleCanvasSave()
      }
    }
  },
})

function canvasMessageText(message: Message): string {
  if (message.content?.trim()) return message.content.trim()
  const partText = (message.contentParts || [])
    .filter(part => part.type === 'text')
    .map(part => part.text || '')
    .join('\n')
    .trim()
  if (partText) return partText
  const segments = (message as any).metadata?.segments
  if (!Array.isArray(segments)) return ''
  return segments
    .filter((segment: any) => segment.type === 'content' || segment.type === 'text')
    .map((segment: any) => segment.text || segment.content || '')
    .join('')
    .trim()
}

watch(
  () => {
    const lastAssistant = messages.value.findLast(message => message.role === 'assistant')
    return lastAssistant ? `${lastAssistant.id || ''}\u0000${canvasMessageText(lastAssistant)}` : ''
  },
  snapshot => {
    if (!canvasEnabled.value || !canvasCaptureActive.value || !canvasSyncAi.value
        || canvasRevisionActive.value || !snapshot) return
    const separator = snapshot.indexOf('\u0000')
    const text = separator >= 0 ? snapshot.slice(separator + 1) : snapshot
    if (text) canvasAiMarkdown.value = text
  },
)

watch(currentConversationId, conversationId => {
  // Creating the id for a brand-new conversation is part of the active send,
  // not a user-initiated conversation switch. Reloading here would cancel the
  // Canvas capture before the first assistant token arrives.
  if (canvasEnabled.value && !canvasCaptureActive.value) loadCanvasDocument(conversationId)
})

watch(conversations, () => {
  if (!canvasEnabled.value || !currentConversationId.value) return
  if (!conversations.value.some(item => item.conversationId === currentConversationId.value)) return
  // The first completed turn promoted the local draft into a real conversation.
  // Persist it under the durable conversation id from this point onward, then
  // clear the shared pre-send slot so the next new chat starts with a blank Canvas.
  persistCanvasDocument()
  localStorage.removeItem(canvasStorageKey(''))
})

watch([canvasHtml, canvasTitle], () => {
  if (canvasEnabled.value) scheduleCanvasSave()
})

// ============ 计算属性 ============
const currentAgent = computed(() => agents.value.find(a => String(a.id) === String(selectedAgentId.value)))

// Per-conversation last-viewed timestamp store (localStorage-backed, MVP).
// Keyed by conversationId. Updated when the user opens a conversation; the
// sidebar reads it (ConversationSidebar.hasUnread) to render the accent dot.
// Will move to a server-side table once we want cross-device read state.
const VIEWED_KEY_PREFIX = 'mc-conv-viewed:'
function markConversationViewed(conversationId: string | undefined, lastActiveTime?: string) {
  if (!conversationId) return
  const ts = lastActiveTime ? new Date(lastActiveTime).getTime() : Date.now()
  try {
    localStorage.setItem(VIEWED_KEY_PREFIX + conversationId, String(ts))
  } catch {
    // localStorage full / disabled — degrade silently; dot just stays on.
  }
}

const currentRuntimeModel = computed(() => {
  // Bind to the per-conversation active model — the same source the model
  // selector reads — so the indicator updates the instant the user switches.
  // Reading the global defaultModel here left the indicator frozen on the
  // default while the selector moved.
  const providerId = activeModels.value?.activeLlm?.providerId
  const modelName = activeModels.value?.activeLlm?.model
  if (providerId && modelName) {
    const provider = providers.value.find((p) => p.id === providerId)
    const all = provider ? [...(provider.models || []), ...(provider.extraModels || [])] : []
    const hit = all.find((m) => m.id === modelName || m.name === modelName)
    if (hit) return `${hit.name || hit.id} (${hit.id})`
    // Viewer-level users get an empty providers list — resolve via /models/enabled.
    const em = enabledModels.value.find(
      (m) => m.provider === providerId && (m.modelName === modelName || m.name === modelName)
    )
    if (em) return em.name ? `${em.name} (${em.modelName})` : em.modelName
    return modelName
  }
  // No active model resolved yet — fall back to the global default, then the agent.
  if (defaultModel.value?.name && defaultModel.value?.modelName) {
    return `${defaultModel.value.name} (${defaultModel.value.modelName})`
  }
  return currentAgent.value?.modelName || 'default'
})

/**
 * RFC-049 PR-1-UI: whether the active runtime model supports <em>any</em> form
 * of deep thinking (OpenAI reasoning_effort / Kimi native / DeepSeek-Reasoner
 * native / Anthropic extended thinking). Drives the enable/disable state of
 * the thinking-depth toggle in ChatInput.
 *
 * Reads the broad capability (`supportsThinking`) from ProviderModelInfo,
 * populated server-side in ModelInfoDTO. The narrow `supportsReasoningEffort`
 * only covers OpenAI gpt-5/o1/o3/o4 and would wrongly gray out Kimi K2.x,
 * DeepSeek-Reasoner, and Claude — all of which legitimately support thinking.
 */
const currentModelSupportsThinking = computed<boolean>(() => {
  const providerId = activeModels.value?.activeLlm?.providerId
  const modelName = activeModels.value?.activeLlm?.model
  if (!providerId || !modelName) return false
  const provider = modelSelectorProviders.value.find((p) => p.id === providerId)
  if (!provider) return false
  const all = [...(provider.models || []), ...(provider.extraModels || [])]
  const hit = all.find((m) => m.id === modelName || m.name === modelName)
  return Boolean(hit?.supportsThinking)
})

const userInitial = computed(() => (localStorage.getItem('nickname') || localStorage.getItem('username') || 'U').charAt(0).toUpperCase())

const activeModelValue = computed(() => {
  const providerId = activeModels.value?.activeLlm?.providerId
  const model = activeModels.value?.activeLlm?.model
  return providerId && model ? `${providerId}::${model}` : ''
})

const activeModelLabel = computed(() => {
  if (!activeModelValue.value) return ''
  const match = eligibleModels.value.find(m => m.value === activeModelValue.value)
  if (match?.label) return match.label
  // Viewer-level users have an empty providers list (admin-only endpoint), so
  // eligibleModels is empty even when there IS an active model. Fall back to
  // the viewer-readable /models/enabled list to resolve a display name —
  // otherwise the trigger button would read "配置模型" forever.
  const providerId = activeModels.value?.activeLlm?.providerId
  const modelName = activeModels.value?.activeLlm?.model
  if (!providerId || !modelName) return ''
  const hit = enabledModels.value.find(m =>
    m.provider === providerId && (m.modelName === modelName || m.name === modelName))
  const modelLabel = hit?.name && hit.name !== hit.modelName
    ? `${hit.name} (${hit.modelName})`
    : hit?.modelName || modelName
  const providerLabel = providers.value.find(p => p.id === providerId)?.name || providerId
  return `${modelLabel} / ${providerLabel}`
})

const activeProvider = computed(() => {
  const providerId = activeModels.value?.activeLlm?.providerId
  return providerId ? providers.value.find((provider) => provider.id === providerId) || null : null
})

// Issue #81: liveness-aware popup state machine. modelPromptKind picks one of
// six branches; modelPromptText derives title + desc; primaryActionLabel +
// handlePrimaryAction map to the suggestedAction the backend computed.
type ModelPromptKind = 'no-active' | 'unconfigured' | 'removed' | 'cooldown' | 'unprobed' | 'no-models'

const modelPromptKind = computed<ModelPromptKind>(() => {
  if (!activeModels.value?.activeLlm?.providerId) return 'no-active'
  const p = activeProvider.value
  if (!p) return 'no-active'
  switch (p.liveness) {
    case 'UNCONFIGURED': return 'unconfigured'
    case 'REMOVED':      return 'removed'
    case 'COOLDOWN':     return 'cooldown'
    case 'UNPROBED':     return 'unprobed'
    case 'LIVE':         return 'no-models'
    default:             return 'no-active'
  }
})

const hintText = computed(() => {
  const p = activeProvider.value
  if (!p?.suggestedActionHintKey) return ''
  return t(p.suggestedActionHintKey, (p.suggestedActionHintArgs || {}) as Record<string, unknown>)
})

const modelPromptText = computed<{ title: string; desc: string }>(() => {
  const p = activeProvider.value
  if (catalogFailed.value) return { title: t('chat.loadModelFailed'), desc: '' }
  switch (modelPromptKind.value) {
    case 'no-active':
      return { title: t('chat.prompt.noActive.title'), desc: t('chat.prompt.noActive.desc') }
    case 'unconfigured':
      return {
        title: t('chat.prompt.unconfigured.title', { name: p?.name || '' }),
        desc:  t('chat.prompt.unconfigured.desc', { fields: p?.missingFields || '', hint: hintText.value }),
      }
    case 'removed':
      return {
        title: t('chat.prompt.removed.title', { name: p?.name || '' }),
        desc:  p?.unavailableReason || t('chat.prompt.removed.descFallback'),
      }
    case 'cooldown':
      return {
        title: t('chat.prompt.cooldown.title', { name: p?.name || '' }),
        desc:  t('chat.prompt.cooldown.desc', {
          seconds: Math.max(1, Math.ceil((p?.cooldownRemainingMs || 0) / 1000)),
        }),
      }
    case 'unprobed':
      return { title: t('chat.prompt.unprobed.title'), desc: t('chat.prompt.unprobed.desc') }
    case 'no-models':
      return {
        title: t('chat.prompt.noModels.title', { name: p?.name || '' }),
        desc:  t('chat.prompt.noModels.desc'),
      }
    default:
      return { title: t('chat.prompt.noActive.title'), desc: t('chat.prompt.noActive.desc') }
  }
})

const primaryActionLabel = computed(() => {
  const action = activeProvider.value?.suggestedAction || 'configure_required_fields'
  switch (action) {
    case 'fill_base_url':              return t('chat.promptAction.fillBaseUrl')
    case 'fill_api_key':               return t('chat.promptAction.fillApiKey')
    case 'start_oauth':                return t('chat.promptAction.startOAuth')
    case 'test_connection':            return t('chat.promptAction.testConnection')
    case 'pull_model':                 return t('chat.promptAction.pullModel')
    case 'wait_cooldown':              return t('chat.promptAction.waitCooldown')
    case 'reprobe':                    return t('chat.promptAction.reprobe')
    case 'configure_required_fields':
    default:                           return t('chat.goToModelSettings')
  }
})

function handlePrimaryAction() {
  goToModelSettings(activeProvider.value?.id)
}

/** First eligible model that is NOT the active one — what the secondary button switches to. */
const bestSwitchTarget = computed<{ value: string; label: string } | null>(() => {
  for (const m of eligibleModels.value) {
    if (m.value !== activeModelValue.value) return m
  }
  return null
})

/** First LIVE provider name — used by RecoverableModelBanner. */
const bestFallbackName = computed<string>(() => {
  const target = bestSwitchTarget.value
  if (!target) return ''
  const [providerId] = target.value.split('::')
  return providers.value.find(p => p.id === providerId)?.name || ''
})

function switchToBestTarget() {
  const t = bestSwitchTarget.value
  if (t) selectModel(t.value)
}

function onModelSelectorFix(provider: { id: string }) {
  goToModelSettings(provider.id)
}

const availableProviders = computed(() =>
  modelSelectorProviders.value.filter((p) => p.available && [...(p.models || []), ...(p.extraModels || [])].length > 0)
)

const modelSelectorProviders = computed<ProviderInfo[]>(() => providers.value)

const eligibleModels = computed(() => {
  return availableProviders.value.flatMap((provider) => {
    const allModels = [...(provider.models || []), ...(provider.extraModels || [])]
    return allModels.map((model) => ({
      value: `${provider.id}::${model.id}`,
      label: `${model.name || model.id} / ${provider.name || provider.id}`,
    }))
  })
})

// ============ 生命周期 ============
// Global shortcuts (Ctrl+K agents, Ctrl+N new chat) live in MainLayout so they
// work from any page; this view reacts to the dispatched event when mounted.
function handleChatShortcut(e: Event) {
  const action = (e as CustomEvent).detail as 'newChat' | undefined
  if (action === 'newChat') {
    newConversation()
    nextTick(() => chatInputRef.value?.focus?.())
  }
}

// Cross-page hand-off from MainLayout's global shortcuts: read once on mount
// (before loadAgents triggers syncRouteState, which would wipe the action key)
// and apply after agents are loaded so the dropdown actually has something to show.
let pendingRouteAction: 'newChat' | '' = ''
let pendingToolPrompt = ''

function captureRouteAction() {
  const action = route.query.action
  if (action === 'newChat') {
    pendingRouteAction = action
  }
  const toolPrompt = route.query.toolPrompt
  if (typeof toolPrompt === 'string' && toolPrompt.trim()) {
    pendingToolPrompt = toolPrompt
  }
}

function applyPendingRouteAction() {
  const action = pendingRouteAction
  pendingRouteAction = ''
  if (action === 'newChat') {
    newConversation()
    nextTick(() => chatInputRef.value?.focus?.())
  }
}

function applyPendingToolPrompt() {
  const prompt = pendingToolPrompt.trim()
  pendingToolPrompt = ''
  if (!prompt) return
  if (messages.value.length > 0) {
    newConversation()
  }
  inputText.value = prompt
  nextTick(() => chatInputRef.value?.focus?.())
}

// 轮询定时器：让 ChatConsole 能实时感知外部渠道（WeChat/DingTalk/…）推进来的新消息，
// 无需 F5 即可看到侧栏列表更新和选中会话的消息/流状态。
let activityPollTimer: number | null = null
// Reentrancy guard: setInterval fires every ACTIVITY_POLL_MS regardless of
// whether the previous async pollActivity has finished. If one cycle runs long
// (slow reconnectStream / sluggish backend), unguarded ticks stack up and run
// concurrently, multiplying in-flight requests. This flag keeps one cycle at a
// time — late ticks become no-ops until the running cycle returns.
let activityPolling = false
const ACTIVITY_POLL_MS = 4000

// Cron progress placeholder: when a cron job is mid-run on the currently
// visible conversation (tasks_<wsId> / cron_<id>) the assistant bubble only
// appears after T2 commits, which can be 1–5 minutes for tool-heavy ReAct
// loops. activeCronRuns is filled by the same pollActivity tick so the user
// sees a "executing…" placeholder instead of staring at a blank screen.
interface ActiveCronRun {
  runId: number | string
  jobId: number | string
  jobName?: string
  triggerType?: string
  conversationId?: string
  startedAt?: string
}
const activeCronRuns = ref<ActiveCronRun[]>([])
function isCronConversation(cid: string | null | undefined): boolean {
  return !!cid && (cid.startsWith('tasks_') || cid.startsWith('cron_'))
}
// True when a conversation id was minted client-side for a brand-new chat
// the user hasn't sent anything in yet, so the backend has never persisted
// (and therefore can't "own") it. Every per-conversation endpoint called with
// such an id is rejected with 403 "无权访问该会话" — the status/messages poller
// and the goal loader both skip the request entirely for these ids instead of
// spamming the console with ownership errors.
//
// Conservative by construction: an id counts as ephemeral only when it is
// absent from BOTH the loaded conversation list AND the local message buffer,
// so a freshly-persisted conversation is never mistaken for one. At worst a
// single stray 403 slips through during the persist race, which the leaf
// callers swallow.
function isEphemeralConversation(cid: string | null | undefined): boolean {
  if (!cid) return true
  // Server-managed virtual conversations (cron / scheduled tasks) always exist.
  if (cid.startsWith('tasks_') || cid.startsWith('cron_')) return false
  if (conversations.value.some((c) => c.conversationId === cid)) return false
  return !messages.value.some((m: any) => m.conversationId === cid)
}
async function refreshActiveCronRuns(cid: string) {
  if (!isCronConversation(cid)) {
    activeCronRuns.value = []
    return
  }
  try {
    const res: any = await cronJobApi.activeRuns(cid)
    if (currentConversationId.value !== cid) return
    const next: ActiveCronRun[] = res?.data ?? []
    const wasRunning = activeCronRuns.value.length > 0
    activeCronRuns.value = next
    // Transition from "had runs" to "no runs" → assistant bubble was just
    // persisted by T2; fetch messages so it shows up without waiting for the
    // next pollActivity tick to align.
    if (wasRunning && next.length === 0) {
      await refreshCurrentConversationMessages(cid)
    }
  } catch {
    // Network blip — keep the previous state, next tick will retry.
  }
}
// Reactive ticker so the elapsed label updates without depending on a poll.
const elapsedNow = ref(Date.now())
let elapsedTickTimer: number | null = null
function elapsedLabel(startedAt?: string): string {
  if (!startedAt) return ''
  const ms = elapsedNow.value - new Date(startedAt).getTime()
  if (ms < 0 || !Number.isFinite(ms)) return ''
  const sec = Math.floor(ms / 1000)
  if (sec < 60) return `${sec}s`
  const min = Math.floor(sec / 60)
  const rem = sec % 60
  return `${min}m${rem > 0 ? rem + 's' : ''}`
}

/**
 * 判断当前消息列表的末尾是不是一条"本地仅有的失败气泡"。
 * 典型场景：SSE setup 阶段就抛错（如"无权操作该会话"），
 * 这次 turn 的 user / assistant 消息从未持久化进 DB。
 * 数据库快照不知道它们存在，pollActivity 的对齐会把它们冲掉。
 *
 * 识别条件：末尾 assistant 状态为 failed、带 errorInfo、且 id 不是 DB 数值 id（client uuid）。
 */
function hasLocalOnlyFailedTail(): boolean {
  const last = messages.value[messages.value.length - 1] as any
  if (!last || last.role !== 'assistant') return false
  if (last.status !== 'failed') return false
  if (!last.errorInfo) return false
  return !/^\d+$/.test(String(last.id))
}

async function pollActivity() {
  // 页面不可见时不轮询，避免切到别的标签还在空耗
  if (typeof document !== 'undefined' && document.hidden) return
  // Skip when the previous cycle is still running so slow polls can't stack.
  if (activityPolling) return
  activityPolling = true
  try {
    try {
      await loadConversations()
      reconcileCurrentConversation()
    } catch {
      // 静默失败，下一轮再试
    }
    // 自己没在生成时才刷新当前选中会话的消息 + 探测是否该接入流。
    // 跳过尚未落库的临时会话(新建空会话、还没发消息):后端查不到会话行,
    // getStatus / listMessages 一律 403,4s 轮询会把 console 刷爆(见 issue #408)。
    if (currentConversationId.value
        && !isGenerating.value
        && streamPhase.value !== 'awaiting_approval'
        && !isEphemeralConversation(currentConversationId.value)) {
      const cid = currentConversationId.value
      try {
        const statusRes: any = await conversationApi.getStatus(cid)
        if (currentConversationId.value !== cid) return
        const running = statusRes?.data?.streamStatus === 'running'
        if (running) {
          // 外部渠道正在跑：
          // 1. 先从 DB 拉消息，把刚插入的 user 消息（"你在干什么"之类）带进来，
          //    否则只接入流的话前端只能看到 assistant content_delta，看不到用户问题。
          // 2. 再接入流，让后续 content_delta 实时累积到 assistant 气泡。
          await refreshCurrentConversationMessages(cid)
          if (currentConversationId.value !== cid || isGenerating.value) return
          await reconnectStream(cid)
        } else if (!hasLocalOnlyFailedTail()) {
          // 不在跑：从 DB 对齐消息（新 user 消息 / 刚落库 assistant 会合并进来）。
          // 但若末尾是本地失败气泡（SSE setup 失败一类，后端从未持久化过），
          // 就跳过对齐 —— 不然这次的 user/失败 assistant 会被 DB 快照覆盖掉，
          // 用户除了上面的 toast 看不到任何痕迹。
          await refreshCurrentConversationMessages(cid)
        }
      } catch {
        // 忽略探测失败
      }
      // Cron progress placeholder — independent of streamStatus because cron
      // runs use the non-streaming chat() path, so streamStatus stays idle.
      await refreshActiveCronRuns(cid)
    }
  } finally {
    activityPolling = false
  }
}

onMounted(async () => {
  void portalToolsStore.load().catch(() => mcToast.error('快捷工具加载失败，请刷新后重试'))
  captureRouteAction()
  window.addEventListener('mc:chat-shortcut', handleChatShortcut)
  window.addEventListener('mc:open-chat-wiki', handleOpenChatWiki)
  document.addEventListener('click', handleCodeCopy)
  startECharts()
  startKatex()
  startMermaid()
  await Promise.all([loadAgents(), loadModelState(), loadConversations()])
  await hydrateStateFromRoute()
  // currentConversationId can legitimately remain empty for a pre-send draft,
  // in which case its watcher never fires. Hydrate the stable Canvas draft
  // explicitly after route/conversation initialization.
  if (canvasEnabled.value) loadCanvasDocument()
  applyPendingRouteAction()
  applyPendingToolPrompt()
  activityPollTimer = window.setInterval(pollActivity, ACTIVITY_POLL_MS)
  elapsedTickTimer = window.setInterval(() => {
    if (activeCronRuns.value.length > 0) elapsedNow.value = Date.now()
  }, 1000)
})

onBeforeUnmount(() => {
  if (canvasSaveTimer) clearTimeout(canvasSaveTimer)
  if (canvasEnabled.value) persistCanvasDocument()
  window.removeEventListener('mc:chat-shortcut', handleChatShortcut)
  window.removeEventListener('mc:open-chat-wiki', handleOpenChatWiki)
  document.removeEventListener('click', handleCodeCopy)
  disposeECharts()
  disposeKatex()
  disposeMermaid()
  if (activityPollTimer !== null) {
    clearInterval(activityPollTimer)
    activityPollTimer = null
  }
  if (elapsedTickTimer !== null) {
    clearInterval(elapsedTickTimer)
    elapsedTickTimer = null
  }
  // Switching tabs / route changes / mouse-detach unmount this component, but the
  // backend agent should keep running so the user can reconnect later. Use
  // resetForNewConversation (front-end SSE disconnect only) instead of
  // stopChatGeneration which would POST /stop and abort the in-flight turn.
  resetForNewConversation()
  // 释放所有附件的 ObjectURL，防止内存泄漏
  revokeAllPreviewUrls()
})

onDeactivated(() => {
  if (canvasSaveTimer) clearTimeout(canvasSaveTimer)
  if (canvasEnabled.value) persistCanvasDocument()
  if (activityPollTimer !== null) {
    clearInterval(activityPollTimer)
    activityPollTimer = null
  }
  if (elapsedTickTimer !== null) {
    clearInterval(elapsedTickTimer)
    elapsedTickTimer = null
  }
  document.removeEventListener('click', handleCodeCopy)
  disposeECharts()
  disposeKatex()
  disposeMermaid()
  revokeAllPreviewUrls()
  resetForNewConversation()
})

onActivated(async () => {
  void portalToolsStore.load().catch(() => {})
  document.addEventListener('click', handleCodeCopy)
  startECharts()
  startKatex()
  startMermaid()
  activityPollTimer = window.setInterval(pollActivity, ACTIVITY_POLL_MS)
  elapsedTickTimer = window.setInterval(() => {
    if (activeCronRuns.value.length > 0) elapsedNow.value = Date.now()
  }, 1000)
  // 登出已改为 window.location.href（刷新页面），所以切回时不会有跨用户残留
  if (currentConversationId.value && !isEphemeralConversation(currentConversationId.value)) {
    try {
      const statusRes: any = await conversationApi.getStatus(currentConversationId.value)
      if (currentConversationId.value && statusRes.data?.streamStatus === 'running') {
        await reconnectStream(currentConversationId.value)
      }
    } catch {
      // 忽略
    }
  }
})

watch(() => route.query, () => {
  // If a fresh action arrives (e.g. user re-fires Ctrl+K via the URL while
  // the view is already alive), pick it up immediately.
  captureRouteAction()
  if (pendingRouteAction) applyPendingRouteAction()
  void hydrateStateFromRoute()
  applyPendingToolPrompt()
})

watch([selectedAgentId, currentConversationId], () => {
  syncRouteState()
})

// Refetch agent capabilities (modalities + sidecar config) on agent change so
// the multimodal routing hint above the input box can react synchronously when
// the user attaches an image / video.
watch(selectedAgentId, async (id) => {
  if (!id) { agentCapabilities.value = null; return }
  try {
    const res: any = await agentApi.getCapabilities(id)
    agentCapabilities.value = res.data || null
  } catch {
    agentCapabilities.value = null
  }
}, { immediate: true })

// ============ 方法 ============
async function loadAgents() {
  try {
    // The product exposes one canonical assistant. Keep legacy agent rows in
    // the database for old conversations and workflow references, but never
    // surface them as alternate chat personas.
    const res: any = await agentApi.list({ enabled: true })
    agents.value = onlyDefaultAgent(res.data || [])
    if (agents.value.length > 0) cachedAgents = [...agents.value]
    // The simplified UI has no employee picker. Every chat, including legacy
    // URLs that still carry an old agentId, must resolve to the canonical
    // assistant automatically.
    selectedAgentId.value = agents.value[0]?.id || ''
  } catch (e) {
    mcToast.error(t('chat.loadAgentsFailed'))
  }
}

const { refresh: loadModelState, loading: catalogLoading, failed: catalogFailed } = useChatCatalogRefresh(
  async signal => (await modelApi.getChatCatalog(signal)).data as ChatModelCatalog,
  catalog => {
    providers.value = chatCatalogProviders(catalog)
    enabledModels.value = catalog.models
    defaultModel.value = catalog.defaultModel
    const global = catalog.defaultModel
    globalDefaultModel.value = global ? { providerId: global.provider, model: global.modelName } : null
    const active = activeModels.value?.activeLlm
    if (!catalogHasModel(catalog.models, active?.providerId, active?.model)) {
      activeModels.value = globalDefaultModel.value ? { activeLlm: { ...globalDefaultModel.value } } : null
    }
    recomputePromptFlags()
  },
  () => (blockingPrompt.value && providers.value.length > 0) || recoverablePrompt.value,
  () => {
    blockingPrompt.value = true
    mcToast.error(t('chat.loadModelFailed'))
  },
)

/**
 * Issue #81 v2 R2: derive blocking / recoverable prompt flags from the current
 * providers + active model snapshot. Called from loadModelState after every
 * /providers refresh, and from a watcher when the user switches model. The
 * runtime fallback chain in NodeStreamingChatHelper picks the first LIVE
 * provider regardless of which one is "active", so as long as ANY provider is
 * LIVE we should NOT block — we just hint with a banner.
 */
function recomputePromptFlags() {
  const active = activeModels.value?.activeLlm
  if (!active?.providerId || !active?.model) {
    blockingPrompt.value = true
    recoverablePrompt.value = false
    recoverableDismissed.value = false
    return
  }
  const activeProvider = providers.value.find(p => p.id === active.providerId)
  if (activeProvider?.liveness === 'LIVE'
      && catalogHasModel(enabledModels.value, active.providerId, active.model)) {
    blockingPrompt.value = false
    recoverablePrompt.value = false
    recoverableDismissed.value = false
    return
  }
  const anyUsable = providers.value.some(p =>
    p.liveness === 'LIVE'
    && ((p.models?.length || 0) + (p.extraModels?.length || 0)) > 0)
  blockingPrompt.value = !anyUsable
  recoverablePrompt.value = anyUsable && !recoverableDismissed.value
}

// Issue #81 v2 R2: keep blocking/recoverable in sync with the providers list
// and the active model selection without forcing every mutation site to call
// recomputePromptFlags() manually.
watch([providers, activeModels], recomputePromptFlags, { deep: true })

async function loadConversations() {
  try {
    const res: any = await conversationApi.list()
    // The workspace bootstrap creates a hidden system conversation for cron
    // output (tasks_{workspaceId}). Keep recording task results there, but do
    // not expose that internal channel in the regular chat sidebar yet.
    conversations.value = (res.data || []).filter((conversation: Conversation) =>
      !String(conversation.conversationId || '').startsWith('tasks_'),
    )
  } catch (e) {
    mcToast.error(t('chat.loadConversationsFailed'))
  }
}

async function refreshCurrentConversationMessages(conversationId: string) {
  if (!conversationId) return
  if (isGenerating.value) return
  if (streamPhase.value === 'awaiting_approval') return
  try {
    const res: any = await conversationApi.listMessages(conversationId)
    // Stale guard：await 返回后确认仍是当前会话
    if (currentConversationId.value !== conversationId) return
    // 二次 isGenerating 检查：如果 await 期间用户已发新消息，不覆盖本地状态
    if (isGenerating.value) return
    const fetched = extractMessages(res).messages.map((msg: Message) => normalizeMessage(msg))
    // 严格过滤：只保留 conversationId 完全匹配的本地消息，orphan（空 conversationId）直接丢弃
    const currentMessages = messages.value.filter(
      (m: any) => m.conversationId === conversationId
    )
    messages.value = reconcileMessages(currentMessages, fetched)
  } catch (e) {
    console.warn('[ChatConsole] Failed to refresh current conversation messages:', e)
  }
}

async function hydrateStateFromRoute() {
  let agentId = route.query.agentId ? String(route.query.agentId) : ''
  let conversationId = String(route.query.conversationId || '')

  // The URL can outlive its workspace: switching workspaces remounts this view
  // (via the router-view key) but keeps the query string, so agentId /
  // conversationId may still point at entities of the previous workspace. An
  // agentId missing from the workspace-scoped agent list is such a leftover —
  // drop it so the default-select below picks a real employee instead of the
  // picker rendering the unresolvable raw id.
  if (agentId && agents.value.length > 0 && !agents.value.some(a => String(a.id) === agentId)) {
    agentId = ''
    // Only follow the paired conversationId when it resolves locally (e.g. a
    // Sessions-page jump within this workspace); otherwise it is equally stale
    // and would attach the fallback agent to a foreign conversation.
    if (!conversations.value.some(conv => conv.conversationId === conversationId)) {
      conversationId = ''
    }
  }

  if (agentId && agentId !== String(selectedAgentId.value)) {
    selectedAgentId.value = agentId
  }

  if (conversationId && conversationId !== currentConversationId.value) {
    const matchedConversation = conversations.value.find(conv => conv.conversationId === conversationId)
    if (matchedConversation) {
      await selectConversation(matchedConversation)
    } else {
      // 会话不在已加载列表中（可能来自 Sessions 页面跳转），尝试加载消息
      currentConversationId.value = conversationId
      messages.value = []
      try {
        const res: any = await conversationApi.listMessages(conversationId)
        if (currentConversationId.value !== conversationId) return
      messages.value = extractMessages(res).messages.map((msg: Message) => normalizeMessage(msg, true))
      } catch {
        // 消息加载失败，保持空
      }
      try {
        if (currentConversationId.value !== conversationId) return
        const statusRes: any = await conversationApi.getStatus(conversationId)
        if (currentConversationId.value === conversationId && statusRes.data?.streamStatus === 'running') {
          await reconnectStream(conversationId)
        }
      } catch {
        // 忽略
      }
    }
  }

  // 如果仍然没选中 agent，默认选第一个
  if (!selectedAgentId.value && agents.value.length > 0) {
    selectedAgentId.value = agents.value[0].id
  }
}

function syncRouteState() {
  const query: Record<string, string> = {}
  if (selectedAgentId.value) query.agentId = String(selectedAgentId.value)
  if (currentConversationId.value) query.conversationId = currentConversationId.value
  router.replace({ path: '/chat', query })
}

async function selectConversation(conv: Conversation) {
  workspaceView.value = 'chat'
  if (isMobile.value) convPanelOpen.value = false
  // 切换到不同会话：只清理本地 UI/SSE（resetForNewConversation 会 stream.disconnect + 清变量），
  // 但不 POST /chat/{A}/stop —— 让 A 的后台 agent run 跑到完成。
  // 用户之后回到 A：pollActivity / selectConversation 的 /status 探测会自动 reconnect 接回实时流；
  // 若 A 已完成，refreshCurrentConversationMessages 会从 DB 拉完整结果。
  // 点同一个会话则完全不 reset，避免打断正在观察的流。
  const switchingAway = currentConversationId.value !== conv.conversationId
  if (switchingAway) {
    resetForNewConversation()
    selectedKnowledgeBases.value = []
    messageListRef.value?.resetScrollLock()
  }
  currentConversationId.value = conv.conversationId
  // Legacy conversations may reference employees that the simplified product
  // no longer exposes. Always continue them with the canonical assistant.
  selectedAgentId.value = agents.value[0]?.id || ''
  // Restore this conversation's pinned model into the selector.
  applyConversationModel(conv)
  // Reset cron placeholder state up front; the immediate fetch below repopulates
  // it for cron conversations so the user doesn't wait up to 4s for the next tick.
  activeCronRuns.value = []
  if (isCronConversation(conv.conversationId)) {
    void refreshActiveCronRuns(conv.conversationId)
  }
  // Mark as read when opened — clears the unread dot on tasks_<wsId> after
  // the user actually visits the cron output. localStorage-only for MVP;
  // server-side last-viewed table is a future enhancement.
  markConversationViewed(conv.conversationId, conv.lastActiveTime)
  const requestedConvId = conv.conversationId
  try {
    const res: any = await conversationApi.listMessages(requestedConvId)
    // Stale guard：await 返回后确认仍是当前会话，否则丢弃
    if (currentConversationId.value !== requestedConvId) return
    // 点同一个会话时，若已有 SSE 在跑就不要覆盖本地消息状态
    if (switchingAway || !isGenerating.value) {
      const convRunning = conv.streamStatus === 'running'
      messages.value = extractMessages(res).messages.map((msg: Message) => normalizeMessage(msg, convRunning))
    }

    // Hydrate pending approvals：恢复刷新后丢失的审批卡片（RFC-067 §4.9）
    //
    // Two-way reconciliation between the server's pending list and each
    // message's metadata.pendingApproval:
    //   1. Forward — server pending → align onto the message that already
    //      carries the same pendingId (so multi-pending convs don't have
    //      every banner overwrite the same row); fallback to last assistant
    //      only when no message has that id yet.
    //   2. Reverse — local message metadata still says pending_approval but
    //      the server no longer lists that pendingId → flip to 'expired'
    //      locally. This closes the GC/timeout loop without requiring an
    //      extra server-side broadcast: the next refresh sees a clean state.
    try {
      const approvalRes: any = await chatApi.getPendingApprovals(requestedConvId)
      if (currentConversationId.value !== requestedConvId) return
      const pendingApprovals: any[] = approvalRes.data || []

      // Index existing messages by their embedded pendingId (assistant only).
      const indexById = new Map<string, Message>()
      for (const m of messages.value) {
        if (m.role !== 'assistant') continue
        const pid = (m as any).metadata?.pendingApproval?.pendingId
        if (typeof pid === 'string' && pid) indexById.set(pid, m)
      }

      // Forward direction: align server-known pending onto its owning message.
      for (const pa of pendingApprovals) {
        const enriched = {
          pendingId: pa.pendingId,
          toolName: pa.toolName,
          arguments: pa.toolArguments,
          reason: pa.reason,
          status: 'pending_approval' as const,
          findings: pa.findingsJson ? JSON.parse(pa.findingsJson) : undefined,
          maxSeverity: pa.maxSeverity || undefined,
          summary: pa.summary || undefined,
        }
        const target = indexById.get(pa.pendingId)
        if (target) {
          (target as any).metadata = {
            ...(target as any).metadata,
            currentPhase: 'awaiting_approval',
            pendingApproval: enriched,
          }
        } else {
          // Fallback: no message in the loaded history claims this pendingId
          // (typical when the assistant message hasn't been persisted yet —
          // e.g., approval fired before doOnComplete). Append to the last
          // assistant; same as pre-RFC behavior, but logged so a regression
          // where multiple unmatched pendings collide is observable.
          const assistantMessages = messages.value.filter(m => m.role === 'assistant')
          const lastAssistant = assistantMessages[assistantMessages.length - 1]
          if (lastAssistant) {
            console.warn('[hydrate] pendingId %s has no owning message — falling back to last assistant', pa.pendingId)
            ;(lastAssistant as any).metadata = {
              ...(lastAssistant as any).metadata,
              currentPhase: 'awaiting_approval',
              pendingApproval: enriched,
            }
          }
        }
      }

      // Reverse direction: any local pending_approval whose pendingId is not
      // in the server's list got resolved (timeout / consume) without a UI
      // event — flip to expired so MessageBubble hides the banner.
      const serverIds = new Set<string>(pendingApprovals.map((p: any) => p.pendingId))
      for (const m of messages.value) {
        if (m.role !== 'assistant') continue
        const meta = (m as any).metadata
        const local = meta?.pendingApproval
        if (local?.status === 'pending_approval'
            && local.pendingId
            && !serverIds.has(local.pendingId)) {
          (m as any).metadata = {
            ...meta,
            pendingApproval: { ...local, status: 'expired' },
          }
        }
      }
    } catch {
      // hydration 失败不影响正常使用
    }

    // 决定是否重连 SSE：
    // - 快照 streamStatus==='running' → 直接重连
    // - 否则探测实时状态（兜底处理：渠道消息进入后侧栏快照未刷新时，仍能接入运行中的流）
    let shouldReconnect = conv.streamStatus === 'running'
    if (!shouldReconnect) {
      try {
        const statusRes: any = await conversationApi.getStatus(requestedConvId)
        if (currentConversationId.value !== requestedConvId) return
        shouldReconnect = statusRes?.data?.streamStatus === 'running'
      } catch {
        // 探测失败不阻断主流程
      }
    }
    if (currentConversationId.value === requestedConvId && shouldReconnect) {
      await reconnectStream(requestedConvId)
    }
  } catch (e) {
    mcToast.error(t('chat.loadMessagesFailed'))
  }
}

function newConversation() {
  workspaceView.value = 'chat'
  // Creating a new chat is just local navigation. Keep any previous backend
  // run alive so the user can return and reconnect to it later.
  resetForNewConversation()
  selectedKnowledgeBases.value = []
  selectedAgentId.value = agents.value[0]?.id || ''
  currentConversationId.value = `conv_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`
  messages.value = []
  // A fresh conversation starts on the global default model.
  applyConversationModel()
}

// The sidebar performs the delete API call(s) and emits the removed ids.
// Drop them from the local list and reset the chat area if the conversation
// currently open was among those deleted.
function onConversationsDeleted(ids: string[]) {
  conversations.value = conversations.value.filter(c => !ids.includes(c.conversationId))
  if (ids.includes(currentConversationId.value)) {
    resetStreamingState()
    messages.value = []
    currentConversationId.value = ''
  }
}

async function clearMessages() {
  if (!currentConversationId.value) return
  try {
    resetStreamingState()
    await conversationApi.clearMessages(currentConversationId.value)
    messages.value = []
  } catch {
    messages.value = []
  }
}

// onModelChange removed — replaced by selectModel()

function goToModelSettings(providerId?: string) {
  // Issue #81: when called with a providerId (e.g. from the unhealthy popup or
  // ModelSelector's Fix button), pass it as a query param so a follow-up PR can
  // scroll/focus the right card on the settings page. Today the consumer just
  // ignores it; harmless meanwhile.
  router.push({ path: '/settings/models', query: providerId ? { focus: providerId } : {} })
}

// ============ 计算属性：是否有待审批 ============
const hasPendingApproval = computed(() => {
  return messages.value.some(
    m => m.role === 'assistant' && (m as any).metadata?.pendingApproval?.status === 'pending_approval'
  )
})

// 当前待审批的那条数据（传给 ChatInput 用于渲染审批栏）
const activePendingApproval = computed(() => {
  const msg = messages.value.findLast(
    m => m.role === 'assistant' && (m as any).metadata?.pendingApproval?.status === 'pending_approval'
  )
  return (msg as any)?.metadata?.pendingApproval ?? null
})

// 当前工具调用数
const toolCallCount = computed(() => {
  const lastMsg = messages.value.findLast(m => m.role === 'assistant')
  return lastMsg?.metadata?.toolCalls?.length ?? 0
})

// 当前正在执行的工具名称
const currentRunningToolName = computed(() => {
  if (!isGenerating.value) return ''
  const lastMsg = messages.value.findLast(m => m.role === 'assistant')
  const metadata = lastMsg?.metadata
  if (metadata?.runningToolName) return metadata.runningToolName
  const runningTool = metadata?.toolCalls?.findLast((tc: any) => tc.status === 'running')
  return runningTool?.name || heartbeat.value?.runningToolName || ''
})

// 当前正在生成的消息的 token 数据
const currentGeneratingTokens = computed(() => {
  if (!isGenerating.value) return 0
  // 找到最后一条 assistant 消息（可能仍在生成）
  const lastMsg = messages.value.findLast(m => m.role === 'assistant')
  // 返回 completionTokens（从服务器响应中获取）
  return (lastMsg as any)?.completionTokens ?? 0
})

const currentPromptTokens = computed(() => {
  if (!isGenerating.value) return 0
  const lastMsg = messages.value.findLast(m => m.role === 'assistant')
  return (lastMsg as any)?.promptTokens ?? 0
})

// ============ 消息发送和处理 ============
async function handleSendMessage(content: string) {
  // 允许在等待审批时发送审批命令
  const isApprovalCommand = /^\/(approve|deny)$/i.test(content.trim())

  if ((!content && pendingAttachments.value.length === 0) || !selectedAgentId.value || blockingPrompt.value) return
  // 不再阻止运行中发送 — useChat 会自动走 interrupt/queue 路径

  // 拦截 /approve 和 /deny 命令 —— 通过 SSE 流发送（和普通消息相同通道）
  const trimmed = content.trim().toLowerCase()
  if (trimmed === '/approve' || trimmed === '/deny') {
    if (!currentConversationId.value) {
      mcToast.warning('No active conversation')
      inputText.value = ''
      chatInputRef.value?.clear?.()
      return
    }

    // 检查是否有 pending approval
    const pendingMsg = messages.value.findLast(
      m => m.role === 'assistant' && (m as any).metadata?.pendingApproval?.status === 'pending_approval'
    )
    if (!pendingMsg) {
      mcToast.warning('No pending approval to process')
      inputText.value = ''
      chatInputRef.value?.clear?.()
      return
    }

    // 乐观更新审批状态
    const decision = trimmed === '/approve' ? 'approved' : 'denied'
    ;(pendingMsg as any).metadata.pendingApproval.status = decision

    inputText.value = ''
    chatInputRef.value?.clear?.()

    // 通过正常 SSE 流发送（复用聊天通道，replay 结果实时流式推送）
    try {
      await sendChatMessage(trimmed, {
        conversationId: currentConversationId.value,
        agentId: selectedAgentId.value,
        contentParts: [],
      })
    } catch (e: any) {
      console.error('Approval stream failed:', e)
      // 回滚乐观更新
      ;(pendingMsg as any).metadata.pendingApproval.status = 'pending_approval'
      mcToast.error(e?.message || 'Approval failed')
    }
    return
  }

  // Issue #81 v2 R2: only abort when there is genuinely no usable provider.
  // If the active provider is unhealthy but another is LIVE, let the request
  // through — NodeStreamingChatHelper's fallback walker will pick it up and
  // emit a "warning" SSE delta which the input handler surfaces as a toast.
  if (!activeModels.value?.activeLlm?.providerId || !activeModels.value?.activeLlm?.model) {
    blockingPrompt.value = true
    return
  }
  if (blockingPrompt.value) {
    return
  }

  if (canvasEnabled.value) {
    const currentCanvasMarkdown = htmlToMarkdown(canvasHtml.value)
    canvasCaptureActive.value = true
    canvasSyncAi.value = true
    canvasRevisionActive.value = currentCanvasMarkdown.length > 0
    canvasRevisionBase.value = currentCanvasMarkdown
    canvasRevisionInstruction.value = content
    canvasAiMarkdown.value = ''
  }

  if (!currentConversationId.value) {
    currentConversationId.value = `conv_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`
  }

  const outgoingAttachments = pendingAttachments.value.map((attachment) => ({ ...attachment }))
  const contentParts = buildOutgoingParts(content, outgoingAttachments)

  // 先暂存，发送成功后再清空（失败时恢复）
  const savedInput = inputText.value
  const savedAttachments = [...pendingAttachments.value]
  const savedKnowledgeBases = selectedKnowledgeBases.value.map(kb => ({ ...kb }))
  // Stash for async-error recovery in onStreamEnd (sync catch can't reach this).
  pendingSendDraft.value = {
    input: savedInput,
    attachments: savedAttachments,
    knowledgeBases: savedKnowledgeBases,
  }
  inputText.value = ''
  chatInputRef.value?.clear?.()
  pendingAttachments.value = []
  selectedKnowledgeBases.value = []

  try {
    await sendChatMessage(content, {
      conversationId: currentConversationId.value,
      agentId: selectedAgentId.value,
      contentParts,
      thinkingLevel: thinkingLevel.value,
      forceWebSearch: effectiveWebSearchEnabled.value,
      knowledgeBaseIds: savedKnowledgeBases.map(kb => kb.id),
      forceKnowledgeSearch: savedKnowledgeBases.length > 0,
      canvasMode: canvasEnabled.value,
      canvasDocument: canvasEnabled.value ? htmlToMarkdown(canvasHtml.value) : '',
      modelProvider: activeModels.value?.activeLlm?.providerId,
      modelName: activeModels.value?.activeLlm?.model,
      attachments: outgoingAttachments.map(a => ({
        type: 'file' as const,
        fileUrl: a.url,
        fileName: a.name,
        storedName: a.storedName,
        contentType: a.contentType,
        fileSize: a.size,
        path: a.path,
      })),
    })
    // 发送成功后释放 ObjectURL
    revokeAllPreviewUrls()
  } catch (e) {
    console.error('Send message failed:', e)
    canvasCaptureActive.value = false
    canvasSyncAi.value = false
    canvasRevisionActive.value = false
    canvasRevisionBase.value = ''
    canvasRevisionInstruction.value = ''
    // 发送失败：恢复输入和附件，用户不丢失已上传的文件
    if (!inputText.value) inputText.value = savedInput
    if (pendingAttachments.value.length === 0) pendingAttachments.value = savedAttachments
    if (selectedKnowledgeBases.value.length === 0) selectedKnowledgeBases.value = savedKnowledgeBases
  }
}

function handleStopStream() {
  stopChatGeneration()
}

function handleRegenerate(message: Message) {
  if (isGenerating.value) return
  const idx = messages.value.indexOf(message)
  if (idx >= 0) {
    messages.value.splice(idx, 1)
  }
  const lastUserMsg = messages.value.findLast(m => m.role === 'user')
  if (!lastUserMsg) return

  const text = lastUserMsg.contentParts
    .filter(p => p.type === 'text')
    .map(p => p.text || '')
    .join('\n') || lastUserMsg.content || ''

  handleSendMessage(text)
}

function handleWelcomeSuggestion(suggestion: WelcomeSuggestion) {
  if (suggestion.id === 'file') {
    chatInputRef.value?.openFilePicker()
    return
  }
  inputText.value = t('chat.portalTaskStarter', '我想完成：')
  nextTick(() => chatInputRef.value?.focus())
}

function activateFeaturedTool(tool: PortalTool) {
  if (!openPortalToolLink(tool.url)) usePortalTool(tool.prompt)
}

function usePortalTool(prompt: string) {
  workspaceView.value = 'chat'
  if (messages.value.length > 0) {
    newConversation()
  }
  inputText.value = prompt
  nextTick(() => chatInputRef.value?.focus())
}

function handleToggleThinking(message: import('@/types').Message, expanded: boolean) {
  message.thinkingExpanded = expanded
}

// ============ 审批处理 ============
async function handleApprove(pendingId: string) {
  if (!currentConversationId.value) return
  await handleSendMessage('/approve')
}

async function handleDeny(pendingId: string) {
  if (!currentConversationId.value) return
  await handleSendMessage('/deny')
}

// Always-approve: create the matching grant first, then send /approve as usual.
// Failure to create the grant doesn't block the approval — we still forward
// /approve so the user's click isn't lost, just toast the error.
async function handleApproveAlways(
  payload: { pendingId: string; scope: 'CONVERSATION' | 'AGENT' | 'USER' },
) {
  if (!currentConversationId.value) return
  const pa = activePendingApproval.value
  if (!pa) return

  // Resolve scope_id from the scope dimension.
  let scopeId = ''
  if (payload.scope === 'CONVERSATION') {
    scopeId = currentConversationId.value
  } else if (payload.scope === 'AGENT') {
    scopeId = String(currentAgent.value?.id ?? '')
  } else if (payload.scope === 'USER') {
    const me = localStorage.getItem('mc-user-id')
    if (me) scopeId = me
  }
  if (!scopeId) {
    ElMessage.error('Cannot resolve scope id for always-approve')
    await handleSendMessage('/approve')
    return
  }

  try {
    const sev = pa.maxSeverity ?? 'LOW'
    // Severity ceiling = at-or-above the current finding's severity. CRITICAL
    // never enters this path (the backend rejects it), so HIGH covers the rest.
    const ceiling = sev === 'HIGH' || sev === 'CRITICAL' ? 'HIGH'
      : sev === 'MEDIUM' ? 'MEDIUM' : 'LOW'
    const ruleId = pa.findings?.find((f: { ruleId?: string }) => !!f.ruleId)?.ruleId ?? null
    await approvalApi.createGrant({
      scopeType: payload.scope,
      scopeId,
      toolName: pa.toolName,
      ruleId,
      maxSeverity: ceiling,
      grantKind: payload.scope === 'CONVERSATION' ? 'UNTIL_CONVERSATION_END' : 'ALWAYS',
      note: `created from approval banner (${pa.toolName})`,
    })
    ElMessage.success(
      t('chat.approveAlwaysCreated', { tool: pa.toolName }) as string,
    )
  } catch (e: any) {
    ElMessage.error(e?.message || 'Failed to create auto-approve rule')
  }
  await handleSendMessage('/approve')
}

// 重连到运行中的流
async function reconnectStream(conversationId: string) {
  try {
    await reconnectChatStream(conversationId)
  } catch (e) {
    console.error('[ChatConsole] Reconnect failed:', e)
    mcToast.warning(t('chat.reconnectFailed') || 'Stream reconnection failed')
  }
}

function handleCancelQueued() {
  cancelQueued()
}

// 简化版重置函数
function resetStreamingState() {
  // 先通知后端停止旧流（fire-and-forget），再彻底清理前端状态
  stopChatGeneration()
  resetForNewConversation()
}

// ============ 附件处理 ============
async function handleFileSelect(files: File[]) {
  if (!currentConversationId.value) {
    newConversation()
  }

  uploadingAttachment.value = true
  try {
    for (const file of files) {
      const res: any = await chatApi.uploadFile(currentConversationId.value, file)
      const data = res.data || {}
      // 图片/视频使用本地 ObjectURL 预览（避免 /api/v1/chat/files/ 需要 JWT 认证导致加载失败）
      const ct = data.contentType || file.type || ''
      const isPreviewable = ct.startsWith('image/') || ct.startsWith('video/')
      const previewUrl = isPreviewable ? URL.createObjectURL(file) : data.url
      pendingAttachments.value.push({
        name: data.fileName || file.name,
        size: data.size || file.size,
        url: data.url,
        storedName: data.storedName,
        path: data.path,
        contentType: data.contentType || file.type,
        previewUrl,
      })
    }
  } catch (e) {
    mcToast.error(t('chat.uploadFailed'))
  } finally {
    uploadingAttachment.value = false
  }
}

function removeAttachment(key: string) {
  // revoke 被移除附件的 ObjectURL，防止内存泄漏
  const removed = pendingAttachments.value.find(a => a.storedName === key || a.path === key)
  if (removed?.previewUrl?.startsWith('blob:')) {
    URL.revokeObjectURL(removed.previewUrl)
  }
  pendingAttachments.value = pendingAttachments.value.filter(
    a => a.storedName !== key && a.path !== key
  )
}

/** 释放所有 pending 附件的 ObjectURL */
function revokeAllPreviewUrls() {
  for (const a of pendingAttachments.value) {
    if (a.previewUrl?.startsWith('blob:')) {
      URL.revokeObjectURL(a.previewUrl)
    }
  }
}

function buildOutgoingParts(text: string, attachments: ChatAttachment[]): MessageContentPart[] {
  const parts: MessageContentPart[] = []
  if (text) parts.push({ type: 'text', text })
  for (const attachment of attachments) {
    const ct = attachment.contentType || ''
    const partType: MessageContentPart['type'] = ct.startsWith('video/') ? 'video'
      : ct.startsWith('image/') ? 'image'
      : 'file'
    parts.push({
      type: partType,
      fileUrl: attachment.url,
      fileName: attachment.name,
      storedName: attachment.storedName,
      contentType: attachment.contentType,
      fileSize: attachment.size,
      path: attachment.path,
    })
  }
  return parts
}

// ============ 工具函数 ============
function normalizeMessage(raw: Message, preserveGeneratingStatus?: boolean): Message {
  const msg: Message = { ...raw, contentParts: raw.contentParts ? [...raw.contentParts] : [] }

  // 统一解析 metadata：确保是对象而非 JSON 字符串
  // 注意：后端 metadata 在 DB 中是 JSON 字符串，Jackson 序列化时可能双重编码
  if (typeof msg.metadata === 'string') {
    try {
      let parsed = JSON.parse(msg.metadata)
      // 处理双重编码：parse 后仍然是字符串的情况
      if (typeof parsed === 'string') {
        try { parsed = JSON.parse(parsed) } catch { /* ignore */ }
      }
      msg.metadata = parsed
    } catch { msg.metadata = {} as any }
  }

  // 保留后端返回的 token 字段（MessageVO 新增）
  if ((raw as any).promptTokens) msg.promptTokens = (raw as any).promptTokens
  if ((raw as any).completionTokens) msg.completionTokens = (raw as any).completionTokens
  if ((raw as any).cacheReadTokens) msg.cacheReadTokens = (raw as any).cacheReadTokens
  if ((raw as any).cacheWriteTokens) msg.cacheWriteTokens = (raw as any).cacheWriteTokens
  if ((raw as any).reasoningTokens) msg.reasoningTokens = (raw as any).reasoningTokens
  if ((raw as any).runtimeModel) msg.runtimeModel = (raw as any).runtimeModel
  if ((raw as any).runtimeProvider) msg.runtimeProvider = (raw as any).runtimeProvider

  if (msg.contentParts.length === 0 && msg.content) {
    if (msg.role === 'assistant') {
      const parsed = parseThinkingContent(msg.content)
      // thinkingLevel=off 时不展示 thinking 内容，直接剥离 <think> 标签
      if (parsed.thinking && thinkingLevel.value !== 'off') {
        msg.contentParts.push({ type: 'thinking', text: parsed.thinking })
      }
      if (parsed.content) msg.contentParts.push({ type: 'text', text: parsed.content })
      msg.content = parsed.content
    } else {
      msg.contentParts.push({ type: 'text', text: msg.content })
    }
  }

  // 从 tool_call contentParts 还原 metadata.toolCalls
  const toolCallParts = msg.contentParts.filter(p => p.type === 'tool_call')
  if (toolCallParts.length > 0) {
    const toolCalls: ToolCallMeta[] = []
    for (const part of toolCallParts) {
      try {
        const parsed = JSON.parse(part.text || '{}')
        toolCalls.push({
          name: parsed.name || '',
          arguments: parsed.arguments,
          result: parsed.result,
          success: parsed.success,
          // 历史消息中不应有 running 状态的工具调用（流已结束）
          status: 'completed',
        })
      } catch {
        // skip malformed tool_call parts
      }
    }
    if (toolCalls.length > 0) {
      msg.metadata = { ...msg.metadata, toolCalls }
    }
    msg.contentParts = msg.contentParts.filter(p => p.type !== 'tool_call')
  }

  // 历史消息的 metadata.toolCalls 也需要清理 running 状态
  if (msg.metadata?.toolCalls) {
    const cleaned = msg.metadata.toolCalls.map((tc: ToolCallMeta) => ({
      ...tc,
      status: tc.status === 'running' ? 'completed' as const : tc.status,
    }))
    msg.metadata = { ...msg.metadata, toolCalls: cleaned }
  }

  if (!preserveGeneratingStatus && msg.status === 'generating') msg.status = 'failed'
  // interrupted 是合法的历史状态（interrupt-with-followup），不映射为 stopped
  if (!msg.status) msg.status = 'completed'

  // 从 file/image/video contentParts 恢复 attachments（历史消息 API 不返回单独的 attachments 字段）
  const fileParts = msg.contentParts.filter(p => (p.type === 'file' || p.type === 'image' || p.type === 'video') && p.fileUrl)
  if (fileParts.length > 0 && (!msg.attachments || msg.attachments.length === 0)) {
    msg.attachments = fileParts.map(p => ({
      name: p.fileName || 'unknown',
      size: typeof p.fileSize === 'number' ? p.fileSize : Number(p.fileSize) || 0,
      url: p.fileUrl!,
      storedName: p.storedName || '',
      path: p.path || '',
      contentType: p.contentType,
    }))
  }

  // 从持久化的 [错误] 文本重建 errorInfo，使刷新后也能显示错误卡片
  if (msg.role === 'assistant' && !msg.errorInfo) {
    const text = msg.content || msg.contentParts?.find(p => p.type === 'text')?.text || ''
    const rebuilt = reconstructErrorInfo(text)
    if (rebuilt) {
      msg.errorInfo = rebuilt
      msg.status = 'failed'
    }
  }

  return msg
}

function parseThinkingContent(raw: string): { content: string; thinking: string; hasThinking: boolean } {
  if (!raw) return { content: '', thinking: '', hasThinking: false }

  const normalized = raw.replace(/<thinking>/gi, '<think>').replace(/<\/thinking>/gi, '</think>')
  const thinkingParts: string[] = []
  const content = normalized.replace(/<think>([\s\S]*?)<\/think>/gi, (_, thinkingText: string) => {
    const cleanText = thinkingText.trim()
    if (cleanText) thinkingParts.push(cleanText)
    return ''
  }).trim()

  return {
    content,
    thinking: thinkingParts.join('\n\n').trim(),
    hasThinking: thinkingParts.length > 0,
  }
}

function handleCodeCopy(e: MouseEvent) {
  // Mermaid download button shares the same global click delegation. Handle
  // it first so the SVG export beats the copy-button selector below if the
  // user happens to click in an area where both ancestors are reachable.
  if (handleMermaidDownload(e)) return
  const btn = (e.target as HTMLElement).closest('.code-block__copy') as HTMLElement | null
  if (!btn) return
  // The copy button now sits inside <details><summary> for collapsible code
  // blocks. Without preventDefault the click would also toggle the details
  // open state — a regression introduced when we wrapped long blocks in
  // <details>. stopPropagation guards against any future ancestor handlers.
  e.preventDefault()
  e.stopPropagation()
  const encoded = btn.getAttribute('data-code')
  if (!encoded) return
  const code = decodeURIComponent(encoded)
  copyToClipboard(code).then(() => {
    btn.classList.add('copied')
    const textEl = btn.querySelector('.code-block__copy-text')
    if (textEl) textEl.textContent = t('chat.copied')
    setTimeout(() => {
      btn.classList.remove('copied')
      if (textEl) textEl.textContent = t('chat.copy')
    }, 1500)
  }).catch(() => {
    mcToast.error(t('chat.copyFailed'))
  })
}
</script>

<style scoped>
.ctx-usage-row {
  display: flex;
  justify-content: flex-end;
  padding: 0 4px 4px;
}
.cron-running-bar {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px 16px;
  margin: 0 12px;
  background: var(--mc-warning-bg, rgba(255, 159, 67, 0.08));
  border: 1px solid var(--mc-warning, rgba(255, 159, 67, 0.35));
  border-radius: 10px;
  color: var(--mc-text-primary);
  font-size: 13px;
}
.cron-running-item {
  display: flex;
  align-items: center;
  gap: 10px;
}
.cron-running-spinner {
  display: inline-block;
  font-size: 16px;
  animation: cron-spin 1.6s linear infinite;
}
@keyframes cron-spin {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}
.cron-running-text { line-height: 1.4; }
.cron-running-meta { color: var(--mc-text-secondary); margin-left: 4px; }

.chat-console-shell {
  background: transparent;
  min-height: 0;
  height: 100%;
  overflow: hidden;
  padding: 0 !important;
}

.chat-console-frame {
  height: 100%;
  min-height: 0;
  overflow: hidden;
  max-width: none;
  border: 0;
  border-radius: 0;
}

.chat-layout {
  display: flex;
  position: relative;
  height: 100%;
  overflow: hidden;
  min-height: 0;
  border: 0;
  border-radius: 0;
  box-shadow: none;
}

.chat-area {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: linear-gradient(180deg, var(--mc-chat-header-bg), var(--mc-chat-bg));
  position: relative;
  min-height: 0;
}

.chat-subpage {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  overflow: hidden;
  background: var(--mc-bg-muted);
}

.chat-area.is-empty-chat {
  overflow-y: auto;
  background: var(--mc-bg-muted);
}

.chat-area.is-empty-chat :deep(.message-list) {
  flex: 0 0 auto;
  min-height: 405px;
  overflow: visible;
  padding: 0 24px;
}

.chat-area.is-empty-chat :deep(.message-list-content) {
  min-height: 405px;
}

.chat-area.is-empty-chat :deep(.empty-state) {
  min-height: 405px;
  justify-content: flex-start;
}

.chat-area.is-empty-chat :deep(.chat-input-wrapper) {
  width: min(820px, calc(100% - 48px));
  margin: 0 auto 24px;
  padding: 16px 18px 12px;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  box-shadow: 0 6px 18px rgba(15, 23, 42, 0.07);
}

.chat-area.is-empty-chat :deep(.input-area) {
  min-height: 54px;
  padding: 5px 0 10px;
  border-bottom: 1px solid var(--mc-border-light);
  border-radius: 0;
  box-shadow: none;
}

.chat-area.is-empty-chat :deep(.chat-input-wrapper.is-focused .input-area) {
  box-shadow: none;
}

.chat-area.is-empty-chat :deep(.input-footer) {
  min-height: 46px;
  margin-top: 6px;
  padding: 6px 0 0;
}

.chat-area:not(.is-empty-chat) :deep(.chat-input-wrapper) {
  width: min(920px, calc(100% - 48px));
  margin: 10px auto 14px;
  padding: 13px 17px 10px;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  box-shadow: 0 5px 18px rgba(15, 23, 42, 0.08);
}

.chat-area:not(.is-empty-chat) :deep(.input-area) {
  min-height: 48px;
  padding: 4px 0 8px;
  border-bottom: 1px solid var(--mc-border-light);
  border-radius: 0;
  box-shadow: none;
}

.chat-area:not(.is-empty-chat) :deep(.chat-input-wrapper.is-focused .input-area) {
  box-shadow: none;
}

.chat-area:not(.is-empty-chat) :deep(.input-footer) {
  min-height: 42px;
  margin-top: 5px;
  padding: 5px 0 0;
}

.chat-area:not(.is-empty-chat) :deep(.input-length) {
  align-self: flex-end;
  padding-bottom: 7px;
}

.chat-area.is-empty-chat :deep(.input-length) {
  align-self: flex-end;
  padding-bottom: 7px;
}

.portal-input-model {
  min-width: 0;
}

.chat-area.is-empty-chat :deep(.portal-input-model .model-select-trigger) {
  min-height: 36px;
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  background: var(--mc-bg-elevated);
  box-shadow: 0 2px 6px rgba(15, 23, 42, 0.05);
}

.portal-web-search {
  min-height: 36px;
  padding: 0 13px;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  background: var(--mc-bg-elevated);
  color: var(--mc-text-secondary);
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  box-shadow: 0 2px 6px rgba(15, 23, 42, 0.05);
  cursor: pointer;
  transition: color 0.18s ease, border-color 0.18s ease, background-color 0.18s ease, box-shadow 0.18s ease;
}

.portal-web-search.active {
  color: var(--mc-primary);
  border-color: color-mix(in srgb, var(--mc-primary) 45%, var(--mc-border));
  background: color-mix(in srgb, var(--mc-primary) 10%, var(--mc-bg-elevated));
  box-shadow: 0 2px 8px color-mix(in srgb, var(--mc-primary) 18%, transparent);
}

.portal-web-search:hover {
  color: var(--mc-primary);
  border-color: color-mix(in srgb, var(--mc-primary) 35%, var(--mc-border));
}

.portal-web-search:focus-visible {
  outline: 2px solid color-mix(in srgb, var(--mc-primary) 55%, transparent);
  outline-offset: 2px;
}

.portal-web-search svg {
  width: 17px;
  height: 17px;
}

.portal-canvas.active {
  color: #8b5cf6;
  border-color: color-mix(in srgb, #8b5cf6 48%, var(--mc-border));
  background: color-mix(in srgb, #8b5cf6 10%, var(--mc-bg-elevated));
  box-shadow: 0 2px 8px color-mix(in srgb, #8b5cf6 18%, transparent);
}

.featured-tools {
  flex: 0 0 auto;
  padding: 30px clamp(28px, 10vw, 188px) 42px;
  background: var(--mc-bg-elevated);
  border-top: 1px solid var(--mc-border-light);
}

.featured-tools__heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 20px;
}

.featured-tools__heading h2 {
  margin: 0;
  color: var(--mc-text-primary);
  font-size: 19px;
  font-weight: 750;
}

.featured-tools__all {
  padding: 8px 16px;
  border: 1px solid var(--mc-primary);
  border-radius: 8px;
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.16s ease;
}

.featured-tools__all:hover {
  background: var(--mc-primary);
  color: #fff;
  transform: translateY(-1px);
  box-shadow: 0 4px 12px rgba(217, 119, 87, 0.25);
}

.featured-tools__all:active {
  transform: translateY(0);
  box-shadow: 0 2px 6px rgba(217, 119, 87, 0.2);
}

.featured-tools__heading a {
  color: var(--mc-primary);
  text-decoration: none;
  font-size: 12px;
}

.featured-tools__grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.featured-tool-card {
  min-height: 140px;
  padding: 24px 26px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  text-align: left;
  border: 1px solid var(--mc-border);
  border-radius: 10px;
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
  cursor: pointer;
  box-shadow: 0 2px 4px rgba(15, 23, 42, 0.04);
  transition: border-color 0.15s ease, box-shadow 0.15s ease, transform 0.15s ease;
}

.featured-tool-card:hover {
  border-color: color-mix(in srgb, var(--mc-primary) 45%, var(--mc-border));
  box-shadow: 0 7px 18px rgba(15, 23, 42, 0.08);
  transform: translateY(-2px);
}

.featured-tool-card:active {
  transform: translateY(0);
  box-shadow: 0 4px 10px rgba(15, 23, 42, 0.1);
}

.featured-tool-card strong {
  font-size: 15px;
  font-weight: 700;
}

.featured-tool-card > span {
  margin-top: auto;
  color: var(--mc-text-tertiary);
  font-size: 12px;
  line-height: 1.5;
}

/* 拖拽上传遮罩 */
.drop-overlay {
  position: absolute;
  inset: 0;
  z-index: 100;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(217, 119, 87, 0.06);
  backdrop-filter: blur(2px);
}

.drop-overlay__content {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 40px 60px;
  border: 2px dashed var(--mc-primary, #D97757);
  border-radius: 16px;
  background: var(--mc-bg-elevated, #f8fafc);
  color: var(--mc-primary, #D97757);
  font-size: 16px;
  font-weight: 500;
}

.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s ease;
}

.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}

.model-prompt {
  margin: 24px auto 0;
  max-width: 540px;
  padding: 20px;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border);
  border-radius: 16px;
  text-align: center;
  box-shadow: 0 8px 24px rgba(124, 63, 30, 0.06);
}

.model-prompt-title {
  font-size: 18px;
  font-weight: 700;
  color: var(--mc-text-primary);
  margin-bottom: 8px;
}

.model-prompt-desc {
  font-size: 14px;
  color: var(--mc-text-secondary);
  line-height: 1.6;
  margin-bottom: 16px;
}

.btn-primary {
  padding: 8px 16px;
  background: linear-gradient(135deg, var(--mc-primary), var(--mc-primary-hover));
  color: white;
  border: none;
  border-radius: 12px;
  font-size: 14px;
  cursor: pointer;
  transition: background 0.15s;
}

.btn-primary:hover {
  background: var(--mc-primary-hover);
}

/* Issue #81: side-by-side primary + secondary actions in the model prompt. */
.model-prompt-actions {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 8px;
  justify-content: center;
}

.btn-secondary {
  padding: 8px 14px;
  background: transparent;
  color: var(--mc-text-primary);
  border: 1px solid var(--mc-border);
  border-radius: 12px;
  font-size: 14px;
  cursor: pointer;
  transition: background 0.15s, color 0.15s, border-color 0.15s;
}

.btn-secondary:hover {
  background: var(--mc-panel-raised);
  border-color: var(--mc-primary);
}

/* ===== 移动端元素（桌面端隐藏） ===== */
.conv-backdrop {
  display: none;
}

.conv-toggle-btn {
  display: none;
}

/* ===== 移动端适配 ===== */
@media (max-width: 768px) {
  .chat-console-shell {
    padding: 0 !important;
    height: 100dvh !important;
    height: 100vh !important;
    overflow: hidden !important;
    min-height: 0 !important;
  }

  .chat-console-frame {
    height: 100% !important;
    min-height: 0 !important;
    overflow: hidden !important;
    border-radius: 0;
    border: none;
  }

  .conv-backdrop {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 99;
    background: rgba(0, 0, 0, 0.3);
  }

  .conv-toggle-btn {
    display: flex;
    align-items: center;
    justify-content: center;
    width: 32px;
    height: 32px;
    border: 1px solid var(--mc-border);
    background: var(--mc-bg-elevated);
    border-radius: 6px;
    cursor: pointer;
    color: var(--mc-text-secondary);
    flex-shrink: 0;
    transition: all 0.15s;
  }

  .conv-toggle-btn:hover {
    border-color: var(--mc-primary);
    color: var(--mc-primary);
  }

  .chat-area.is-empty-chat :deep(.message-list),
  .chat-area.is-empty-chat :deep(.message-list-content),
  .chat-area.is-empty-chat :deep(.empty-state) {
    min-height: 390px;
  }

  .chat-area.is-empty-chat :deep(.chat-input-wrapper) {
    width: calc(100% - 24px);
    margin-bottom: 14px;
  }

  .featured-tools {
    padding: 24px 16px 32px;
  }

  .featured-tools__grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 10px;
  }

  .featured-tool-card {
    min-height: 116px;
    padding: 18px;
  }

  .model-select-trigger {
    max-width: 160px;
  }

  .model-dropdown {
    min-width: 200px;
  }

  .drop-overlay__content {
    padding: 24px 32px;
    font-size: 14px;
  }
}

@media (max-width: 480px) {
  .featured-tools__grid {
    grid-template-columns: 1fr;
  }
}

:global(.knowledge-base-picker-dialog .el-dialog__body) {
  padding-top: 8px;
}

:global(.kb-picker-help) {
  margin: 0 0 14px;
  color: var(--mc-text-secondary, #64748b);
  font-size: 13px;
}

:global(.kb-folder-list) {
  min-height: 120px;
  max-height: 420px;
  padding: 12px 8px;
  background: #f7f8fc;
  border-radius: 10px;
  overflow-y: auto;
}

:global(.kb-folder-heading) {
  display: flex;
  align-items: center;
  width: 100%;
  padding: 5px 6px 9px;
  color: #667085;
  text-align: left;
  background: transparent;
  border: 0;
  cursor: pointer;
}

:global(.kb-folder-chevron) {
  width: 16px;
  height: 16px;
  margin-right: 4px;
  transition: transform .15s ease;
}

:global(.kb-folder-chevron.collapsed) {
  transform: rotate(-90deg);
}

:global(.kb-folder-heading__count) {
  color: #7b8496;
}

:global(.kb-folder-items) {
  display: flex;
  flex-direction: column;
}

:global(.kb-folder-row) {
  display: grid;
  grid-template-columns: 32px minmax(0, 1fr) auto auto 22px;
  gap: 12px;
  align-items: center;
  width: 100%;
  min-height: 50px;
  padding: 8px 10px;
  color: var(--mc-text-primary, #172033);
  text-align: left;
  background: transparent;
  border: 0;
  border-radius: 8px;
  cursor: pointer;
  transition: background .15s;
}

:global(.kb-folder-row:hover),
:global(.kb-folder-row.selected) {
  background: #edf3ff;
}

:global(.kb-folder-icon) {
  display: grid;
  width: 30px;
  height: 30px;
  place-items: center;
  color: #3f7cff;
}

:global(.kb-folder-icon svg) {
  width: 27px;
  height: 27px;
}

:global(.kb-folder-name) {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 14px;
  font-weight: 500;
}

:global(.kb-folder-count),
:global(.kb-folder-time) {
  color: var(--mc-text-muted, #64748b);
  font-size: 12px;
  white-space: nowrap;
}

:global(.kb-folder-check) {
  display: grid;
  width: 18px;
  height: 18px;
  place-items: center;
  color: white;
  background: transparent;
  border: 1px solid var(--mc-border, #cbd5e1);
  border-radius: 50%;
  font-size: 11px;
}

:global(.kb-folder-row.selected .kb-folder-check) {
  background: var(--mc-primary, #4f6ef7);
  border-color: var(--mc-primary, #4f6ef7);
}

:global(.kb-picker-empty) {
  display: grid;
  min-height: 120px;
  place-items: center;
  color: var(--mc-text-muted, #64748b);
  font-size: 13px;
}

:global(.kb-picker-btn) {
  min-width: 76px;
  padding: 8px 16px;
  background: white;
  border: 1px solid var(--mc-border, #d8dee9);
  border-radius: 8px;
  cursor: pointer;
}

:global(.kb-picker-btn--primary) {
  color: white;
  background: var(--mc-primary, #4f6ef7);
  border-color: var(--mc-primary, #4f6ef7);
}

:global(.kb-picker-btn:disabled) {
  cursor: not-allowed;
  opacity: .45;
}

</style>
