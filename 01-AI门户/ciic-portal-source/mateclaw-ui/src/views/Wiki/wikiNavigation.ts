import type { LocationQuery, LocationQueryRaw, RouteLocationNormalizedLoaded } from 'vue-router'

const RETURN_TO_KEY = 'returnTo'
const DEPTH_KEY = 'wikiDepth'

function firstString(value: LocationQuery[string]): string {
  if (typeof value === 'string') return value
  if (Array.isArray(value)) return value.find((item): item is string => typeof item === 'string') || ''
  return ''
}

/** Only accept chat routes created by this app; never turn a query value into an open redirect. */
export function getWikiReturnTo(query: LocationQuery): string | null {
  const path = firstString(query[RETURN_TO_KEY])
  return path === '/chat' || path.startsWith('/chat?') ? path : null
}

export function getWikiDepth(query: LocationQuery): number {
  const parsed = Number.parseInt(firstString(query[DEPTH_KEY]), 10)
  return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : 0
}

/** Query used when a citation in chat opens a full-screen wiki page. */
export function wikiQueryFromChat(
  route: Pick<RouteLocationNormalizedLoaded, 'name' | 'fullPath'>,
  kbId: string,
  slug: string,
): LocationQueryRaw {
  const query: LocationQueryRaw = { kbId, slug }
  if (route.name === 'Chat' && (route.fullPath === '/chat' || route.fullPath.startsWith('/chat?'))) {
    query[RETURN_TO_KEY] = route.fullPath
  }
  return query
}

/**
 * Query used for navigation between wiki pages. Chat-originated browsing keeps
 * its return target; ordinary wiki browsing increments a small history depth
 * so the workspace back button can step through pages before leaving the KB.
 */
export function nextWikiPageQuery(
  current: LocationQuery,
  kbId: string,
  slug: string,
): LocationQueryRaw {
  const query: LocationQueryRaw = { kbId, slug }
  const returnTo = getWikiReturnTo(current)
  if (returnTo) {
    query[RETURN_TO_KEY] = returnTo
  } else {
    query[DEPTH_KEY] = String(getWikiDepth(current) + 1)
  }
  if (current.view === 'manage') query.view = 'manage'
  return query
}

/** Keep navigation metadata when the Wiki view canonicalizes its URL. */
export function wikiNavigationMeta(query: LocationQuery): LocationQueryRaw {
  const meta: LocationQueryRaw = {}
  const returnTo = getWikiReturnTo(query)
  if (returnTo) meta[RETURN_TO_KEY] = returnTo
  const depth = getWikiDepth(query)
  if (!returnTo && depth > 0) meta[DEPTH_KEY] = String(depth)
  return meta
}

export type WikiBackAction = 'conversation' | 'reading' | 'history' | 'library'

/** Resolve one deliberate UI layer for the workspace header's back button. */
export function getWikiBackAction(options: {
  embedded: boolean
  returnToChat: boolean
  workspaceMode: 'browse' | 'manage'
  query: LocationQuery
}): WikiBackAction {
  if (options.returnToChat || getWikiReturnTo(options.query)) return 'conversation'
  if (options.workspaceMode === 'manage') return 'reading'
  if (!options.embedded && getWikiDepth(options.query) > 0) return 'history'
  return 'library'
}

export function getDefaultWikiReadingTab(options: {
  hasUserWikiPages: boolean
  hasOriginalFiles: boolean
}): 'pages' | 'originals' {
  // Prefer authored wiki pages whenever they exist. Fall back to originals
  // only when the knowledge base contains system pages plus source files; an
  // empty knowledge base should still open on the pages view.
  if (options.hasUserWikiPages || !options.hasOriginalFiles) return 'pages'
  return 'originals'
}
