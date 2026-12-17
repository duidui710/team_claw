export function portalToolUrl(value: string): string | null {
  const input = value.trim()
  if (input.length > 2048 || !/^https?:\/\/[^/?#]/i.test(input) || /[\\\s\u0000-\u001f\u007f]/.test(input)) return null
  try {
    const url = new URL(input)
    return url.hostname && !url.username && !url.password && url.href.length <= 2048 ? url.href : null
  } catch {
    return null
  }
}

/** Link tools never fall through to the prompt action, even with an invalid URL. */
export function openPortalToolLink(url?: string | null): boolean {
  if (!url) return false
  const href = portalToolUrl(url)
  if (href) window.open(href, '_blank', 'noopener,noreferrer')
  return true
}
