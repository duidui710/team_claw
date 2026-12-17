import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { settingsApi } from '@/api'

export interface PortalTool {
  id: string
  name: string
  description: string
  category: 'business' | 'office'
  prompt: string
  url?: string | null
}

export const usePortalToolsStore = defineStore('portalTools', () => {
  const tools = ref<PortalTool[]>([])
  const selectedIds = ref<string[]>([])
  const loadedAccount = ref<string | null>(null)
  const loaded = computed(() => loadedAccount.value === localStorage.getItem('userId'))
  let revision = 0

  const featuredTools = computed(() => {
    const byId = new Map(tools.value.map(tool => [tool.id, tool]))
    return selectedIds.value.map(id => byId.get(id)).filter((tool): tool is PortalTool => !!tool).slice(0, 8)
  })

  async function load() {
    const account = localStorage.getItem('userId')
    const version = ++revision
    const response: any = await settingsApi.getPortalTools()
    if (version === revision && account === localStorage.getItem('userId')) {
      tools.value = response.data.tools
      selectedIds.value = response.data.selectedIds
      loadedAccount.value = account
    }
    return response.data
  }

  async function ensureLoaded() {
    if (loadedAccount.value !== localStorage.getItem('userId')) await load()
  }

  async function saveTools(value: PortalTool[]) {
    const response: any = await settingsApi.updatePortalTools(value)
    await load() // The server reconciles this user's selection after edits/deletions.
    return response.data as PortalTool[]
  }

  async function saveSelection(ids: string[]) {
    const response: any = await settingsApi.updatePortalToolSelection(ids)
    selectedIds.value = response.data
    return response.data as string[]
  }

  return { tools, selectedIds, featuredTools, loaded, load, ensureLoaded, saveTools, saveSelection }
})
