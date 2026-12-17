import { describe, expect, it } from 'vitest'
import { defaultPortalLinks, isSafePortalUrl, validatePortalLinks } from '../portalLinks'
describe('portal link configuration', () => {
  it('keeps the current entries and allows an empty configuration', () => {
    expect(defaultPortalLinks().map(link => link.name)).toEqual(['中台', 'MASS', '使用手册'])
    expect(validatePortalLinks([])).toBe('')
    expect(validatePortalLinks(defaultPortalLinks())).toBe('')
  })
  it('accepts http(s) and internal paths but rejects script and ambiguous URLs', () => {
    for (const url of ['https://ai-agent-platform.ciic.com.cn', 'http://company.test/', '/help']) expect(isSafePortalUrl(url), url).toBe(true)
    for (const url of ['javascript:alert(1)', 'data:text/html,test', '//evil.test', '/\\evil.test', '/%2fevil.test', 'https:evil.test', 'https://u:p@example.com', 'https://example.com/\n']) expect(isSafePortalUrl(url), url).toBe(false)
  })
  it('validates the display name, icon, tooltip and count', () => {
    const link = defaultPortalLinks()[0]!
    expect(validatePortalLinks([{ ...link, name: ' ' }])).not.toBe('')
    expect(validatePortalLinks([{ ...link, icon: '<svg>' }])).not.toBe('')
    expect(validatePortalLinks([{ ...link, tooltip: 'x'.repeat(201) }])).not.toBe('')
    expect(validatePortalLinks(Array.from({ length: 25 }, () => ({ ...link })))).not.toBe('')
  })
})
