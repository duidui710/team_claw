<template>
  <div class="help-page">
    <div class="help-container">
      <div class="help-header">
        <h1>{{ t('help.title', '使用手册') }}</h1>
        <p>{{ t('help.subtitle', '了解如何高效使用AI门户平台的各项功能') }}</p>
      </div>

      <nav class="help-tabs" aria-label="使用说明栏目">
        <button type="button" :aria-pressed="section === 'guide'" @click="section = 'guide'">
          <svg aria-hidden="true" viewBox="0 0 24 24"><path d="M5 4h13a1 1 0 0 1 1 1v14H6a2 2 0 0 1-2-2V5a1 1 0 0 1 1-1Z"/><path d="M4 16a2 2 0 0 1 2-2h13M8 8h7"/></svg>
          <span>使用说明</span>
        </button>
        <button type="button" :aria-pressed="section === 'videos'" @click="section = 'videos'">
          <svg aria-hidden="true" viewBox="0 0 24 24"><rect x="3" y="5" width="18" height="14" rx="3"/><path d="m10 9 5 3-5 3V9Z"/></svg>
          <span>平台视频学习</span>
        </button>
      </nav>
      <LearningVideos v-if="section === 'videos'" />
      <div v-show="section === 'guide'" class="learning-links" aria-label="学习资源">
        <a
          class="learning-card learning-card--video"
          href="https://www.aidaxue.com/course/courseList"
          target="_blank"
          rel="noopener noreferrer"
        >
          <span class="learning-card__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
              <rect x="3" y="5" width="18" height="14" rx="3" />
              <path d="m10 9 5 3-5 3V9Z" />
            </svg>
          </span>
          <span class="learning-card__content">
            <strong>{{ t('help.learning.videoTitle', '免费学习视频') }}</strong>
            <small>{{ t('help.learning.videoDesc', '观看免费的在线课程，快速了解AI工具与应用方法') }}</small>
          </span>
          <span class="learning-card__action">
            {{ t('help.learning.open', '前往学习') }}
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
              <path d="M7 17 17 7M8 7h9v9" />
            </svg>
          </span>
        </a>

        <a
          class="learning-card learning-card--docs"
          href="https://doc.aidaxue.com/"
          target="_blank"
          rel="noopener noreferrer"
        >
          <span class="learning-card__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8">
              <path d="M6 3.5h9l3 3V20a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V4.5a1 1 0 0 1 1-1Z" />
              <path d="M14.5 3.5V7H18M8 11h7M8 15h7" />
            </svg>
          </span>
          <span class="learning-card__content">
            <strong>{{ t('help.learning.docsTitle', '在线使用教程') }}</strong>
            <small>{{ t('help.learning.docsDesc', '查看完整操作文档，按步骤学习平台的各项功能') }}</small>
          </span>
          <span class="learning-card__action">
            {{ t('help.learning.openDocs', '查看教程') }}
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
              <path d="M7 17 17 7M8 7h9v9" />
            </svg>
          </span>
        </a>
      </div>

      <div v-show="section === 'guide'" class="help-grid">
        <div class="help-main">
          <section class="help-section">
            <h2>{{ t('help.featuresTitle', '功能指南') }}</h2>
            <div class="feature-list">
              <div
                v-for="(feature, index) in features"
                :key="index"
                class="feature-card"
                :class="{ 'feature-card--expanded': expandedFeature === index }"
              >
                <button class="feature-header" @click="toggleFeature(index)">
                  <div class="feature-title-row">
                    <div class="feature-icon" :class="`feature-icon--${feature.type}`">
                      <svg v-if="feature.type === 'chat'" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                        <path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/>
                      </svg>
                      <svg v-else-if="feature.type === 'folder'" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                        <path d="M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z"/>
                      </svg>
                      <svg v-else-if="feature.type === 'sparkles'" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                        <path d="M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z"/>
                      </svg>
                      <svg v-else-if="feature.type === 'settings'" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                        <circle cx="12" cy="12" r="3"/>
                        <path d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 0 1 0 2.83 2 2 0 0 1-2.83 0l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 0 1-2 2 2 2 0 0 1-2-2v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 0 1-2.83 0 2 2 0 0 1 0-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 0 1-2-2 2 2 0 0 1 2-2h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 0 1 0-2.83 2 2 0 0 1 2.83 0l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 0 1 2-2 2 2 0 0 1 2 2v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 0 1 2.83 0 2 2 0 0 1 0 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 0 1 2 2 2 2 0 0 1-2 2h-.09a1.65 1.65 0 0 0-1.51 1z"/>
                      </svg>
                    </div>
                    <span class="feature-title">{{ feature.title }}</span>
                  </div>
                  <svg class="feature-chevron" :class="{ 'feature-chevron--rotated': expandedFeature === index }" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <polyline points="6 9 12 15 18 9"/>
                  </svg>
                </button>
                <div v-if="expandedFeature === index" class="feature-content">
                  <p class="feature-desc">{{ feature.content }}</p>
                  <div class="feature-tips">
                    <div v-for="(tip, tipIndex) in feature.tips" :key="tipIndex" class="tip-item">
                      <span class="tip-dot"></span>
                      <span class="tip-text">{{ tip }}</span>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </section>

          <section class="help-section">
            <h2>{{ t('help.externalLinksTitle', '外部链接') }}</h2>
            <div class="external-links">
              <div v-for="(link, index) in externalLinks" :key="index" class="external-link-card">
                <div class="external-link-info">
                  <div class="external-link-icon">
                    <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                      <path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"/>
                      <polyline points="15 3 21 3 21 9"/>
                      <line x1="10" y1="14" x2="21" y2="3"/>
                    </svg>
                  </div>
                  <div class="external-link-text">
                    <div class="external-link-name">{{ link.name }}</div>
                    <div class="external-link-desc">{{ link.description }}</div>
                  </div>
                </div>
                <svg class="external-link-arrow" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                  <path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"/>
                  <polyline points="15 3 21 3 21 9"/>
                  <line x1="10" y1="14" x2="21" y2="3"/>
                </svg>
              </div>
            </div>
          </section>

          <section class="help-section">
            <h2>{{ t('help.faqTitle', '常见问题') }}</h2>
            <div class="faq-list">
              <div
                v-for="(faq, index) in faqs"
                :key="index"
                class="faq-card"
                :class="{ 'faq-card--expanded': expandedFaq === index }"
              >
                <button class="faq-header" @click="toggleFaq(index)">
                  <svg
                    class="faq-icon"
                    :class="{ 'faq-icon--rotated': expandedFaq === index }"
                    width="16"
                    height="16"
                    viewBox="0 0 24 24"
                    fill="none"
                    stroke="currentColor"
                    stroke-width="2"
                  >
                    <polyline points="9 18 15 12 9 6"/>
                  </svg>
                  <span class="faq-question">{{ faq.question }}</span>
                </button>
                <div v-if="expandedFaq === index" class="faq-answer">
                  {{ faq.answer }}
                </div>
              </div>
            </div>
          </section>
        </div>

        <div class="help-sidebar">
          <div class="sidebar-card tips-card">
            <div class="sidebar-card-header">
              <svg class="tips-icon" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M9 18h6"/>
                <path d="M10 22h4"/>
                <path d="M12 2v1"/>
                <path d="M12 7a5 5 0 0 0-5 5c0 2.94 2 5.5 5 5.5V21h4v-3.5c3 0 5-2.56 5-5.5a5 5 0 0 0-5-5z"/>
              </svg>
              <h3>{{ t('help.tipsTitle', '使用技巧') }}</h3>
            </div>
            <ul class="tips-list">
              <li v-for="(tip, index) in quickTips" :key="index" class="tip-list-item">
                <span class="tip-bullet">•</span>
                <span>{{ tip }}</span>
              </li>
            </ul>
          </div>

          <div class="sidebar-card contact-card">
            <h3>{{ t('help.needHelpTitle', '需要帮助？') }}</h3>
            <p>{{ t('help.needHelpDesc', '如果您在使用过程中遇到问题，可以点击头像下拉菜单中的"问题与反馈"提交反馈。') }}</p>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import LearningVideos from '@/components/common/LearningVideos.vue'

const { t } = useI18n()
const section = ref<'guide' | 'videos'>('guide')
const expandedFeature = ref<number | null>(0)
const expandedFaq = ref<number | null>(null)

const features = [
  {
    type: 'chat',
    title: t('help.feature.chat', '智能对话'),
    content: t('help.feature.chatDesc', '与AI进行智能对话，获取问题的答案和建议。支持多轮对话，AI会记住上下文提供更准确的回答。'),
    tips: [
      t('help.feature.chatTip1', '在主页输入框中输入问题，按Enter或点击发送按钮向AI提问'),
      t('help.feature.chatTip2', '点击加号按钮可上传本地文件或从"我的知识"选择文件'),
      t('help.feature.chatTip3', '支持联网搜索，结果将显示搜索来源'),
      t('help.feature.chatTip4', '对话历史会自动保存，可在左侧边栏查看'),
      t('help.feature.chatTip5', 'AI生成的文档支持下载到本地或存入"我的知识"'),
    ],
  },
  {
    type: 'folder',
    title: t('help.feature.memory', '我的知识'),
    content: t('help.feature.memoryDesc', '我的知识可以存储您的文件，让AI在回答时参考这些内容。支持多种格式文件，提供三种入库方式：智能识别、保留原文、知识点提取。'),
    tips: [
      t('help.feature.memoryTip1', '点击左侧边栏的"我的知识"进入知识管理页面'),
      t('help.feature.memoryTip2', '点击"新增文件夹"按钮创建文件夹，可添加描述信息'),
      t('help.feature.memoryTip3', '进入文件夹后点击"上传文件"按钮上传文件'),
      t('help.feature.memoryTip4', '选择文件入库方式：智能识别（推荐）、保留原文或知识点提取'),
      t('help.feature.memoryTip5', '处理中的文件会显示"处理中"状态，完成后变为"已上传"'),
      t('help.feature.memoryTip6', '文件支持重命名、下载、删除操作，可批量选择和删除'),
    ],
  },
  {
    type: 'sparkles',
    title: t('help.feature.platform', 'AI创新平台及精品工具'),
    content: t('help.feature.platformDesc', '主页展示精品工具和AI创新平台入口，点击相应卡片将跳转到相关页面。'),
    tips: [
      t('help.feature.platformTip1', '首页显示精品工具，点击可跳转至应用平台'),
      t('help.feature.platformTip2', '全部工具目前展示最近使用的四个工具和全部已上线工具'),
    ],
  },
  {
    type: 'settings',
    title: t('help.feature.settings', '设置'),
    content: t('help.feature.settingsDesc', '点击右上角头像，在下拉菜单中选择"设置"，可以配置全局记忆和查看仪表盘。'),
    tips: [
      t('help.feature.settingsTip1', '全局记忆：自定义指令，向AI提供适用于所有聊天的额外说明和上下文'),
      t('help.feature.settingsTip2', '仪表盘：查看账号下的基本使用信息，包括对话数、消息数、Token数'),
    ],
  },
]

const externalLinks = [
  {
    name: t('help.external.platform', '中台'),
    description: t('help.external.platformDesc', '企业级AI能力中台，提供模型管理、应用开发等能力'),
  },
  {
    name: 'Mass',
    description: t('help.external.massDesc', '模型即服务平台，提供模型部署和推理服务'),
  },
]

const faqs = [
  {
    question: t('help.faq.q1', '什么是入库方式？'),
    answer: t('help.faq.a1', '智能识别：AI自动分析文件内容，选择最适合的知识整理方式，重要文件会优先保留原文。保留原文：保留文件原始内容进行知识检索，适合制度、合同等需要精准引用的资料。知识点提取：AI自动提取关键知识点，生成结构化内容，适合培训资料、业务介绍等。'),
  },
  {
    question: t('help.faq.q2', '什么是"自动检索我的知识"？'),
    answer: t('help.faq.a2', '开启后，AI在回答时会自动参考"我的知识"中的文件内容来辅助回答。如果只想让AI看某个特定文件，可以关闭此功能，然后在对话时通过输入框的"+"按钮手动上传目标文件。'),
  },
]

const quickTips = [
  t('help.tip.drag', '拖拽文件到输入框可直接上传'),
  t('help.tip.rename', '右键点击左侧对话可快速删除或重命名'),
  t('help.tip.escape', '按 Esc 键可快速关闭弹窗'),
  t('help.tip.search', '使用搜索框快速查找历史对话和我的知识文件'),
]

function toggleFeature(index: number) {
  expandedFeature.value = expandedFeature.value === index ? null : index
}

function toggleFaq(index: number) {
  expandedFaq.value = expandedFaq.value === index ? null : index
}
</script>

<style scoped>
.help-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  width: fit-content;
  max-width: 100%;
  padding: 6px;
  margin-bottom: 24px;
  border: 1px solid var(--mc-border);
  border-radius: 14px;
  background: var(--mc-bg-sunken);
}
.help-tabs button {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 44px;
  padding: 8px 14px;
  border: 1px solid var(--mc-border-strong);
  border-radius: 9px;
  color: var(--mc-text-primary);
  background: var(--mc-bg-elevated);
  cursor: pointer;
  font: inherit;
  font-size: 14px;
  font-weight: 600;
  text-align: left;
}
.help-tabs button:hover { border-color: var(--mc-primary); }
.help-tabs button[aria-pressed="true"] {
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
  box-shadow: inset 0 0 0 1px var(--mc-primary);
}
.help-tabs button:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.help-tabs svg { width: 18px; height: 18px; flex: none; fill: none; stroke: currentColor; stroke-width: 1.7; stroke-linecap: round; stroke-linejoin: round; }
.help-tabs button[aria-pressed="true"] svg { color: var(--mc-primary); }
.help-page {
  width: 100%;
  height: 100%;
  overflow-y: auto;
  background: var(--mc-bg-sunken);
  padding: 8px;
}

.help-container {
  max-width: 1200px;
  margin: 0 auto;
  padding: 32px 24px;
}

.help-header {
  margin-bottom: 32px;
}

.help-header h1 {
  font-size: 24px;
  font-weight: 600;
  color: var(--mc-text-primary);
  margin: 0 0 8px;
}

.help-header p {
  font-size: 14px;
  color: var(--mc-text-secondary);
  margin: 0;
}

.learning-links {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 28px;
}

.learning-card {
  display: grid;
  grid-template-columns: 44px minmax(0, 1fr) auto;
  gap: 14px;
  align-items: center;
  min-height: 86px;
  padding: 16px 18px;
  color: inherit;
  text-decoration: none;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 14px;
  box-shadow: var(--mc-shadow-soft);
  transition: transform .18s ease, border-color .18s ease, box-shadow .18s ease;
}

.learning-card:hover {
  transform: translateY(-2px);
  border-color: color-mix(in srgb, var(--mc-primary) 45%, var(--mc-border-light));
  box-shadow: 0 10px 28px rgba(30, 64, 175, .10);
}

.learning-card__icon {
  display: grid;
  width: 44px;
  height: 44px;
  place-items: center;
  color: #2563eb;
  background: rgba(37, 99, 235, .10);
  border-radius: 12px;
}

.learning-card--docs .learning-card__icon {
  color: #7c3aed;
  background: rgba(124, 58, 237, .10);
}

.learning-card__icon svg {
  width: 23px;
  height: 23px;
}

.learning-card__content {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 5px;
}

.learning-card__content strong {
  color: var(--mc-text-primary);
  font-size: 15px;
  font-weight: 600;
}

.learning-card__content small {
  color: var(--mc-text-secondary);
  font-size: 12px;
  line-height: 1.5;
}

.learning-card__action {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  color: var(--mc-primary);
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}

.learning-card__action svg {
  width: 15px;
  height: 15px;
}

.help-grid {
  display: grid;
  grid-template-columns: 1fr 300px;
  gap: 24px;
}

.help-main {
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.help-section h2 {
  font-size: 16px;
  font-weight: 500;
  color: var(--mc-text-primary);
  margin: 0 0 16px;
}

.feature-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.feature-card {
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  overflow: hidden;
  transition: border-color 0.15s;
}

.feature-card:hover {
  border-color: var(--mc-border);
}

.feature-header {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px;
  background: transparent;
  border: none;
  cursor: pointer;
  transition: background 0.15s;
}

.feature-header:hover {
  background: var(--mc-bg-muted);
}

.feature-title-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.feature-icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--mc-primary);
  background: var(--mc-primary-bg);
}

.feature-icon--chat { color: #3b82f6; background: rgba(59, 130, 246, 0.1); }
.feature-icon--folder { color: #8b5cf6; background: rgba(139, 92, 246, 0.1); }
.feature-icon--sparkles { color: #f59e0b; background: rgba(245, 158, 11, 0.1); }
.feature-icon--settings { color: #6b7280; background: rgba(107, 114, 128, 0.1); }

.feature-title {
  font-weight: 500;
  color: var(--mc-text-primary);
  font-size: 14px;
}

.feature-chevron {
  color: var(--mc-text-tertiary);
  transition: transform 0.2s;
}

.feature-chevron--rotated {
  transform: rotate(180deg);
}

.feature-content {
  padding: 0 16px 16px;
}

.feature-desc {
  font-size: 13px;
  color: var(--mc-text-secondary);
  margin: 0 0 16px;
  line-height: 1.6;
}

.feature-tips {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.tip-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
}

.tip-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--mc-primary);
  flex-shrink: 0;
  margin-top: 6px;
}

.tip-text {
  font-size: 13px;
  color: var(--mc-text-primary);
  line-height: 1.6;
}

.external-links {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.external-link-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  transition: border-color 0.15s;
}

.external-link-card:hover {
  border-color: var(--mc-border);
}

.external-link-info {
  display: flex;
  align-items: center;
  gap: 12px;
}

.external-link-icon {
  width: 32px;
  height: 32px;
  border-radius: 8px;
  background: var(--mc-bg-muted);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--mc-text-tertiary);
}

.external-link-text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.external-link-name {
  font-weight: 500;
  color: var(--mc-text-primary);
  font-size: 14px;
}

.external-link-desc {
  font-size: 12px;
  color: var(--mc-text-secondary);
}

.external-link-arrow {
  color: var(--mc-text-tertiary);
  flex-shrink: 0;
}

.faq-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.faq-card {
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  overflow: hidden;
}

.faq-header {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 16px;
  background: transparent;
  border: none;
  cursor: pointer;
  transition: background 0.15s;
}

.faq-header:hover {
  background: var(--mc-bg-muted);
}

.faq-icon {
  color: var(--mc-primary);
  transition: transform 0.2s;
  flex-shrink: 0;
}

.faq-icon--rotated {
  transform: rotate(90deg);
}

.faq-question {
  font-size: 14px;
  font-weight: 500;
  color: var(--mc-text-primary);
}

.faq-answer {
  padding: 0 16px 16px 40px;
  font-size: 13px;
  color: var(--mc-text-secondary);
  line-height: 1.6;
}

.help-sidebar {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.sidebar-card {
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  padding: 16px;
}

.sidebar-card-header {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.tips-icon {
  color: #f59e0b;
}

.sidebar-card-header h3 {
  font-size: 14px;
  font-weight: 500;
  color: var(--mc-text-primary);
  margin: 0;
}

.tips-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.tip-list-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13px;
  color: var(--mc-text-secondary);
  line-height: 1.5;
}

.tip-bullet {
  color: var(--mc-primary);
  flex-shrink: 0;
}

.contact-card h3 {
  font-size: 14px;
  font-weight: 500;
  color: var(--mc-text-primary);
  margin: 0 0 8px;
}

.contact-card p {
  font-size: 13px;
  color: var(--mc-text-secondary);
  margin: 0;
  line-height: 1.5;
}

@media (max-width: 768px) {
  .help-container {
    padding: 16px;
  }

  .help-grid {
    grid-template-columns: 1fr;
  }

  .learning-links {
    grid-template-columns: 1fr;
  }

  .help-sidebar {
    order: 2;
  }
}

@media (max-width: 480px) {
  .learning-card {
    grid-template-columns: 40px minmax(0, 1fr);
  }

  .learning-card__action {
    grid-column: 2;
  }
}
</style>
