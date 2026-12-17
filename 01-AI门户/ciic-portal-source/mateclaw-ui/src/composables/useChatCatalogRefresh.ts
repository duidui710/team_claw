import { onActivated, onBeforeUnmount, onDeactivated, onMounted, ref } from 'vue'
import type { ChatModelCatalog } from '@/utils/chatModelCatalog'

/** Refresh the viewer-safe catalog only. This never invokes a provider or changes model configuration. */
export function useChatCatalogRefresh(
  read: (signal: AbortSignal) => Promise<ChatModelCatalog>,
  apply: (catalog: ChatModelCatalog) => void,
  needsRefresh: () => boolean,
  onFirstFailure: () => void,
) {
  let pending: Promise<void> | undefined
  let controller: AbortController | undefined
  let timer: number | undefined
  let active = true
  let loaded = false
  const failed = ref(false)
  const loading = ref(false)

  function refresh(): Promise<void> {
    if (!active) return Promise.resolve()
    if (pending) return pending
    const request = new AbortController()
    controller = request
    loading.value = true
    pending = read(request.signal).then(catalog => {
      if (request.signal.aborted) return
      if (!Array.isArray(catalog?.providers) || !Array.isArray(catalog.models)) throw new Error('Invalid chat catalog')
      apply(catalog)
      loaded = true
      failed.value = false
    }).catch(() => {
      if (request.signal.aborted) return
      if (!loaded && !failed.value) onFirstFailure()
      failed.value = true
    }).finally(() => {
      if (controller === request) {
        pending = undefined
        loading.value = false
      }
    })
    return pending
  }

  function visibleRefresh() {
    if (document.visibilityState === 'visible') void refresh()
  }
  function listen() {
    document.addEventListener('visibilitychange', visibleRefresh)
    window.addEventListener('focus', visibleRefresh)
    timer = window.setInterval(() => {
      if (failed.value || needsRefresh()) visibleRefresh()
    }, 30000)
  }
  function pause() {
    active = false
    controller?.abort()
    pending = undefined
    window.clearInterval(timer)
    document.removeEventListener('visibilitychange', visibleRefresh)
    window.removeEventListener('focus', visibleRefresh)
  }
  // The caller awaits the first read alongside agent and conversation loading.
  onMounted(listen)
  onActivated(() => {
    if (active) return
    active = true
    listen()
    void refresh()
  })
  onDeactivated(pause)
  onBeforeUnmount(pause)
  return { refresh, failed, loading }
}
