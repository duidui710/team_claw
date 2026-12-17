function memoryStorage(): Storage {
  const values = new Map<string, string>()
  return {
    get length() { return values.size },
    clear: () => values.clear(),
    getItem: key => values.get(key) ?? null,
    key: index => [...values.keys()][index] ?? null,
    removeItem: key => { values.delete(key) },
    setItem: (key, value) => { values.set(key, String(value)) },
  }
}

// Recent Node releases expose an unusable experimental localStorage global
// unless a persistence file is configured. Install a deterministic browser
// storage implementation before each jsdom test module reads it.
Object.defineProperty(window, 'localStorage', {
  value: memoryStorage(),
  configurable: true,
})
Object.defineProperty(globalThis, 'localStorage', {
  value: window.localStorage,
  configurable: true,
})
