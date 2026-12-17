import { defineStore } from 'pinia'
import { ref } from 'vue'
import { settingsApi } from '@/api'
import { defaultPortalLinks, type PortalLink } from '@/utils/portalLinks'

export const usePortalLinksStore = defineStore('portalLinks', () => {
  const links = ref<PortalLink[]>(defaultPortalLinks())
  let revision = 0
  async function load() {
    const version = ++revision
    const response: any = await settingsApi.getPortalLinks()
    if (version === revision) links.value = response.data
    return response.data as PortalLink[]
  }
  async function save(value: PortalLink[]) {
    ++revision
    const response: any = await settingsApi.updatePortalLinks(value)
    ++revision // Invalidate reads that began while the save was pending as well.
    links.value = response.data
    return response.data as PortalLink[]
  }
  return { links, load, save }
})
