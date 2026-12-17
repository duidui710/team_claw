<template>
  <main class="portal-tools-page" :class="{ 'portal-tools-page--embedded': embedded }">
    <section class="tools-hero">
      <div>
        <p class="tools-eyebrow">Tools Center</p>
        <h1>全部工具</h1>
        <p>企业 AI 工具集合，助力高效办公</p>
      </div>
      <button v-if="embedded" class="tools-close" type="button" @click="$emit('close')">
        返回对话
      </button>
    </section>

    <label class="tools-search">
      <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9">
        <circle cx="11" cy="11" r="7" />
        <path d="m20 20-3.5-3.5" />
      </svg>
      <input v-model="keyword" type="search" placeholder="搜索工具..." />
    </label>

    <section v-if="recentTools.length > 0" class="tools-section">
      <div class="section-heading">
        <h2>历史记录</h2>
        <span>最近使用的工具</span>
      </div>
      <div class="recent-grid">
        <button
          v-for="tool in recentTools"
          :key="`recent-${tool.id}`"
          class="recent-card"
          type="button"
          @click="openTool(tool)"
        >
          <strong>{{ tool.name }}<span v-if="tool.url" aria-label="在新标签页打开"> ↗</span></strong>
          <span>{{ tool.description }}</span>
        </button>
      </div>
    </section>

    <section class="tools-section">
      <div class="section-heading">
        <h2>全部工具</h2>
      </div>
      <div class="category-tabs" role="tablist" aria-label="工具分类">
        <button
          v-for="category in categories"
          :key="category.value"
          class="category-tab"
          :class="{ active: activeCategory === category.value }"
          type="button"
          @click="activeCategory = category.value"
        >
          {{ category.label }}
        </button>
      </div>

      <div v-if="filteredTools.length > 0" class="tools-grid">
        <button
          v-for="tool in filteredTools"
          :key="tool.id"
          class="tool-card"
          type="button"
          @click="openTool(tool)"
        >
          <div class="tool-card__top">
            <strong>{{ tool.name }}<span v-if="tool.url" aria-label="在新标签页打开"> ↗</span></strong>
            <span>{{ categoryLabel(tool.category) }}</span>
          </div>
          <p>{{ tool.description }}</p>
          <small>使用次数：{{ usageMap[tool.id] || 0 }}</small>
        </button>
      </div>
      <div v-else class="tools-empty">
        没有找到匹配的工具
      </div>
    </section>
  </main>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { usePortalToolsStore, type PortalTool } from '@/stores/usePortalToolsStore'
import { openPortalToolLink } from '@/utils/portalToolLink'

type ToolCategory = 'business' | 'office'

const router = useRouter()
const portalToolsStore = usePortalToolsStore()
const props = defineProps<{
  embedded?: boolean
}>()

const emit = defineEmits<{
  select: [prompt: string]
  close: []
}>()

const embedded = computed(() => props.embedded === true)
const keyword = ref('')
const activeCategory = ref<'all' | ToolCategory>('all')
const usageMap = ref<Record<string, number>>(loadUsageMap())
const recentIds = ref<string[]>(loadRecentIds())

const categories: Array<{ value: 'all' | ToolCategory; label: string }> = [
  { value: 'all', label: '全部' },
  { value: 'business', label: '业务类' },
  { value: 'office', label: '办公助手类' },
]

const legacyTools: PortalTool[] = [
  {
    id: 'visa',
    name: 'AI签证',
    description: '智能签证申请助手',
    category: 'business',
    prompt: '请作为签证申请助手，帮我梳理签证材料和申请步骤。',
  },
  {
    id: 'service',
    name: '智能客服',
    description: '7x24小时智能客服',
    category: 'business',
    prompt: '请作为智能客服，帮我解答当前问题。',
  },
  {
    id: 'policy',
    name: '全国政策库助手',
    description: '全国政策智能查询',
    category: 'business',
    prompt: '请帮我查询并梳理相关政策。',
  },
  {
    id: 'risk',
    name: '法规风控智库',
    description: '法规风险智能分析',
    category: 'business',
    prompt: '请帮我分析这项业务可能涉及的法规与合规风险。',
  },
  {
    id: 'meeting',
    name: '会议纪要助手',
    description: '自动生成会议纪要',
    category: 'office',
    prompt: '请根据我提供的内容生成结构清晰的会议纪要。',
  },
  {
    id: 'translate',
    name: 'AI翻译助手',
    description: '多语言智能翻译',
    category: 'office',
    prompt: '请帮我准确翻译接下来提供的内容。',
  },
  {
    id: 'prompt',
    name: 'prompt生成助手',
    description: '智能生成优质 prompt',
    category: 'office',
    prompt: '请根据我的目标生成一个高质量、可直接使用的提示词。',
  },
  {
    id: 'document',
    name: '文档总结大师',
    description: '快速总结长文档',
    category: 'office',
    prompt: '请总结我接下来提供的文档，提炼重点、结论和待办事项。',
  },
  {
    id: 'contract',
    name: '合同审查助手',
    description: '识别合同风险与关键条款',
    category: 'business',
    prompt: '请作为合同审查助手，帮我检查合同中的关键条款、风险点和需要补充确认的问题。',
  },
  {
    id: 'compliance',
    name: '合规问答助手',
    description: '制度条款和合规要求解读',
    category: 'business',
    prompt: '请作为合规问答助手，帮我根据制度和法规要求分析这个问题。',
  },
  {
    id: 'policy-apply',
    name: '政策申报助手',
    description: '梳理申报条件、材料和流程',
    category: 'business',
    prompt: '请作为政策申报助手，帮我梳理申报条件、所需材料、办理流程和注意事项。',
  },
  {
    id: 'hr',
    name: '人事制度助手',
    description: '招聘、离职、考勤与人事流程',
    category: 'business',
    prompt: '请作为人事制度助手，帮我查询并解释相关人事流程、制度依据和办理步骤。',
  },
  {
    id: 'resume',
    name: '简历筛选助手',
    description: '提炼候选人亮点与匹配度',
    category: 'office',
    prompt: '请作为简历筛选助手，帮我分析候选人经历、岗位匹配度、风险点和面试追问建议。',
  },
  {
    id: 'writing',
    name: 'AI写作助手',
    description: '公文、通知、方案快速成稿',
    category: 'office',
    prompt: '请作为写作助手，帮我把下面的信息整理成结构清晰、表达专业的文稿。',
  },
  {
    id: 'email',
    name: '邮件润色助手',
    description: '商务邮件起草与语气优化',
    category: 'office',
    prompt: '请作为商务邮件助手，帮我起草或润色一封表达清晰、语气得体的邮件。',
  },
  {
    id: 'data',
    name: '数据分析助手',
    description: '表格数据解读和结论提炼',
    category: 'office',
    prompt: '请作为数据分析助手，帮我分析数据，提炼关键发现、趋势、异常和建议。',
  },
  {
    id: 'ppt',
    name: 'PPT大纲助手',
    description: '生成汇报结构和页面大纲',
    category: 'office',
    prompt: '请作为 PPT 大纲助手，帮我生成一份汇报结构、页面标题和每页要点。',
  },
  {
    id: 'briefing',
    name: '信息简报助手',
    description: '把复杂信息整理成简报',
    category: 'office',
    prompt: '请作为信息简报助手，帮我把材料整理成背景、要点、风险和建议四部分。',
  },
  {
    id: 'research',
    name: '调研分析助手',
    description: '行业、市场、竞品初步分析',
    category: 'business',
    prompt: '请作为调研分析助手，帮我围绕这个主题梳理背景、关键问题、可查证信息和分析框架。',
  },
  {
    id: 'customer-complaint',
    name: '投诉处理助手',
    description: '梳理客诉事实和回复口径',
    category: 'business',
    prompt: '请作为投诉处理助手，帮我梳理事实经过、责任边界、沟通口径和后续处理建议。',
  },
]

const tools = computed(() => portalToolsStore.loaded ? portalToolsStore.tools : legacyTools)
onMounted(() => { void portalToolsStore.ensureLoaded().catch(() => {}) })

const filteredTools = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  return tools.value.filter((tool) => {
    const categoryMatched = activeCategory.value === 'all' || tool.category === activeCategory.value
    if (!categoryMatched) return false
    if (!q) return true
    return [tool.name, tool.description, categoryLabel(tool.category)]
      .some(text => text.toLowerCase().includes(q))
  })
})

const recentTools = computed(() => {
  const byId = new Map(tools.value.map(tool => [tool.id, tool]))
  const fromRecent = recentIds.value.map(id => byId.get(id)).filter(Boolean) as PortalTool[]
  if (fromRecent.length > 0) return fromRecent.slice(0, 2)
  return tools.value
    .filter(tool => ['policy', 'visa'].includes(tool.id))
    .slice(0, 2)
})

function categoryLabel(category: ToolCategory) {
  return category === 'business' ? '业务类' : '办公助手类'
}

function openTool(tool: PortalTool) {
  usageMap.value = {
    ...usageMap.value,
    [tool.id]: (usageMap.value[tool.id] || 0) + 1,
  }
  recentIds.value = [tool.id, ...recentIds.value.filter(id => id !== tool.id)].slice(0, 6)
  localStorage.setItem('mc-portal-tool-usage', JSON.stringify(usageMap.value))
  localStorage.setItem('mc-portal-tool-recent', JSON.stringify(recentIds.value))
  if (openPortalToolLink(tool.url)) return
  if (embedded.value) {
    emit('select', tool.prompt)
    return
  }
  router.push({ path: '/chat', query: { action: 'newChat', toolPrompt: tool.prompt } })
}

function loadUsageMap(): Record<string, number> {
  try {
    const raw = localStorage.getItem('mc-portal-tool-usage')
    return raw ? JSON.parse(raw) : {}
  } catch {
    return {}
  }
}

function loadRecentIds(): string[] {
  try {
    const raw = localStorage.getItem('mc-portal-tool-recent')
    const parsed = raw ? JSON.parse(raw) : []
    return Array.isArray(parsed) ? parsed.filter(item => typeof item === 'string') : []
  } catch {
    return []
  }
}
</script>

<style scoped>
.portal-tools-page {
  min-height: calc(100vh - 64px);
  height: 100%;
  min-width: 0;
  flex: 1;
  overflow-y: auto;
  padding: 38px clamp(22px, 4vw, 54px) 72px;
  background:
    radial-gradient(circle at 8% 0%, rgba(59, 130, 246, 0.08), transparent 28%),
    linear-gradient(180deg, #f8faff 0%, #f5f7fb 100%);
  color: #152033;
}

.portal-tools-page--embedded {
  min-height: 0;
  background:
    radial-gradient(circle at 8% 0%, rgba(59, 130, 246, 0.06), transparent 26%),
    linear-gradient(180deg, var(--mc-bg-muted) 0%, #f7f9fd 100%);
}

.tools-hero {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 24px;
  max-width: 1280px;
}

.tools-close {
  flex-shrink: 0;
  height: 38px;
  padding: 0 16px;
  border: 1px solid rgba(123, 139, 171, 0.22);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.82);
  color: #506078;
  font-size: 14px;
  font-weight: 750;
  cursor: pointer;
  box-shadow: 0 8px 18px rgba(16, 24, 40, 0.06);
  transition: all 0.16s ease;
}

.tools-close:hover {
  color: #4773ff;
  border-color: rgba(71, 115, 255, 0.32);
  transform: translateY(-1px);
}

.tools-eyebrow {
  margin: 0 0 8px;
  color: #4773ff;
  font-size: 12px;
  font-weight: 800;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.tools-hero h1 {
  margin: 0;
  font-size: clamp(32px, 4vw, 46px);
  font-weight: 850;
  letter-spacing: -0.04em;
}

.tools-hero p:not(.tools-eyebrow) {
  margin: 14px 0 0;
  color: #728096;
  font-size: 18px;
  font-weight: 600;
}

.tools-search {
  display: flex;
  align-items: center;
  gap: 14px;
  width: min(560px, 100%);
  margin: 44px 0 44px;
  padding: 0 20px;
  border: 1px solid rgba(123, 139, 171, 0.16);
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.86);
  box-shadow: 0 12px 30px rgba(16, 24, 40, 0.05), inset 0 0 0 1px rgba(255,255,255,0.66);
  color: #6c7b94;
}

.tools-search input {
  width: 100%;
  height: 56px;
  border: 0;
  outline: 0;
  background: transparent;
  color: #152033;
  font: inherit;
  font-size: 17px;
}

.tools-search input::placeholder {
  color: #98a4b8;
}

.tools-section {
  max-width: 1280px;
  margin-top: 34px;
}

.section-heading {
  display: flex;
  align-items: baseline;
  gap: 14px;
  margin-bottom: 22px;
}

.section-heading h2 {
  margin: 0;
  color: #152033;
  font-size: 26px;
  font-weight: 850;
  letter-spacing: -0.03em;
}

.section-heading span {
  color: #7a879d;
  font-size: 16px;
  font-weight: 650;
}

.recent-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(220px, 290px));
  gap: 22px;
}

.recent-card,
.tool-card {
  border: 1px solid rgba(123, 139, 171, 0.18);
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.92);
  box-shadow: 0 12px 28px rgba(16, 24, 40, 0.08);
  color: inherit;
  cursor: pointer;
  text-align: left;
  transition: transform 0.18s ease, box-shadow 0.18s ease, border-color 0.18s ease, background 0.18s ease;
  position: relative;
  overflow: hidden;
}

.recent-card:hover,
.tool-card:hover {
  transform: translateY(-2px);
  border-color: rgba(71, 115, 255, 0.28);
  box-shadow: 0 18px 38px rgba(16, 24, 40, 0.11);
  background: rgba(255, 255, 255, 0.98);
}

.recent-card:active,
.tool-card:active {
  transform: translateY(0);
  box-shadow: 0 8px 20px rgba(16, 24, 40, 0.12);
}

.recent-card {
  min-height: 142px;
  padding: 28px 32px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  position: relative;
  overflow: hidden;
}

.recent-card:active {
  transform: translateY(0);
  box-shadow: 0 8px 20px rgba(16, 24, 40, 0.12);
}

.recent-card strong,
.tool-card strong {
  color: #182338;
  font-size: 18px;
  font-weight: 850;
}

.recent-card > span {
  color: #718097;
  font-size: 15px;
  font-weight: 600;
}

.category-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 28px;
}

.category-tab {
  height: 34px;
  padding: 0 18px;
  border: 1px solid rgba(123, 139, 171, 0.2);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.7);
  color: #1f2b3d;
  font-size: 15px;
  font-weight: 800;
  cursor: pointer;
  transition: all 0.16s ease;
}

.category-tab:hover {
  border-color: rgba(71, 115, 255, 0.4);
  background: rgba(255, 255, 255, 0.9);
  transform: translateY(-1px);
}

.category-tab.active {
  border-color: #4773ff;
  background: #4773ff;
  color: #fff;
  box-shadow: 0 10px 20px rgba(71, 115, 255, 0.24);
}

.category-tab.active:hover {
  transform: translateY(-1px);
}

.tools-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(220px, 1fr));
  gap: 22px;
}

.tool-card {
  min-height: 178px;
  padding: 30px 32px 26px;
}

.tool-card__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
}

.tool-card__top > span {
  flex: 0 0 auto;
  padding: 5px 13px;
  border-radius: 999px;
  background: #f0f3f8;
  color: #263247;
  font-size: 14px;
  font-weight: 800;
}

.tool-card p {
  min-height: 44px;
  margin: 54px 0 8px;
  color: #718097;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.55;
}

.tool-card small {
  color: #718097;
  font-size: 14px;
  font-weight: 650;
}

.tools-empty {
  display: grid;
  place-items: center;
  min-height: 180px;
  border: 1px dashed rgba(123, 139, 171, 0.28);
  border-radius: 18px;
  color: #7a879d;
  background: rgba(255,255,255,0.55);
}

@media (max-width: 1100px) {
  .tools-grid {
    grid-template-columns: repeat(2, minmax(220px, 1fr));
  }
}

@media (max-width: 680px) {
  .portal-tools-page {
    padding: 26px 16px 48px;
  }

  .recent-grid,
  .tools-grid {
    grid-template-columns: 1fr;
  }

  .recent-card,
  .tool-card {
    padding: 22px;
  }

  .tool-card p {
    margin-top: 34px;
  }
}
</style>
