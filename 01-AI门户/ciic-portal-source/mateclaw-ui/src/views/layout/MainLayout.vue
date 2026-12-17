<template>
  <div class="app-layout">
    <header class="portal-header">
      <router-link to="/chat" class="portal-brand" aria-label="MateClaw AI Portal">
        <span class="portal-brand-icon">
          <img :src="appPath('/logo/ciic-logo-transparent.png')" alt="">
        </span>
        <span class="portal-brand-name">{{ t('portal.title', '企业AI门户') }}</span>
      </router-link>

      <nav class="portal-nav">
        <PortalAnnouncements />
        <div class="portal-shortcuts"><PortalHeaderLinks /></div>
        <span class="portal-version">v{{ appVersion }}</span>
        <div class="portal-account">
          <button
            class="portal-avatar"
            :aria-expanded="footerPanelOpen"
            :title="username"
            @click="footerPanelOpen = !footerPanelOpen"
          >
            {{ userInitial }}
          </button>
          <Transition name="fade">
            <div v-if="footerPanelOpen" class="portal-account-menu">
              <div class="portal-account-summary">
                <strong>{{ username }}</strong>
                <span>{{ roleLabel }}</span>
              </div>
              <router-link to="/settings" class="portal-account-action" @click="footerPanelOpen = false">
                {{ t('nav.settings') }}
              </router-link>
              <button class="portal-account-action" @click="showFeedback = true; footerPanelOpen = false">
                问题与反馈
              </button>
              <button class="portal-account-action" @click="showChangePassword = true; footerPanelOpen = false">
                {{ t('auth.changePassword') }}
              </button>
              <div class="portal-account-options">
                <button
                  v-for="opt in themeOptions"
                  :key="opt.value"
                  :class="{ active: themeStore.mode === opt.value }"
                  :title="opt.label"
                  @click="themeStore.setMode(opt.value)"
                  v-html="opt.icon"
                ></button>
                <button
                  v-for="opt in localeOptions"
                  :key="opt.value"
                  :class="{ active: currentLocaleValue === opt.value }"
                  @click="changeLocale(opt.value)"
                >
                  {{ opt.short }}
                </button>
              </div>
              <button class="portal-account-action portal-account-action--danger" @click="logout">
                {{ t('nav.logout') }}
              </button>
            </div>
          </Transition>
        </div>
      </nav>
    </header>

    <!-- 移动端背景遮罩 -->
    <Transition name="fade">
      <div v-if="isMobile && mobileMenuOpen" class="sidebar-backdrop" @click="mobileMenuOpen = false"></div>
    </Transition>

    <!-- 左侧导航栏 -->
    <aside class="sidebar" :class="{ collapsed: sidebarCollapsed && !isMobile, 'mobile-open': mobileMenuOpen }">
      <!-- Logo -->
      <div class="sidebar-logo">
        <div class="logo-icon">
          <img :src="appPath('/logo/mateclaw_logo_s.png')" alt="MateClaw" class="logo-img" />
        </div>
        <transition name="fade">
          <div v-if="!effectiveCollapsed" class="logo-text">
            <span class="logo-name">Mate<span class="logo-name-highlight">Claw</span></span>
            <span class="logo-version">v{{ appVersion }}</span>
          </div>
        </transition>
        <button
          class="collapse-btn"
          :title="sidebarToggleLabel"
          :aria-label="sidebarToggleLabel"
          @click="toggleSidebar"
        >
          <svg v-if="!effectiveCollapsed" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <polyline points="15 18 9 12 15 6"/>
          </svg>
          <svg v-else width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <polyline points="9 18 15 12 9 6"/>
          </svg>
        </button>
      </div>

      <!-- 工作区切换 -->
      <WorkspaceSwitcher v-if="productFeatures.workspaceUi" :collapsed="effectiveCollapsed" />

      <!-- 导航菜单 -->
      <nav class="sidebar-nav">
        <template v-for="group in navGroups" :key="group.key">
          <div class="nav-group">
            <div v-if="!effectiveCollapsed" class="nav-group-title">{{ group.label }}</div>
            <McTooltip
              v-for="item in group.items"
              :key="item.path"
              :content="item.tooltip || item.label"
              placement="right"
              :disabled="!effectiveCollapsed"
            >
              <router-link
                :to="item.path"
                class="nav-item"
                :class="{ active: isNavItemActive(item) }"
                :title="effectiveCollapsed ? '' : (item.tooltip || '')"
                @click="onNavClick"
              >
                <span class="nav-icon" v-html="item.icon"></span>
                <span v-if="!effectiveCollapsed" class="nav-label">{{ item.label }}</span>
                <NavBadge
                  v-if="item.path === '/security' && isAdminRole"
                  :count="pendingApprovals"
                  tone="urgent"
                  :collapsed="effectiveCollapsed"
                  :title="t('notifications.pendingApprovals', { n: pendingApprovals })"
                />
                <NavBadge
                  v-else-if="item.path === '/wiki' && isAdminRole"
                  :count="failedWikiJobs"
                  tone="warning"
                  :collapsed="effectiveCollapsed"
                  :title="t('notifications.failedWikiJobs', { n: failedWikiJobs })"
                />
              </router-link>
            </McTooltip>
          </div>
        </template>
      </nav>

      <!-- 底部 -->
      <div class="sidebar-footer">
        <template v-if="!sidebarCollapsed || isMobile">
          <!-- 帮助按钮 -->
          <button class="footer-help-btn" @click="router.push('/help')" :title="t('help.title', '使用手册')">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <circle cx="12" cy="12" r="10"/>
              <path d="M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3"/>
              <line x1="12" y1="17" x2="12.01" y2="17"/>
            </svg>
            <span>{{ t('help.title', '使用手册') }}</span>
          </button>

          <!--
            Status row: two side-by-side status cards. Doctor health on the left
            stays always visible; the auto-approve chip on the right only renders
            when at least one grant is active. When the chip is hidden, flex
            naturally lets the doctor card expand to full width again — so the
            row never wastes vertical space the way a stacked banner did.
          -->
          <div class="footer-status-row">
            <button
              class="health-indicator"
              :class="[healthStatus, { 'is-half': autoApproveSummary && autoApproveSummary.count > 0 }]"
              @click="showDoctor = true"
              :title="t('doctor.title')"
            >
              <span class="health-dot"></span>
              <span class="health-label">{{ t('doctor.title') }}</span>
            </button>
            <button
              v-if="autoApproveSummary && autoApproveSummary.count > 0"
              class="auto-approve-chip"
              @click="goAutoApproveSettings"
              :title="t('approval.grant.title')"
            >
              <span class="auto-approve-chip__dot"></span>
              <el-icon :size="13"><Unlock /></el-icon>
              <span class="auto-approve-chip__label">{{ t('approval.grant.chipShort', { count: autoApproveSummary.count }) }}</span>
            </button>
          </div>

          <div class="sidebar-utility-card">
            <div class="compact-utility-row">
              <span class="compact-utility-title">{{ t('nav.themeLabel') }}</span>
              <div class="theme-toggle-row theme-toggle-row--compact">
                <button
                  v-for="opt in themeOptions"
                  :key="opt.value"
                  class="theme-btn theme-btn--compact"
                  :class="{ active: themeStore.mode === opt.value }"
                  :title="opt.label"
                  @click="themeStore.setMode(opt.value)"
                >
                  <span v-html="opt.icon"></span>
                </button>
              </div>
            </div>

            <div class="compact-utility-row">
              <span class="compact-utility-title">{{ t('nav.languageLabel') }}</span>
              <div class="language-toggle-row language-toggle-row--compact">
                <button
                  v-for="opt in localeOptions"
                  :key="opt.value"
                  class="language-btn language-btn--compact"
                  :class="{ active: currentLocaleValue === opt.value }"
                  @click="changeLocale(opt.value)"
                >
                  <span class="language-abbr">{{ opt.short }}</span>
                </button>
              </div>
            </div>
          </div>

          <div class="user-info">
            <div class="user-avatar">{{ userInitial }}</div>
            <div class="user-detail">
              <div class="user-name">{{ username }}</div>
              <div class="user-role">{{ roleLabel }}</div>
            </div>
            <button class="change-password-btn" @click="showChangePassword = true" :title="t('auth.changePassword')">
              <el-icon :size="16"><Lock /></el-icon>
            </button>
            <button class="logout-btn" @click="logout" :title="t('nav.logout')">
              <el-icon :size="16"><SwitchButton /></el-icon>
            </button>
          </div>

          <div class="shortcuts-hint" :title="shortcutsHintText">
            <kbd>Ctrl+K</kbd>
            <span>{{ t('nav.shortcutAgents') }}</span>
            <span class="shortcuts-hint__sep">|</span>
            <kbd>Ctrl+N</kbd>
            <span>{{ t('nav.shortcutNew') }}</span>
          </div>
        </template>

        <template v-else>
          <div class="collapsed-footer-actions">
            <button class="footer-icon-btn" @click="router.push('/help')" :title="t('help.title', '使用手册')">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <circle cx="12" cy="12" r="10"/>
                <path d="M9.09 9a3 3 0 0 1 5.83 1c0 2-3 3-3 3"/>
                <line x1="12" y1="17" x2="12.01" y2="17"/>
              </svg>
            </button>
            <button class="footer-icon-btn" :class="healthStatus" @click="showDoctor = true" :title="t('doctor.title')">
              <span class="health-dot"></span>
            </button>
            <button class="footer-icon-btn" :title="t('nav.logout')" @click="logout">
              <el-icon :size="16"><SwitchButton /></el-icon>
            </button>
          </div>
        </template>
      </div>
    </aside>

    <!-- 主内容区 -->
    <main class="main-content">
      <div v-if="!route.path.startsWith('/chat')" class="portal-context-bar">
        <button class="portal-back-btn" @click="router.push('/chat')">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
            <path d="m15 18-6-6 6-6"/>
          </svg>
          <span>{{ t('portal.backToChat', '返回聊天') }}</span>
        </button>
        <span class="portal-context-title">{{ currentPageLabel }}</span>
      </div>

      <!-- 移动端顶部栏 -->
      <div v-if="isMobile" class="mobile-topbar">
        <button class="mobile-menu-btn" @click="mobileMenuOpen = true" :title="t('common.expandSidebar')">
          <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <line x1="3" y1="6" x2="21" y2="6"/>
            <line x1="3" y1="12" x2="21" y2="12"/>
            <line x1="3" y1="18" x2="21" y2="18"/>
          </svg>
        </button>
        <span class="mobile-topbar-title">Mate<span class="logo-name-highlight">Claw</span></span>
      </div>
      <!-- RFC-074 PR-1 fix: include route.path in the key so two different
           keepAlive routes (e.g. /channels and /settings/models) don't collide
           on the same vnode slot. Without this, switching between two keep-alive
           routes leaves both component trees mounted because Vue sees identical
           keys and patches in place. The comment must live OUTSIDE <keep-alive>
           — KeepAlive treats comments as children and rejects "more than one". -->
      <div class="route-content">
        <router-view v-slot="{ Component, route }">
          <keep-alive>
            <component :is="Component" :key="`${workspaceRouteKey}:${route.path}`" v-if="route.meta?.keepAlive" />
          </keep-alive>
          <component :is="Component" :key="`${workspaceRouteKey}:${route.path}`" v-if="!route.meta?.keepAlive" />
        </router-view>
      </div>
    </main>

    <OnboardingWizard v-if="showOnboarding" @close="showOnboarding = false" />
    <DoctorDrawer :visible="showDoctor" @close="showDoctor = false" @status="onHealthStatus" />

    <ChangePasswordDialog v-model:visible="showChangePassword" />

    <!-- 反馈弹窗 -->
    <Teleport to="body">
      <Transition name="modal-fade">
        <div v-if="showFeedback" class="modal-overlay" @click.self="showFeedback = false">
          <div class="modal-content" @click.stop>
            <h3 class="modal-title">问题与反馈</h3>
            <div class="feedback-form">
              <div class="form-group">
                <label>反馈类型</label>
                <select v-model="feedbackType" class="form-select">
                  <option value="bug">问题报告</option>
                  <option value="feature">功能建议</option>
                  <option value="other">其他</option>
                </select>
              </div>
              <div class="form-group">
                <label>反馈内容</label>
                <textarea
                  v-model="feedbackContent"
                  class="form-textarea"
                  rows="6"
                  placeholder="请详细描述您遇到的问题或建议..."
                ></textarea>
              </div>
              <div class="form-group">
                <label>联系方式（可选）</label>
                <input
                  v-model="feedbackContact"
                  type="text"
                  class="form-input"
                  placeholder="邮箱或手机号，方便我们联系您"
                />
              </div>
            </div>
            <div class="modal-actions">
              <button class="btn-secondary" @click="showFeedback = false">取消</button>
              <button class="btn-primary" @click="submitFeedback" :disabled="!feedbackContent.trim()">
                提交反馈
              </button>
            </div>
          </div>
        </div>
      </Transition>
    </Teleport>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useIsMobile, useMediaQuery } from '@/composables/useBreakpoint'
import { useI18n } from 'vue-i18n'
import { appPath } from '@/utils/publicPath'
import { useThemeStore } from '@/stores/useThemeStore'
import { version as appVersion } from '../../../package.json'
import type { ThemeMode } from '@/stores/useThemeStore'
import { http, settingsApi, setupApi, approvalApi } from '@/api/index'
import type { ActiveGrantsSummary } from '@/types'
import OnboardingWizard from '@/views/Onboarding/OnboardingWizard.vue'
import DoctorDrawer from '@/views/Doctor/DoctorDrawer.vue'
import WorkspaceSwitcher from '@/components/workspace/WorkspaceSwitcher.vue'
import { productFeatures } from '@/config/productFeatures'
import { revokeCurrentLogin } from '@/utils/logoutSession'
import { usesUserCenter, logoutPortal } from '@/utils/auth'
import { mcToast } from '@/composables/useMcToast'
import PortalHeaderLinks from '@/components/common/PortalHeaderLinks.vue'
import PortalAnnouncements from '@/components/common/PortalAnnouncements.vue'
import NavBadge from '@/components/common/NavBadge.vue'
import McTooltip from '@/components/common/McTooltip.vue'
import { useNotificationCenter } from '@/composables/useNotificationCenter'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { applyLocale, currentLocale, type AppLocale } from '@/i18n'
import { SwitchButton, Lock, Unlock } from '@element-plus/icons-vue'
import ChangePasswordDialog from '@/components/ChangePasswordDialog.vue'

const router = useRouter()
const route = useRoute()
const { t } = useI18n()
const themeStore = useThemeStore()
const workspaceStore = useWorkspaceStore()
const sidebarCollapsed = ref(localStorage.getItem('mc-sidebar-collapsed') === 'true')
const footerPanelOpen = ref(false)

// Workspace 切换时通过 key 变化让 router-view 重新挂载，避免 hard reload 破坏运行状态
const workspaceRouteKey = computed(() => `ws-${workspaceStore.currentWorkspaceId ?? 'none'}`)
const showOnboarding = ref(false)
const showDoctor = ref(false)
const healthStatus = ref('unknown')

function onHealthStatus(status: string) {
  healthStatus.value = status
}

async function fetchHealthStatus() {
  try {
    const res: any = await http.get('/system/health')
    const data = res?.data || res
    healthStatus.value = data?.overall || 'healthy'
  } catch {
    healthStatus.value = 'unknown'
  }
}

// Active auto-approve grants summary — drives the red "auto-approve active (N)"
// chip in the sidebar footer. Red (not green) is intentional: this is a
// security-reducing setting and the UI should keep reminding the user it's on.
const autoApproveSummary = ref<ActiveGrantsSummary | null>(null)
async function fetchAutoApproveSummary() {
  try {
    const res: any = await approvalApi.activeSummary()
    autoApproveSummary.value = res?.data || res
  } catch {
    autoApproveSummary.value = null
  }
}
function goAutoApproveSettings() {
  router.push('/settings/security/auto-approve')
}

// Sidebar attention signals — admin-only. Both `/agents` (stuck agents in the
// Live view) and `/security` (pending approvals) read from a shared 15s poller
// so multiple consumers don't multiply HTTP traffic.
const isAdminRole = computed(() => (localStorage.getItem('role') || 'user') === 'admin')
const { stuckAgents, pendingApprovals, failedWikiJobs } = useNotificationCenter()
const liveAlertActive = computed(() => isAdminRole.value && stuckAgents.value > 0)

// 移动端状态
const mobileMenuOpen = ref(false)
const userExplicitCollapse = ref(localStorage.getItem('mc-sidebar-collapsed') === 'true')

const isMobile = useIsMobile()
// 中等屏幕自动折叠（≤1024px）
const compactViewport = useMediaQuery('(max-width: 1024px)')

// Mobile breakpoint side effects: close the drawer / footer panel when the
// layout flips between mobile and desktop.
watch(isMobile, (mobile) => {
  if (!mobile) mobileMenuOpen.value = false
  if (mobile) footerPanelOpen.value = false
})

// Auto-collapse the sidebar on narrow desktop unless the user set it explicitly.
watch(compactViewport, (compact) => {
  if (!userExplicitCollapse.value) sidebarCollapsed.value = compact
}, { immediate: true })

const shortcutsHintText = computed(() =>
  `Ctrl+K ${t('nav.shortcutAgents')} | Ctrl+N ${t('nav.shortcutNew')}`,
)

function openAgentsMenu() {
  if (!workspaceStore.can('manage:agents' as never)) return
  if (route.path !== '/agents') router.push('/agents')
}

function fireNewChatShortcut() {
  if (route.path === '/chat') {
    window.dispatchEvent(new CustomEvent('mc:chat-shortcut', { detail: 'newChat' }))
  } else {
    router.push({ path: '/chat', query: { action: 'newChat' } })
  }
}

function isEditableTarget(el: EventTarget | null): boolean {
  if (!(el instanceof HTMLElement)) return false
  if (el.isContentEditable) return true
  const tag = el.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true
  return false
}

function onGlobalKeydown(e: KeyboardEvent) {
  const mod = e.metaKey || e.ctrlKey
  if (!mod || e.altKey) return
  const key = e.key.toLowerCase()
  if (key !== 'k' && key !== 'n') return
  // Ctrl+N within an editable field should keep its native behavior; Ctrl+K
  // is rarely used by browsers (Firefox uses it for search-bar focus), but we
  // still want to let the chat input handle native paste / undo unblocked.
  if (key === 'n' && isEditableTarget(e.target)) return
  e.preventDefault()
  if (key === 'k') {
    openAgentsMenu()
  } else {
    fireNewChatShortcut()
  }
}

onMounted(async () => {
  window.addEventListener('keydown', onGlobalKeydown)

  if (localStorage.getItem('mustChangePassword') === 'true') {
    showChangePassword.value = true
  }

  // Check onboarding status
  if (!usesUserCenter && !localStorage.getItem('mc-onboarding-done')) {
    try {
      const res: any = await setupApi.onboardingStatus()
      if (res?.data && !res.data.hasDefaultModel) {
        showOnboarding.value = true
      }
    } catch {
      // If endpoint doesn't exist yet, skip onboarding
    }
  }

  // Fetch initial health status for sidebar indicator
  fetchHealthStatus()
  // Auto-approve chip count. Cheap query (single SELECT COUNT) so we just
  // fetch on mount and on workspace switch (handled by router-view key change
  // which re-mounts the route subtree).
  fetchAutoApproveSummary()
  // Sidebar attention counts (live / security) are driven by
  // useNotificationCenter — it polls when admins are mounted.
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onGlobalKeydown)
})

function onNavClick() {
  if (isMobile.value) mobileMenuOpen.value = false
}

const username = computed(() => localStorage.getItem('nickname') || localStorage.getItem('username') || 'User')
const role = computed(() => localStorage.getItem('role') || 'user')
const userInitial = computed(() => username.value.charAt(0).toUpperCase())
const roleLabel = computed(() => role.value === 'admin' ? t('nav.roleAdmin') : t('nav.roleUser'))
const currentPageLabel = computed(() => {
  const matchedLabel = navGroups.value
    .flatMap(group => group.items)
    .find(item => route.path === item.path || route.path.startsWith(`${item.path}/`))
  return matchedLabel?.label || t('portal.workspace', '工作台')
})
const effectiveCollapsed = computed(() => sidebarCollapsed.value && !isMobile.value)
const sidebarToggleLabel = computed(() => sidebarCollapsed.value ? t('common.expandSidebar') : t('common.collapseSidebar'))
const currentLocaleValue = computed(() => currentLocale.value)

const themeOptions = computed<{ value: ThemeMode; label: string; icon: string }[]>(() => [
  {
    value: 'light',
    label: t('nav.themeLight'),
    icon: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="5"/><line x1="12" y1="1" x2="12" y2="3"/><line x1="12" y1="21" x2="12" y2="23"/><line x1="4.22" y1="4.22" x2="5.64" y2="5.64"/><line x1="18.36" y1="18.36" x2="19.78" y2="19.78"/><line x1="1" y1="12" x2="3" y2="12"/><line x1="21" y1="12" x2="23" y2="12"/><line x1="4.22" y1="19.78" x2="5.64" y2="18.36"/><line x1="18.36" y1="5.64" x2="19.78" y2="4.22"/></svg>',
  },
  {
    value: 'dark',
    label: t('nav.themeDark'),
    icon: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"/></svg>',
  },
  {
    value: 'system',
    label: t('nav.themeSystem'),
    icon: '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="2" y="3" width="20" height="14" rx="2"/><line x1="8" y1="21" x2="16" y2="21"/><line x1="12" y1="17" x2="12" y2="21"/></svg>',
  },
])

const localeOptions = computed<{ value: AppLocale; label: string; short: string }[]>(() => [
  { value: 'zh-CN', label: t('settings.languageOptions.zhCN'), short: '中' },
  { value: 'en-US', label: t('settings.languageOptions.enUS'), short: 'EN' },
])

// Capability-gated nav. Each item declares a capability or globalAdmin flag;
// useWorkspaceStore.can() decides visibility from the backend access set so
// the sidebar can't drift from the route guard or controller annotations.
type NavItem = {
  path: string
  label: string
  icon: string
  tooltip?: string
  requiredCapability?:
    | 'chat'
    | 'view:wiki'
    | 'view:memory'
    | 'view:dashboard'
    | 'manage:wiki'
    | 'manage:agents'
    | 'manage:skills'
    | 'manage:channels'
    | 'manage:models'
    | 'manage:security'
    | 'manage:settings'
  globalAdmin?: boolean
}

function filterNav(items: NavItem[]): NavItem[] {
  // Default deny while access is still loading — render an empty group rather
  // than flashing the full menu before refreshAccess() returns.
  if (!workspaceStore.accessLoaded) return []
  return items.filter((item) => {
    if (item.globalAdmin) return workspaceStore.isGlobalAdmin
    if (item.requiredCapability && !workspaceStore.can(item.requiredCapability as never)) return false
    return true
  })
}

const navGroups = computed(() => [
  {
    key: 'workspace',
    label: t('nav.workspace'),
    items: filterNav([
      {
        path: '/chat',
        label: t('nav.chat'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/></svg>`,
        requiredCapability: 'chat',
      },
      {
        path: '/agents',
        label: t('nav.projects'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 7a2 2 0 0 1 2-2h5l2 2h7a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"/><path d="M3 10h18"/></svg>`,
        globalAdmin: true,
      },
      {
        path: '/wiki',
        label: t('nav.knowledge'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"/><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"/><line x1="8" y1="7" x2="16" y2="7"/><line x1="8" y1="11" x2="14" y2="11"/></svg>`,
        requiredCapability: 'view:wiki',
      },
      {
        path: '/settings/mdm',
        label: t('nav.mdm'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M3 3h18v18H3z"/><path d="M3 9h18"/><path d="M3 15h18"/><path d="M9 3v18"/></svg>`,
        globalAdmin: true,
      },
      {
        path: '/settings/skills',
        label: t('nav.market'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 9l2-5h14l2 5"/><path d="M5 13v7h14v-7"/><path d="M9 20v-5h6v5"/><path d="M3 9a3 3 0 0 0 6 0 3 3 0 0 0 6 0 3 3 0 0 0 6 0"/></svg>`,
        globalAdmin: true,
      },
    ] as NavItem[]),
  },
  {
    key: 'system',
    label: t('nav.support'),
    items: filterNav([
      {
        path: '/settings',
        label: t('nav.settings'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="3"/><path d="M19.07 4.93a10 10 0 0 1 0 14.14M4.93 4.93a10 10 0 0 0 0 14.14"/></svg>`,
      },
      {
        path: '/docs',
        label: t('nav.docs'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M2 3h6a4 4 0 0 1 4 4v14a3 3 0 0 0-3-3H2z"/><path d="M22 3h-6a4 4 0 0 0-4 4v14a3 3 0 0 1 3-3h7z"/></svg>`,
      },
    ] as NavItem[]),
  },
].filter((group) => group.items.length > 0))

function toggleSidebar() {
  sidebarCollapsed.value = !sidebarCollapsed.value
  userExplicitCollapse.value = sidebarCollapsed.value
  localStorage.setItem('mc-sidebar-collapsed', String(sidebarCollapsed.value))
  if (!sidebarCollapsed.value) {
    footerPanelOpen.value = false
  }
}

function isNavItemActive(item: { path: string; label: string }) {
  if (item.path === '/settings') {
    return route.path.startsWith('/settings') && route.path !== '/settings/skills'
  }
  if (item.path === '/settings/skills') {
    return route.path === '/settings/skills'
  }
  if (item.path === '/security') {
    return route.path.startsWith('/security')
  }
  if (item.path === '/docs') {
    return route.path.startsWith('/docs')
  }
  return route.path === item.path
}

const showChangePassword = ref(false)

// 反馈相关
const showFeedback = ref(false)
const feedbackType = ref('bug')
const feedbackContent = ref('')
const feedbackContact = ref('')

function submitFeedback() {
  if (!feedbackContent.value.trim()) return
  // TODO: 这里可以调用API提交反馈
  console.log({
    type: feedbackType.value,
    content: feedbackContent.value,
    contact: feedbackContact.value,
  })
  // 重置表单
  feedbackType.value = 'bug'
  feedbackContent.value = ''
  feedbackContact.value = ''
  showFeedback.value = false
  // 提示用户（如果有toast组件可以使用）
  alert('感谢您的反馈！')
}

async function logout() {
  try {
    // 用户中心模式走 Spring Security 的 /logout（POST）：真正注销 PORTAL_SESSION
    // 并移除 OAuth2 授权客户端；JWT 模式才撤销本地 token（/api/v1/auth/logout）。
    if (usesUserCenter) {
      await logoutPortal()
      return
    }
    if (!await revokeCurrentLogin()) return
  } catch (error: any) {
    mcToast.error('服务端退出失败，请重试；登录凭证尚未确认撤销。')
    return
  }
  workspaceStore.resetForAccount()
  // 刷新页面而非 router.push：确保 keepAlive 缓存的 ChatConsole、
  // 模块级变量（cachedAgents 等）全部清空，杜绝跨用户数据泄漏。
  window.location.href = appPath('/login')
}

async function changeLocale(locale: AppLocale) {
  await applyLocale(locale)
  footerPanelOpen.value = false
  try {
    await settingsApi.update({ language: locale })
  } catch {
    // keep local preference even if backend persistence fails
  }
}

watch(() => route.fullPath, () => {
  footerPanelOpen.value = false
  if (isMobile.value) mobileMenuOpen.value = false
})

watch(() => sidebarCollapsed.value, (collapsed) => {
  if (!collapsed) footerPanelOpen.value = false
})

watch(() => workspaceStore.currentWorkspaceId, () => {
  footerPanelOpen.value = false
})
</script>

<style scoped>
.app-layout {
  display: flex;
  flex-direction: column;
  height: 100vh;
  background: var(--mc-bg);
  overflow: hidden;
  position: relative;
}

.app-layout::before {
  display: none;
}

:global(html.dark) .app-layout::before {
  background:
    radial-gradient(circle at top left, rgba(235, 143, 101, 0.14), transparent 24%),
    radial-gradient(circle at bottom right, rgba(92, 166, 157, 0.08), transparent 20%);
}

.portal-header {
  height: 60px;
  min-height: 60px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px 0 26px;
  background: var(--mc-bg-elevated);
  border-bottom: 1px solid var(--mc-border-light);
  position: relative;
  z-index: 120;
}

.portal-brand {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  color: var(--mc-text-primary);
  text-decoration: none;
  font-size: 18px;
  font-weight: 750;
  letter-spacing: -0.02em;
}

.portal-brand-icon {
  width: 38px;
  height: 38px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.portal-brand-icon img,
.portal-nav-link svg {
  width: 100%;
  height: 100%;
}

.portal-brand-icon img {
  display: block;
  object-fit: contain;
}

.portal-shortcuts { display: flex; align-items: center; gap: 18px; min-width: 0; overflow-x: auto; }
.portal-nav {
  display: flex;
  align-items: center;
  gap: 20px;
  height: 100%;
  color: var(--mc-text-secondary);
  flex-shrink: 1;
  min-width: 0;
  max-width: 70%;
  overflow: visible;
}

.portal-nav-link {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  height: 100%;
  color: inherit;
  text-decoration: none;
  font-size: 14px;
  font-weight: 600;
  transition: color 0.15s ease;
}

.portal-nav-link svg {
  width: 17px;
  height: 17px;
}

.portal-nav-link:hover,
.portal-nav-link.router-link-active {
  color: var(--mc-primary);
}

.portal-version {
  font-size: 12px;
  color: var(--mc-text-tertiary);
}

.portal-account {
  position: relative;
}

.portal-avatar {
  width: 36px;
  height: 36px;
  border: none;
  border-radius: 50%;
  background: var(--mc-primary);
  color: #fff;
  font-size: 14px;
  font-weight: 700;
  cursor: pointer;
  box-shadow: 0 4px 10px color-mix(in srgb, var(--mc-primary) 24%, transparent);
}

.portal-account-menu {
  position: absolute;
  top: calc(100% + 10px);
  right: 0;
  width: 210px;
  padding: 8px;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border);
  border-radius: 12px;
  box-shadow: 0 14px 34px rgba(15, 23, 42, 0.14);
}

.portal-account-summary {
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 9px 10px 11px;
  border-bottom: 1px solid var(--mc-border-light);
  margin-bottom: 5px;
}

.portal-account-summary strong {
  color: var(--mc-text-primary);
  font-size: 13px;
}

.portal-account-summary span {
  color: var(--mc-text-tertiary);
  font-size: 11px;
}

.portal-account-action {
  width: 100%;
  display: flex;
  align-items: center;
  padding: 9px 10px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--mc-text-secondary);
  text-decoration: none;
  font: inherit;
  font-size: 13px;
  cursor: pointer;
}

.portal-account-action:hover {
  background: var(--mc-bg-muted);
  color: var(--mc-text-primary);
}

.portal-account-action--danger:hover {
  color: var(--mc-danger);
}

.portal-account-options {
  display: flex;
  gap: 5px;
  padding: 7px 9px;
  border-top: 1px solid var(--mc-border-light);
  border-bottom: 1px solid var(--mc-border-light);
}

.portal-account-options button {
  flex: 1;
  height: 27px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 1px solid var(--mc-border);
  border-radius: 7px;
  color: var(--mc-text-tertiary);
  background: var(--mc-bg-elevated);
  font-size: 10px;
  cursor: pointer;
}

.portal-account-options button.active {
  border-color: var(--mc-primary);
  color: var(--mc-primary);
  background: var(--mc-primary-bg);
}

/* ===== 侧边栏 ===== */
.sidebar {
  width: 248px;
  min-width: 248px;
  margin: 0;
  background: var(--mc-sidebar-bg);
  border: 1px solid var(--mc-sidebar-border);
  border-width: 0 1px 0 0;
  border-radius: 0;
  box-shadow: none;
  display: none;
  flex-direction: column;
  transition: width 0.2s ease, min-width 0.2s ease;
  overflow: hidden;
  position: relative;
  z-index: 1;
}

.sidebar.collapsed {
  width: 74px;
  min-width: 74px;
}

.sidebar::before {
  display: none;
}

.sidebar-logo {
  display: flex;
  align-items: center;
  padding: 14px 14px 12px;
  border-bottom: 1px solid var(--mc-border-light);
  gap: 12px;
  min-height: 58px;
}

.sidebar.collapsed .sidebar-logo {
  flex-direction: column;
  justify-content: center;
  padding: 12px 10px;
  gap: 6px;
  min-height: 92px;
}

.logo-icon {
  width: 36px;
  height: 36px;
  border-radius: 8px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  overflow: hidden;
  background: var(--mc-primary-bg);
  border: 1px solid rgba(47, 107, 255, 0.14);
}

.logo-img {
  width: 30px;
  height: 30px;
  object-fit: contain;
  filter: none;
}

.logo-emoji { font-size: 16px; }

.logo-text { flex: 1; overflow: hidden; }

.logo-name {
  display: block;
  font-size: 16px;
  font-weight: 800;
  color: var(--mc-sidebar-logo-name);
  white-space: nowrap;
  letter-spacing: -0.03em;
}

.logo-name-highlight {
  color: var(--mc-primary);
}

.logo-version {
  display: block;
  font-size: 10px;
  color: var(--mc-text-tertiary);
  letter-spacing: 0.04em;
  text-transform: uppercase;
}

.collapse-btn {
  width: 28px;
  height: 28px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted);
  cursor: pointer;
  color: var(--mc-text-tertiary);
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 10px;
  flex-shrink: 0;
  padding: 0;
  margin-left: auto;
}

.collapse-btn:hover {
  background: var(--mc-sidebar-hover);
  color: var(--mc-text-primary);
}

.sidebar.collapsed .collapse-btn {
  width: 32px;
  height: 32px;
  margin-left: 0;
  background: var(--mc-bg-sunken);
  border: 1px solid var(--mc-border-light);
  color: var(--mc-sidebar-text-active);
}

.sidebar.collapsed .collapse-btn:hover {
  background: var(--mc-sidebar-hover);
  border-color: var(--mc-border);
}

/* 导航 */
.sidebar-nav {
  flex: 1;
  overflow-y: auto;
  padding: 8px 0 4px;
  scrollbar-width: none;
}

.sidebar-nav::-webkit-scrollbar { width: 4px; }
.sidebar-nav::-webkit-scrollbar-thumb { background: var(--mc-border); border-radius: 2px; }
.sidebar-nav::-webkit-scrollbar { display: none; }

.nav-group { margin-bottom: 2px; }

.nav-group-title {
  padding: 8px 18px 4px;
  font-size: 10px;
  font-weight: 600;
  color: var(--mc-sidebar-group-title);
  text-transform: uppercase;
  letter-spacing: 0.1em;
  white-space: nowrap;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  color: var(--mc-sidebar-text);
  text-decoration: none;
  font-size: 13px;
  border-radius: 8px;
  margin: 2px 10px;
  transition: all 0.15s ease;
  white-space: nowrap;
  overflow: hidden;
  position: relative;
}

.nav-item:hover {
  background: var(--mc-sidebar-hover);
  color: var(--mc-text-primary);
}

.nav-item.active {
  background: var(--mc-sidebar-active);
  color: var(--mc-sidebar-text-active);
  font-weight: 600;
  box-shadow: inset 3px 0 0 var(--mc-primary);
}

/* Active indicator bar removed — active state uses bg color + font weight only */

/* Collapsed rail: the label is hidden, so center the lone icon on the
   sidebar's vertical axis instead of leaving it left-aligned by the
   nav-item's horizontal padding. */
.sidebar.collapsed .nav-item {
  justify-content: center;
  gap: 0;
}

.nav-icon { display: flex; align-items: center; flex-shrink: 0; }
.nav-label { overflow: hidden; text-overflow: ellipsis; }

/* 底部 */
.sidebar-footer {
  border-top: 1px solid var(--mc-border-light);
  padding: 10px 12px 12px;
  background: var(--mc-sidebar-footer-bg);
  backdrop-filter: blur(14px);
  position: relative;
}
/* 帮助按钮 */
.footer-help-btn {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 10px 12px;
  margin-bottom: 8px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-elevated);
  border-radius: 12px;
  cursor: pointer;
  color: var(--mc-text-secondary);
  font-size: 13px;
  transition: all 0.15s;
}

.footer-help-btn:hover {
  background: var(--mc-primary-bg);
  border-color: var(--mc-primary);
  color: var(--mc-primary);
}

.footer-help-btn svg {
  flex-shrink: 0;
}

/* Status row: doctor health + (optional) auto-approve chip side by side, so
   the footer never gives up a whole banner-row for a single state badge. When
   the chip is hidden, .health-indicator naturally expands back to full width. */
.footer-status-row {
  display: flex;
  gap: 8px;
  width: 100%;
  margin-bottom: 8px;
}
.health-indicator {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1 1 auto;
  min-width: 0;
  padding: 8px 10px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted);
  border-radius: 12px;
  cursor: pointer;
  color: var(--mc-text-secondary);
  font-size: 12px;
}
.health-indicator:hover { background: var(--mc-bg-sunken); }
.health-indicator .health-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* When the chip is showing, the health card yields half of the row so the
   two states stay visually balanced. */
.health-indicator.is-half { flex: 1 1 50%; }

/*
  Auto-approve chip — persistent indicator that this workspace currently has
  at least one active auto-approve rule. Designed to be informative, not
  alarming: a soft danger-tinted pill with a steady pulse on the dot, sized
  to fit beside the doctor indicator on one row. Colors come from the
  mateclaw token system (`var(--mc-danger-*)`), so dark mode picks up the
  appropriate dim variants automatically.
*/
.auto-approve-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex: 1 1 50%;
  min-width: 0;
  padding: 8px 10px;
  border: 1px solid var(--mc-danger-border, rgba(192, 57, 43, 0.4));
  background: var(--mc-danger-bg, rgba(192, 57, 43, 0.12));
  color: var(--mc-danger, #C0392B);
  border-radius: 12px;
  cursor: pointer;
  font-size: 12px;
  font-weight: 600;
  line-height: 1.2;
  transition: background-color 0.15s, border-color 0.15s;
}
.auto-approve-chip:hover {
  background: var(--mc-danger-bg, rgba(192, 57, 43, 0.18));
  border-color: var(--mc-danger, #C0392B);
}
.auto-approve-chip__label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* Small live-status dot that gently pulses to suggest "this is active right
   now" without being aggressive about it. The animation pauses when the user
   prefers reduced motion. */
.auto-approve-chip__dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--mc-danger, #C0392B);
  box-shadow: 0 0 0 0 var(--mc-danger, #C0392B);
  animation: auto-approve-pulse 2.4s ease-in-out infinite;
  flex-shrink: 0;
}
@keyframes auto-approve-pulse {
  0%   { box-shadow: 0 0 0 0 var(--mc-danger, #C0392B); opacity: 1; }
  60%  { box-shadow: 0 0 0 6px transparent; opacity: 0.6; }
  100% { box-shadow: 0 0 0 0 transparent; opacity: 1; }
}
@media (prefers-reduced-motion: reduce) {
  .auto-approve-chip__dot { animation: none; }
}
.health-dot { width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0; }
.health-indicator.healthy .health-dot { background: var(--mc-success); }
.health-indicator.warning .health-dot { background: var(--mc-primary); }
.health-indicator.error .health-dot { background: var(--mc-danger); }
.health-indicator.unknown .health-dot { background: var(--mc-text-tertiary); }

.sidebar-utility-card {
  margin-bottom: 8px;
  padding: 8px 10px;
  border-radius: 16px;
  border: 1px solid var(--mc-border-light);
  background: color-mix(in srgb, var(--mc-sidebar-footer-bg) 74%, transparent);
}

.compact-utility-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.compact-utility-row + .compact-utility-row {
  margin-top: 6px;
}

.compact-utility-title {
  font-size: 10px;
  font-weight: 700;
  color: var(--mc-text-secondary);
  letter-spacing: 0.04em;
  white-space: nowrap;
}

.utility-label { font-size: 10px; font-weight: 700; text-transform: uppercase; letter-spacing: 0.12em; color: var(--mc-text-tertiary); margin: 0 0 8px; padding-left: 2px; }

.shortcuts-hint {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 4px 6px;
  margin-top: 8px;
  padding: 4px 6px;
  font-size: 10px;
  color: var(--mc-text-tertiary);
  letter-spacing: 0.02em;
  user-select: none;
}
.shortcuts-hint kbd {
  display: inline-flex;
  align-items: center;
  padding: 1px 5px;
  border-radius: 4px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  font-family: inherit;
  font-size: 9.5px;
  font-weight: 600;
  line-height: 1.4;
}
.shortcuts-hint__sep {
  opacity: 0.45;
}

/* 主题切换 */
.theme-toggle-row {
  display: flex;
  gap: 2px;
  background: var(--mc-bg-muted);
  border-radius: 14px;
  padding: 4px;
  margin-bottom: 12px;
  border: 1px solid var(--mc-border-light);
}

.theme-toggle-row--compact {
  margin-bottom: 0;
  padding: 2px;
  gap: 3px;
  border-radius: 999px;
}

.language-toggle-row {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.language-toggle-row--compact {
  display: flex;
  gap: 6px;
}

.theme-btn {
  flex: 1;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  padding: 5px 4px;
  border: none;
  background: transparent;
  color: var(--mc-text-tertiary);
  border-radius: 6px;
  cursor: pointer;
  font-size: 11px;
  transition: all 0.15s ease;
  white-space: nowrap;
}

.theme-btn--compact {
  width: 28px;
  height: 28px;
  padding: 0;
  border-radius: 999px;
  flex: 0 0 auto;
}

.theme-btn:hover {
  color: var(--mc-text-secondary);
}

.theme-btn.active {
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
  box-shadow: var(--mc-shadow-soft);
}

.theme-btn-label {
  overflow: hidden;
  text-overflow: ellipsis;
}

.language-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  justify-content: flex-start;
  width: 100%;
  padding: 10px 12px;
  border-radius: 14px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  cursor: pointer;
  transition: all 0.15s ease;
  font-size: 12px;
  font-weight: 600;
}

.language-btn:hover {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
}

.language-btn.active {
  border-color: rgba(217, 109, 70, 0.18);
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
}

.language-abbr {
  width: 24px;
  height: 24px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 8px;
  background: var(--mc-panel-raised);
  color: inherit;
  font-size: 11px;
  font-weight: 800;
  flex-shrink: 0;
}

.language-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.language-btn--compact {
  width: 34px;
  min-width: 34px;
  justify-content: center;
  padding: 4px 0;
  border-radius: 999px;
}

.language-btn--compact .language-abbr {
  width: 20px;
  height: 20px;
  font-size: 10px;
}

.user-info {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 9px;
  border-radius: 14px;
  background: var(--mc-bg-muted);
  border: 1px solid var(--mc-border-light);
}

.user-avatar {
  width: 30px;
  height: 30px;
  background: linear-gradient(135deg, var(--mc-primary), var(--mc-accent));
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: white;
  font-size: 13px;
  font-weight: 600;
  flex-shrink: 0;
}

.user-detail { flex: 1; overflow: hidden; }

.user-name {
  font-size: 12px;
  font-weight: 500;
  color: var(--mc-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.user-role { font-size: 10px; color: var(--mc-text-tertiary); }

.change-password-btn,
.logout-btn {
  width: 26px;
  height: 26px;
  border: none;
  background: none;
  cursor: pointer;
  color: var(--mc-text-tertiary);
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: 4px;
  padding: 0;
  flex-shrink: 0;
}

.change-password-btn:hover {
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
}

.logout-btn:hover {
  background: var(--mc-danger-bg);
  color: var(--mc-danger);
}

.collapsed-footer-actions {
  display: flex;
  flex-direction: column;
  gap: 10px;
  align-items: center;
}

.footer-icon-btn {
  width: 42px;
  height: 42px;
  border-radius: 14px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all 0.15s ease;
}

.footer-icon-btn:hover {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
}

.footer-icon-btn.healthy .health-dot { background: var(--mc-success); }
.footer-icon-btn.warning .health-dot { background: var(--mc-primary); }
.footer-icon-btn.error .health-dot { background: var(--mc-danger); }
.footer-icon-btn.unknown .health-dot { background: var(--mc-text-tertiary); }

.footer-icon-btn--accent {
  color: var(--mc-primary);
  background: var(--mc-primary-bg);
  border-color: rgba(217, 109, 70, 0.18);
}

.sidebar-utility-panel {
  position: absolute;
  left: calc(100% + 14px);
  bottom: 16px;
  width: 236px;
  padding: 14px;
  border-radius: 22px;
  background: var(--mc-sidebar-floating-bg);
  border: 1px solid var(--mc-border);
  box-shadow: var(--mc-shadow-medium);
  display: flex;
  flex-direction: column;
  gap: 14px;
  backdrop-filter: blur(18px);
}

.panel-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.panel-option-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.panel-option-btn {
  width: 100%;
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 14px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  cursor: pointer;
  font-size: 13px;
  font-weight: 600;
  transition: all 0.15s ease;
}

.panel-option-btn:hover {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
}

.panel-option-btn.active {
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
  border-color: rgba(217, 109, 70, 0.18);
}

.panel-option-icon {
  width: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.panel-user {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px;
  border-radius: 16px;
  background: var(--mc-bg-muted);
  border: 1px solid var(--mc-border-light);
}

.panel-user-meta {
  min-width: 0;
  flex: 1;
}

.logout-btn--panel {
  flex-shrink: 0;
}

/* ===== 主内容区 ===== */
.main-content {
  flex: 1;
  min-height: 0;
  width: 100%;
  flex: 1;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  min-width: 0;
  position: relative;
  z-index: 1;
  padding: 0;
}

.portal-context-bar {
  height: 44px;
  min-height: 44px;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 0 18px;
  background: var(--mc-bg-elevated);
  border-bottom: 1px solid var(--mc-border-light);
  position: relative;
  z-index: 10;
}

.portal-back-btn {
  height: 30px;
  padding: 0 9px 0 6px;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 1px solid var(--mc-border);
  border-radius: 7px;
  background: var(--mc-bg-elevated);
  color: var(--mc-text-secondary);
  font-size: 12px;
  cursor: pointer;
  transition: color 0.15s ease, border-color 0.15s ease, background 0.15s ease;
}

.portal-back-btn:hover {
  color: var(--mc-primary);
  border-color: color-mix(in srgb, var(--mc-primary) 40%, var(--mc-border));
  background: var(--mc-primary-bg);
}

.portal-back-btn svg {
  width: 17px;
  height: 17px;
}

.portal-context-title {
  color: var(--mc-text-tertiary);
  font-size: 12px;
}

.route-content {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.route-content > :deep(*) {
  flex: 1;
  min-height: 0;
}

/* ===== 移动端元素（桌面端隐藏） ===== */
.sidebar-backdrop {
  display: none;
}

.mobile-topbar {
  display: none;
}

/* 动画 */
.fade-enter-active,
.fade-leave-active { transition: opacity 0.15s ease; }
.fade-enter-from,
.fade-leave-to { opacity: 0; }

/* ===== 中等屏幕适配 ===== */
@media (max-width: 1200px) {
  .portal-version {
    display: none;
  }
}

/* ===== 移动端适配 ===== */
@media (max-width: 768px) {
  .portal-header {
    height: 54px;
    min-height: 54px;
    padding: 0 14px;
  }

  .portal-brand-name {
    font-size: 16px;
  }

  .portal-nav {
    gap: 12px;
  }

  .portal-nav-link span,
  .portal-version {
    display: none;
  }

  .portal-nav-link--help {
    display: none;
  }

  .portal-nav-link {
    height: 36px;
  }

  .sidebar {
    display: flex;
  }

  .mobile-topbar {
    display: none !important;
  }
  .sidebar {
    position: fixed;
    left: 0;
    top: 0;
    bottom: 0;
    z-index: 1000;
    width: 260px;
    min-width: 260px;
    margin: 10px;
    transform: translateX(-100%);
    transition: transform 0.25s ease;
    box-shadow: var(--mc-shadow-medium);
  }

  .sidebar.mobile-open {
    transform: translateX(0);
    box-shadow: 4px 0 24px rgba(0, 0, 0, 0.15);
  }

  .sidebar.collapsed {
    width: 260px;
    min-width: 260px;
  }

  .collapse-btn {
    display: none;
  }

  .sidebar-backdrop {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 999;
    background: rgba(0, 0, 0, 0.3);
  }

  .mobile-topbar {
    display: flex;
    align-items: center;
    gap: 10px;
    margin: 0 0 12px;
    padding: 12px 14px;
    background: var(--mc-surface-overlay);
    border: 1px solid var(--mc-border);
    border-radius: 18px;
    box-shadow: var(--mc-shadow-soft);
    flex-shrink: 0;
  }

  .mobile-topbar-title {
    font-size: 16px;
    font-weight: 700;
    color: var(--mc-text-primary);
  }

  .mobile-menu-btn {
    width: 36px;
    height: 36px;
    border: 1px solid var(--mc-border);
    background: var(--mc-bg-elevated);
    border-radius: 8px;
    cursor: pointer;
    display: flex;
    align-items: center;
    justify-content: center;
    color: var(--mc-text-primary);
    flex-shrink: 0;
  }

  .mobile-menu-btn:hover {
    background: var(--mc-bg-sunken);
  }

  .sidebar-utility-panel {
    display: none;
  }

  .sidebar-utility-card {
    padding: 10px;
  }

  .compact-utility-row {
    flex-direction: column;
    align-items: stretch;
  }

  .theme-toggle-row--compact,
  .language-toggle-row--compact {
    width: 100%;
    justify-content: stretch;
  }

  .theme-btn--compact,
  .language-btn--compact {
    flex: 1;
    width: auto;
  }

  .sidebar-footer {
    background: transparent;
    backdrop-filter: none;
  }
}

@media (max-width: 480px) {
  .mobile-topbar {
    padding: 8px 10px;
    margin: 0 0 8px;
    border-radius: 12px;
    gap: 8px;
  }

  .mobile-topbar-title {
    font-size: 14px;
  }

  .mobile-menu-btn {
    width: 32px;
    height: 32px;
  }

  .main-content {
    padding: 8px;
  }
}

/* 反馈弹窗样式 */
.modal-overlay {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.5);
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 2000;
  padding: 20px;
}

.modal-content {
  padding: 24px;
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border);
  border-radius: 16px;
  width: 100%;
  max-width: 500px;
  max-height: 80vh;
  overflow-y: auto;
  box-shadow: 0 20px 60px rgba(0, 0, 0, 0.15);
}

.modal-title {
  font-size: 18px;
  font-weight: 600;
  color: var(--mc-text-primary);
  margin: 0 0 20px;
}

.feedback-form {
  display: flex;
  flex-direction: column;
  gap: 16px;
  margin-bottom: 20px;
}

.form-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.form-group label {
  font-size: 13px;
  font-weight: 500;
  color: var(--mc-text-secondary);
}

.form-select,
.form-input,
.form-textarea {
  padding: 10px 12px;
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
  font-size: 14px;
  outline: none;
  font-family: inherit;
}

.form-select:focus,
.form-input:focus,
.form-textarea:focus {
  border-color: var(--mc-primary);
  box-shadow: 0 0 0 2px rgba(217, 119, 87, 0.1);
}

.form-textarea {
  resize: vertical;
  min-height: 120px;
}

.modal-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}

.btn-secondary,
.btn-primary {
  padding: 8px 16px;
  border-radius: 8px;
  font-size: 14px;
  font-weight: 500;
  cursor: pointer;
  border: none;
}

.btn-secondary {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
  border: 1px solid var(--mc-border);
}

.btn-secondary:hover {
  background: var(--mc-bg-muted);
}

.btn-primary {
  background: var(--mc-primary);
  color: white;
}

.btn-primary:hover:not(:disabled) {
  background: var(--mc-primary-hover);
}

.btn-primary:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.modal-fade-enter-active,
.modal-fade-leave-active {
  transition: opacity 0.2s ease;
}

.modal-fade-enter-from,
.modal-fade-leave-to {
  opacity: 0;
}

.modal-fade-enter-active .modal-content,
.modal-fade-leave-active .modal-content {
  transition: transform 0.2s ease;
}

.modal-fade-enter-from .modal-content,
.modal-fade-leave-to .modal-content {
  transform: scale(0.95);
}
</style>
