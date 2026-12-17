import { acceptHMRUpdate, defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { workspaceTeamApi } from '@/api/index'
import type { Capability, WorkspaceRole } from '@/composables/capabilities'
import { ROLE_LEVEL } from '@/composables/capabilities'
import { productFeatures } from '@/config/productFeatures'
import { clearWorkspaceSelection, getSessionWorkspaceId } from '@/utils/workspaceSession'

export interface Workspace {
  // Backend-issued Snowflake id — kept as a string for its whole lifecycle so a
  // Number() round-trip never truncates the 19-digit value (see CLAUDE.md).
  id: string
  name: string
  slug: string
  description?: string
  basePath?: string
  ownerId?: string
  personalDefault?: boolean
  settingsJson?: string
  createTime?: string
  updateTime?: string
  /** Real membership role; null for global admins viewing a workspace they have not joined. */
  memberRole?: WorkspaceRole | null
  roleLevel?: number
  isGlobalAdmin?: boolean
  /** Equals memberRole for normal users; 'owner' for global admins. */
  effectiveRole?: WorkspaceRole | null
  /** Backend-authoritative capabilities for effectiveRole. */
  capabilities?: Capability[]
}

export const useWorkspaceStore = defineStore('workspace', () => {
  const workspaces = ref<Workspace[]>([])
  // Stored as a string: the workspace id is a 19-digit Snowflake, so a Number()
  // coercion here would corrupt every non-default workspace id and the reloaded
  // value would match no workspace, silently snapping back to Default.
  const currentWorkspaceId = ref<string | null>(
    productFeatures.workspaceUi ? getSessionWorkspaceId() : null
  )
  const loading = ref(false)

  // RBAC: capabilities for the current workspace, sourced from the backend.
  // accessLoaded gates router guards so we never render a protected route on a
  // half-initialized store.
  const currentCapabilities = ref<Set<Capability>>(new Set())
  const accessLoaded = ref(false)
  let accessInFlight: Promise<void> | null = null
  let generation = 0
  const loadedAccountId = ref<string | null>(null)
  function isCurrentAccount() { return loadedAccountId.value === localStorage.getItem('userId') }

  function resetForAccount() {
    generation++
    workspaces.value = []
    currentWorkspaceId.value = null
    currentCapabilities.value = new Set()
    accessLoaded.value = false
    loadedAccountId.value = null
    accessInFlight = null
    loading.value = false
    clearWorkspaceSelection()
  }

  function stillCurrent(version: number, account: string | null) {
    return version === generation && account === localStorage.getItem('userId')
  }

  const currentWorkspace = computed(() =>
    isCurrentAccount() ? workspaces.value.find((ws) => ws.id === currentWorkspaceId.value) || null : null
  )

  const currentRole = computed<WorkspaceRole | null>(() => {
    const ws = currentWorkspace.value
    return (ws?.effectiveRole as WorkspaceRole) || null
  })

  const isGlobalAdmin = computed(() => Boolean(currentWorkspace.value?.isGlobalAdmin))

  function can(cap: Capability): boolean {
    return isCurrentAccount() && accessLoaded.value && currentCapabilities.value.has(cap)
  }

  function isAtLeast(role: WorkspaceRole): boolean {
    if (!currentRole.value) return false
    return ROLE_LEVEL[currentRole.value] >= ROLE_LEVEL[role]
  }

  /** Hydrate the route guard from the already-authoritative workspace list. */
  function applyWorkspaceAccess(workspace: Workspace | null | undefined): boolean {
    if (!workspace || !Array.isArray(workspace.capabilities)) return false
    currentCapabilities.value = new Set(workspace.capabilities)
    accessLoaded.value = true
    return true
  }

  async function refreshAccess() {
    const version = generation
    const account = localStorage.getItem('userId')
    const id = currentWorkspaceId.value
    if (id == null) {
      currentCapabilities.value = new Set()
      accessLoaded.value = true
      return
    }
    if (accessInFlight) return accessInFlight
    accessInFlight = (async () => {
      try {
        const res: any = await workspaceTeamApi.getAccess(id)
        if (!stillCurrent(version, account)) return
        const caps: string[] = res?.data?.capabilities || []
        currentCapabilities.value = new Set(caps as Capability[])
      } catch (e) {
        if (!stillCurrent(version, account)) return
        console.warn('Failed to fetch workspace access:', e)
        currentCapabilities.value = new Set()
      } finally {
        if (stillCurrent(version, account)) {
          loadedAccountId.value = account
          accessLoaded.value = true
          accessInFlight = null
        }
      }
    })()
    return accessInFlight
  }

  async function fetchWorkspaces() {
    const savedSelection = getSessionWorkspaceId()
    resetForAccount()
    const version = generation
    const account = localStorage.getItem('userId')
    loading.value = true
    try {
      const res: any = await workspaceTeamApi.list()
      if (!stillCurrent(version, account)) return
      workspaces.value = res.data || []
      if (!productFeatures.workspaceUi) {
        // The server, not list ordering or a shared 'default' slug, designates
        // the account-owned default. Never fall back to a shared workspace.
        const selected = workspaces.value.find(ws => ws.personalDefault === true && ws.ownerId === account)
        if (!selected && workspaces.value.length) throw new Error('个人默认工作区尚未就绪，请确认后端已更新')
        currentWorkspaceId.value = selected?.id || null
      } else {
        currentWorkspaceId.value = workspaces.value.find(ws => ws.id === savedSelection)?.id || workspaces.value[0]?.id || null
      }
      loadedAccountId.value = account
      if (currentWorkspaceId.value) {
        localStorage.setItem('mc-workspace-id', currentWorkspaceId.value)
        if (account) localStorage.setItem('mc-workspace-account', account)
      }
      // GET /workspaces now carries the same authoritative capability set as
      // GET /workspaces/{id}/access. This removes one serial request from every
      // successful login while retaining refreshAccess() as a compatibility
      // fallback for older backends during rolling upgrades.
      if (!applyWorkspaceAccess(currentWorkspace.value)) {
        await refreshAccess()
      }
    } catch (e) {
      if (!stillCurrent(version, account)) return
      resetForAccount()
      loadedAccountId.value = account
      accessLoaded.value = true
      console.warn('Failed to fetch workspaces:', e)
    } finally {
      if (version === generation) loading.value = false
    }
  }

  async function switchWorkspace(id: string) {
    if (!productFeatures.workspaceUi) return
    currentWorkspaceId.value = id
    localStorage.setItem('mc-workspace-id', id)
    const account = localStorage.getItem('userId')
    if (account) localStorage.setItem('mc-workspace-account', account)
    accessLoaded.value = false
    currentCapabilities.value = new Set()
    await refreshAccess()
  }

  return {
    workspaces,
    currentWorkspaceId,
    currentWorkspace,
    currentRole,
    isGlobalAdmin,
    currentCapabilities,
    accessLoaded,
    loading,
    can,
    isAtLeast,
    fetchWorkspaces,
    switchWorkspace,
    refreshAccess,
    resetForAccount,
    isCurrentAccount,
  }
})

// Enable HMR for this store: editing it during `pnpm dev` patches the live
// store instead of requiring a full page reload. Stripped from prod builds.
if (import.meta.hot) {
  import.meta.hot.accept(acceptHMRUpdate(useWorkspaceStore, import.meta.hot))
}
