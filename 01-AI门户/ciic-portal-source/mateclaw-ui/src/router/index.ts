import { loadPortalSession } from '@/utils/auth'
import { createRouter, createWebHistory } from 'vue-router'
import type { Capability } from '@/composables/capabilities'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { productFeatures } from '@/config/productFeatures'

// Augment vue-router's RouteMeta so each route can declare its capability gate.
declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    keepAlive?: boolean
    requireAdmin?: boolean
    requiredCapability?: Capability
    workspaceUi?: boolean
  }
}

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes: [
    {
      path: '/',
      component: () => import('@/views/layout/MainLayout.vue'),
      redirect: '/chat',
      children: [
        // ==================== Core ====================
        {
          path: 'chat',
          name: 'Chat',
          component: () => import('@/views/ChatConsole.vue'),
          meta: { title: 'Chat', requiredCapability: 'chat', keepAlive: true },
        },
        {
          path: 'dashboard',
          name: 'Dashboard',
          component: () => import('@/views/Dashboard.vue'),
          meta: { title: 'Dashboard', requiredCapability: 'view:dashboard' },
        },
        {
          path: 'mdm',
          redirect: '/settings/mdm',
        },
        {
          path: 'agents',
          name: 'DefaultAgentConfiguration',
          component: () => import('@/views/Agents.vue'),
          meta: { title: 'Default Agent Configuration', requireAdmin: true, requiredCapability: 'manage:agents' },
        },
        {
          path: 'agents/create',
          redirect: '/agents',
        },
        {
          // Legacy employee-runtime link now lands on the single agent config.
          path: 'backstage',
          redirect: '/agents',
        },
        {
          // Optional :kbId path param so an open knowledge base survives a
          // manual page refresh (without it, reload drops back to the library
          // list). The legacy ?kbId=&slug= query form still resolves here too.
          path: 'wiki/:kbId?',
          name: 'Wiki',
          component: () => import('@/views/Wiki/index.vue'),
          meta: { title: 'Wiki', requiredCapability: 'view:wiki' },
        },
        {
          path: 'memory',
          name: 'Memory',
          component: () => import('@/views/Memory/index.vue'),
          meta: { title: 'Memory', requiredCapability: 'view:memory' },
        },
        {
          // 内置帮助文档查看器。:slug? 让刷新 / 收藏能恢复当前文档。
          // 不加 requiredCapability —— 所有登录用户可见。
          path: 'docs/:slug?',
          name: 'Docs',
          component: () => import('@/views/Docs/index.vue'),
          meta: { title: 'Docs' },
        },
        {
          // 教程页面
          path: 'help',
          name: 'HelpTutorial',
          component: () => import('@/views/HelpTutorial.vue'),
          meta: { title: 'Help' },
        },
        // ==================== Connect ====================
        {
          path: 'channels',
          redirect: '/settings/channels',
        },
        {
          path: 'skills',
          redirect: '/settings/skills',
        },
        // Tools 顶层入口已降级到 Settings ▸ Tools (Catalog) (RFC-090 Phase 1)
        // 旧路径 /tools 由下方 redirect 兼容
        {
          path: 'activity',
          redirect: '/settings/activity',
        },
        // RFC-091: Skill 模板库 + 创作向导
        {
          path: 'skills/templates',
          name: 'SkillTemplates',
          component: () => import('@/views/SkillTemplates.vue'),
          meta: { title: 'Skill Templates', requireAdmin: true, requiredCapability: 'manage:skills' },
        },
        {
          path: 'plugins',
          redirect: '/settings/plugins',
        },
        // ==================== Settings (absorbs advanced pages) ====================
        {
          path: 'settings',
          component: () => import('@/views/Settings/Layout.vue'),
          // Dashboard is readable by workspace members, while Models requires
          // admin-level manage:models. Using Dashboard as the landing page
          // keeps the shared Settings entry usable for both roles.
          redirect: '/settings/dashboard',
          children: [
            {
              path: 'mdm',
              name: 'MdmManagement',
              component: () => import('@/views/MdmManagement.vue'),
              meta: { title: '主数据管理', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'models',
              name: 'SettingsModels',
              component: () => import('@/views/Settings/Models/index.vue'),
              meta: { title: 'Settings - Models', requireAdmin: true, requiredCapability: 'manage:models' },
            },
            {
              path: 'agents',
              name: 'SettingsAgents',
              component: () => import('@/views/Agents.vue'),
              meta: { title: 'Settings - Agent Configuration', requireAdmin: true, requiredCapability: 'manage:agents' },
            },
            {
              path: 'dashboard',
              name: 'SettingsDashboard',
              component: () => import('@/views/Dashboard.vue'),
              meta: { title: 'Settings - Dashboard', requiredCapability: 'view:dashboard' },
            },
            {
              path: 'memory',
              name: 'SettingsMemory',
              component: () => import('@/views/Memory/index.vue'),
              meta: { title: 'Settings - Memory', requiredCapability: 'view:memory' },
            },
            {
              path: 'system',
              name: 'SettingsSystem',
              component: () => import('@/views/Settings/System/index.vue'),
              meta: { title: 'Settings - System', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'portal-links',
              name: 'SettingsPortalLinks',
              component: () => import('@/views/Settings/PortalLinks/index.vue'),
              meta: { title: 'Settings - Portal Links', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'portal-tools',
              name: 'SettingsPortalTools',
              component: () => import('@/views/Settings/PortalTools/index.vue'),
              meta: { title: 'Settings - Portal Tools', requiredCapability: 'chat' },
            },
            {
              path: 'image',
              name: 'SettingsImage',
              component: () => import('@/views/Settings/Image/index.vue'),
              meta: { title: 'Settings - Image', requireAdmin: true, requiredCapability: 'manage:models' },
            },
            {
              path: 'tts',
              name: 'SettingsTts',
              component: () => import('@/views/Settings/Tts/index.vue'),
              meta: { title: 'Settings - TTS', requireAdmin: true, requiredCapability: 'manage:models' },
            },
            {
              path: 'stt',
              name: 'SettingsStt',
              component: () => import('@/views/Settings/Stt/index.vue'),
              meta: { title: 'Settings - STT', requireAdmin: true, requiredCapability: 'manage:models' },
            },
            {
              path: 'music',
              name: 'SettingsMusic',
              component: () => import('@/views/Settings/Music/index.vue'),
              meta: { title: 'Settings - Music', requireAdmin: true, requiredCapability: 'manage:models' },
            },
            {
              path: 'video',
              name: 'SettingsVideo',
              component: () => import('@/views/Settings/Video/index.vue'),
              meta: { title: 'Settings - Video', requireAdmin: true, requiredCapability: 'manage:models' },
            },
            {
              path: 'model3d',
              name: 'SettingsModel3D',
              component: () => import('@/views/Settings/Model3D/index.vue'),
              meta: { title: 'Settings - 3D Model', requireAdmin: true, requiredCapability: 'manage:models' },
            },
            // Workspace management
            {
              path: 'workspaces',
              name: 'SettingsWorkspaces',
              component: () => import('@/views/Security/Workspaces/index.vue'),
              meta: { title: 'Settings - Workspaces', requiredCapability: 'view:memory', workspaceUi: true },
            },
            {
              path: 'users',
              name: 'SettingsUsers',
              component: () => import('@/views/Security/Users/index.vue'),
              meta: { title: 'Settings - Users', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'members',
              redirect: '/settings/workspaces',
            },
            // Product capabilities and governance, intentionally kept out of
            // the home navigation so the primary surface stays focused.
            {
              path: 'channels',
              name: 'SettingsChannels',
              component: () => import('@/views/Channels.vue'),
              meta: { title: 'Settings - Channels', requireAdmin: true, requiredCapability: 'manage:channels' },
            },
            {
              path: 'skills',
              name: 'SettingsSkills',
              component: () => import('@/views/SkillMarket.vue'),
              meta: { title: 'Settings - Skills', requireAdmin: true, requiredCapability: 'manage:skills' },
            },
            {
              path: 'plugins',
              name: 'SettingsPlugins',
              component: () => import('@/views/Plugins.vue'),
              meta: { title: 'Settings - Plugins', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'activity',
              name: 'SettingsActivity',
              component: () => import('@/views/Security/Activity/index.vue'),
              meta: { title: 'Settings - Activity', requireAdmin: true, requiredCapability: 'manage:security' },
            },
            {
              path: 'security',
              component: () => import('@/views/Security/Layout.vue'),
              meta: { requireAdmin: true },
              redirect: '/settings/security/tool-guard',
              children: [
                {
                  path: 'tool-guard',
                  name: 'SettingsSecurityToolGuard',
                  component: () => import('@/views/Security/ToolGuard/index.vue'),
                  meta: { title: 'Settings - Security - Tool Guard', requiredCapability: 'manage:security' },
                },
                {
                  path: 'file-guard',
                  name: 'SettingsSecurityFileGuard',
                  component: () => import('@/views/Security/FileGuard/index.vue'),
                  meta: { title: 'Settings - Security - File Guard', requiredCapability: 'manage:security' },
                },
                {
                  path: 'audit-logs',
                  name: 'SettingsSecurityAuditLogs',
                  component: () => import('@/views/Security/AuditLogs/index.vue'),
                  meta: { title: 'Settings - Security - Audit Logs', requiredCapability: 'manage:security' },
                },
                {
                  path: 'auto-approve',
                  name: 'SettingsSecurityAutoApprove',
                  component: () => import('@/views/Security/AutoApproveGrants/index.vue'),
                  meta: { title: 'Settings - Security - Auto Approve', requiredCapability: 'manage:security' },
                },
              ],
            },
            // Advanced (absorbed from top-level nav)
            {
              path: 'agent-context',
              name: 'SettingsAgentContext',
              component: () => import('@/views/AgentContext.vue'),
              meta: { title: 'Settings - Agent Context', requireAdmin: true, requiredCapability: 'manage:agents', workspaceUi: true },
            },
            {
              // Unified scheduler — scheduled jobs, event triggers and run
              // history under one tabbed page (?tab= selects the tab).
              path: 'scheduler',
              name: 'SettingsScheduler',
              component: () => import('@/views/Scheduler/index.vue'),
              meta: { title: 'Settings - Scheduler', requireAdmin: true, requiredCapability: 'manage:agents' },
            },
            {
              path: 'skill-curator',
              name: 'SettingsSkillCurator',
              component: () => import('@/views/Settings/SkillCurator/index.vue'),
              meta: { title: 'Settings - Skill Curator', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'workflows',
              name: 'SettingsWorkflows',
              component: () => import('@/views/Workflows.vue'),
              meta: { title: 'Settings - Workflows', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'datasources',
              name: 'SettingsDatasources',
              component: () => import('@/views/Datasources.vue'),
              meta: { title: 'Settings - Datasources', requireAdmin: true, requiredCapability: 'manage:models' },
            },
            {
              path: 'mcp-servers',
              name: 'SettingsMcpServers',
              component: () => import('@/views/McpServers.vue'),
              meta: { title: 'Settings - MCP Connections', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'tools',
              name: 'SettingsTools',
              component: () => import('@/views/Tools.vue'),
              meta: { title: 'Settings - Tools Catalog', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'proxy',
              name: 'SettingsProxy',
              component: () => import('@/views/Settings/Proxy/index.vue'),
              meta: { title: 'Settings - Proxy', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            // RFC-090 Phase 7: ACP endpoints (External coding agents)
            {
              path: 'acp',
              name: 'SettingsAcpEndpoints',
              component: () => import('@/views/AcpEndpoints.vue'),
              meta: { title: 'Settings - ACP Endpoints', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
            {
              path: 'token-usage',
              name: 'SettingsTokenUsage',
              component: () => import('@/views/TokenUsage.vue'),
              meta: { title: 'Settings - Token Usage', requiredCapability: 'view:dashboard' },
            },
            {
              path: 'feature-flags',
              name: 'SettingsFeatureFlags',
              component: () => import('@/views/Settings/FeatureFlags/index.vue'),
              meta: { title: 'Settings - Feature Flags', requireAdmin: true, requiredCapability: 'manage:settings' },
            },
          ],
        },
        // Legacy security URLs now resolve inside Settings.
        { path: 'security', redirect: '/settings/security' },
        { path: 'security/tool-guard', redirect: '/settings/security/tool-guard' },
        { path: 'security/file-guard', redirect: '/settings/security/file-guard' },
        { path: 'security/audit-logs', redirect: '/settings/security/audit-logs' },
        { path: 'security/auto-approve', redirect: '/settings/security/auto-approve' },
        // ==================== Forbidden ====================
        {
          path: 'forbidden',
          name: 'Forbidden',
          component: () => import('@/views/Forbidden.vue'),
          meta: { title: 'Forbidden' },
        },
        // ==================== Sessions admin ====================
        // Cross-channel conversation manager. Surfaced from ChatConsole's
        // header overflow menu so the user can audit / switch model per
        // conversation without leaving the chat surface.
        {
          path: 'sessions',
          name: 'Sessions',
          component: () => import('@/views/Sessions.vue'),
          meta: { title: 'sessions.title' },
        },
        // ==================== Redirects (backward compatibility) ====================
        { path: 'workspace', redirect: '/settings/agent-context' },
        { path: 'security/workspaces', redirect: '/settings/workspaces' },
        { path: 'security/members', redirect: '/settings/members' },
        { path: 'security/activity', redirect: '/settings/activity' },
        // Scheduler absorbs the former Cron Jobs + Triggers pages.
        { path: 'cron-jobs', redirect: '/settings/scheduler' },
        { path: 'settings/cron-jobs', redirect: '/settings/scheduler' },
        { path: 'settings/triggers', redirect: { path: '/settings/scheduler', query: { tab: 'triggers' } } },
        { path: 'datasources', redirect: '/settings/datasources' },
        { path: 'mcp-servers', redirect: '/settings/mcp-servers' },
        { path: 'token-usage', redirect: '/settings/token-usage' },
        // RFC-090 Phase 1: Tools 顶层降级到 Settings
        { path: 'tools', redirect: '/settings/tools' },
      ],
    },
    {
      path: '/login',
      name: 'Login',
      component: () => import('@/views/Login.vue'),
    },
    {
      path: '/change-password',
      name: 'InitialPassword',
      component: () => import('@/views/InitialPassword.vue'),
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: '/chat',
    },
  ],
})

// Auth + capability guard. Order matters: bail to /login before we touch the
// workspace store, and never let an uninitialized capability set fall through
// to a protected route (the store enforces default-deny while accessLoaded is
// false; we await refreshAccess so the decision is made on real data).
router.beforeEach(async (to) => {
  // Also hide old bookmarked/redirected entry points, not just the menu links.
  if (!productFeatures.workspaceUi && to.meta.workspaceUi) return { path: '/chat', replace: true }
  if (import.meta.env.VITE_SKIP_AUTH === 'true') return true
  const token = await loadPortalSession()

  if (token && localStorage.getItem('mustChangePassword') === 'true') {
    return to.name === 'InitialPassword' ? true : { name: 'InitialPassword', replace: true }
  }
  if (to.name === 'Login' && token) return { path: '/' }
  if (to.name !== 'Login' && !token) return { name: 'Login' }
  if (to.name === 'InitialPassword') return { path: '/chat', replace: true }
  if (to.name === 'Login' || to.name === 'Forbidden') return true

  const store = useWorkspaceStore()
  if (!store.accessLoaded || !store.isCurrentAccount()) {
    if (!store.isCurrentAccount() || !store.workspaces.length) {
      await store.fetchWorkspaces()
    } else {
      await store.refreshAccess()
    }
  }

  const requireAdmin = to.meta.requireAdmin === true
  if (requireAdmin && !store.isGlobalAdmin) {
    return store.can('chat') ? { path: '/chat' } : { path: '/forbidden' }
  }

  const required = to.meta.requiredCapability
  if (required && !store.can(required)) {
    return store.can('chat') ? { path: '/chat' } : { path: '/forbidden' }
  }
  return true
})

export default router
