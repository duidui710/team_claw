import { acceptHMRUpdate, defineStore } from 'pinia'
import { ref } from 'vue'
import { settingsApi } from '@/api'

/**
 * Holds the runtime-consumable slice of system settings so the chat flow can
 * actually honor toggles like "stream response" and "debug mode". Previously
 * `streamEnabled` / `debugMode` were written to the backend by the settings
 * page but never read anywhere — the switches were dead. This store is the
 * single source the rest of the app reads from.
 *
 * A localStorage mirror makes the values available on the very first render
 * (before the /settings/runtime GET resolves) so there is no flicker of the wrong
 * behavior on a hard reload.
 */
const STORAGE_KEY = 'mateclaw-system-settings'

interface CachedSettings {
  streamEnabled: boolean
  debugMode: boolean
  searchEnabled: boolean
}

function readCache(): CachedSettings {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (raw) {
      const parsed = JSON.parse(raw)
      return {
        streamEnabled: parsed.streamEnabled !== false, // default true
        debugMode: parsed.debugMode === true,          // default false
        searchEnabled: parsed.searchEnabled !== false, // default true
      }
    }
  } catch { /* ignore */ }
  return { streamEnabled: true, debugMode: false, searchEnabled: true }
}

export const useSystemSettingsStore = defineStore('systemSettings', () => {
  const cached = readCache()
  // Whether the chat UI renders tokens incrementally (true) or buffers the
  // turn and reveals it once on completion (false).
  const streamEnabled = ref<boolean>(cached.streamEnabled)
  // Whether thinking blocks and tool-call internals are shown. Off = only the
  // final answer plus collapsed summaries (keeps the transcript clean).
  const debugMode = ref<boolean>(cached.debugMode)
  // Whether web search is enabled. When disabled, AI cannot call search tools.
  const searchEnabled = ref<boolean>(cached.searchEnabled)

  function persist() {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify({
        streamEnabled: streamEnabled.value,
        debugMode: debugMode.value,
        searchEnabled: searchEnabled.value,
      }))
    } catch { /* ignore */ }
  }

  /** Apply a settings object (from /settings GET or the settings page save). */
  function apply(settings: Partial<CachedSettings> | null | undefined) {
    if (!settings) return
    if (typeof settings.streamEnabled === 'boolean') streamEnabled.value = settings.streamEnabled
    if (typeof settings.debugMode === 'boolean') debugMode.value = settings.debugMode
    if (typeof settings.searchEnabled === 'boolean') searchEnabled.value = settings.searchEnabled
    persist()
  }

  /** Toggle searchEnabled and persist to backend. */
  async function toggleSearchEnabled() {
    const newValue = !searchEnabled.value
    try {
      // 先获取当前完整设置，避免其他字段被重置
      const res: any = await settingsApi.get()
      const currentSettings = res?.data || {}
      // 只修改 searchEnabled 字段，其他字段保持不变
      await settingsApi.update({ ...currentSettings, searchEnabled: newValue })
      searchEnabled.value = newValue
      persist()
      return true
    } catch (e) {
      console.error('Failed to update searchEnabled:', e)
      return false
    }
  }

  /** Ordinary clients read only non-sensitive runtime switches, never admin settings. */
  async function load() {
    try {
      const res: any = await settingsApi.getRuntime()
      apply(res?.data)
    } catch { /* keep cached defaults */ }
  }

  return { streamEnabled, debugMode, searchEnabled, apply, load, toggleSearchEnabled }
})

if (import.meta.hot) {
  import.meta.hot.accept(acceptHMRUpdate(useSystemSettingsStore, import.meta.hot))
}
