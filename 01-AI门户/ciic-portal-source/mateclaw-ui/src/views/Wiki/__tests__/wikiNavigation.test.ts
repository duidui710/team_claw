import { describe, expect, it } from 'vitest'
import type { LocationQuery } from 'vue-router'
import {
  getWikiDepth,
  getWikiBackAction,
  getDefaultWikiReadingTab,
  getWikiReturnTo,
  nextWikiPageQuery,
  wikiNavigationMeta,
  wikiQueryFromChat,
} from '../wikiNavigation'

describe('wikiNavigation', () => {
  it('records the exact current conversation when chat opens a wiki citation', () => {
    expect(wikiQueryFromChat(
      { name: 'Chat', fullPath: '/chat?agentId=1&conversationId=conv-9' } as any,
      '2082744676146077697',
      'article-35',
    )).toEqual({
      kbId: '2082744676146077697',
      slug: 'article-35',
      returnTo: '/chat?agentId=1&conversationId=conv-9',
    })
  })

  it('keeps the chat return target while navigating inside wiki', () => {
    const current = {
      returnTo: '/chat?conversationId=conv-9',
      slug: 'article-31',
    } as LocationQuery
    expect(nextWikiPageQuery(current, 'kb-1', 'article-32')).toEqual({
      kbId: 'kb-1',
      slug: 'article-32',
      returnTo: '/chat?conversationId=conv-9',
    })
  })

  it('increments ordinary wiki page depth one page at a time', () => {
    const first = nextWikiPageQuery({} as LocationQuery, 'kb-1', 'page-a')
    expect(first.wikiDepth).toBe('1')
    const second = nextWikiPageQuery({ wikiDepth: '1' } as LocationQuery, 'kb-1', 'page-b')
    expect(second.wikiDepth).toBe('2')
    expect(getWikiDepth(second as LocationQuery)).toBe(2)
  })

  it('rejects non-chat return targets and only preserves valid navigation metadata', () => {
    expect(getWikiReturnTo({ returnTo: 'https://example.com' } as LocationQuery)).toBeNull()
    expect(getWikiReturnTo({ returnTo: '/settings/system' } as LocationQuery)).toBeNull()
    expect(wikiNavigationMeta({ returnTo: '/chat?conversationId=c1', wikiDepth: '9' } as LocationQuery))
      .toEqual({ returnTo: '/chat?conversationId=c1' })
  })

  it('backs out of management into the current knowledge base before the library', () => {
    expect(getWikiBackAction({
      embedded: false,
      returnToChat: false,
      workspaceMode: 'manage',
      query: {} as LocationQuery,
    })).toBe('reading')
    expect(getWikiBackAction({
      embedded: false,
      returnToChat: false,
      workspaceMode: 'browse',
      query: {} as LocationQuery,
    })).toBe('library')
  })

  it('defaults to original files when only system wiki pages exist', () => {
    expect(getDefaultWikiReadingTab({
      hasUserWikiPages: false,
      hasOriginalFiles: true,
    })).toBe('originals')
    expect(getDefaultWikiReadingTab({
      hasUserWikiPages: true,
      hasOriginalFiles: true,
    })).toBe('pages')
    expect(getDefaultWikiReadingTab({
      hasUserWikiPages: false,
      hasOriginalFiles: false,
    })).toBe('pages')
  })
})
