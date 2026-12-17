/** A workspace selection is valid only for the account that fetched it. */
export function getSessionWorkspaceId(): string | null {
  if (!localStorage.getItem('token')) return null
  const account = localStorage.getItem('userId')
  if (!account || localStorage.getItem('mc-workspace-account') !== account) return null
  return localStorage.getItem('mc-workspace-id')
}

export function clearWorkspaceSelection() {
  localStorage.removeItem('mc-workspace-id')
  localStorage.removeItem('mc-workspace-account')
}

/** A different tab changed accounts: discard all in-memory pages and active streams. */
export function installAccountChangeGuard(reload = () => window.location.reload()) {
  const onStorage = (event: StorageEvent) => {
    if (event.storageArea && event.storageArea !== localStorage) return
    if (event.key === null || (event.key === 'userId' && event.oldValue !== event.newValue)) reload()
  }
  window.addEventListener('storage', onStorage)
  return () => window.removeEventListener('storage', onStorage)
}
