/** Prefix same-origin paths with the public mount point used for this build. */
export function withPublicBase(path: string, base = import.meta.env.BASE_URL): string {
  if (!path.startsWith('/') || path.startsWith('//')) return path
  const prefix = base.replace(/\/+$/, '')
  if (!prefix || prefix === '/') return path
  if (path === prefix || path.startsWith(`${prefix}/`)) return path
  return `${prefix}${path}`
}

export const appPath = (path: string): string => withPublicBase(path)

/** Prefix without a trailing slash, for callers that append `/api/v1/...`. */
export const appBase = (): string => appPath('/').replace(/\/$/, '')
