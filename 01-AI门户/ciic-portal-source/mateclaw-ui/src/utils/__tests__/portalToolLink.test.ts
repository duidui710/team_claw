import { expect, it, vi } from 'vitest'
import { openPortalToolLink, portalToolUrl } from '../portalToolLink'

it('accepts absolute web links and rejects unsafe addresses', () => {
  expect(portalToolUrl(' https://example.com/help ')).toBe('https://example.com/help')
  expect(portalToolUrl('http://intranet:8080/help')).toBe('http://intranet:8080/help')
  for (const value of ['javascript:alert(1)', 'data:text/html,test', '//example.com', 'https:///example.com', 'https://user:pass@example.com']) {
    expect(portalToolUrl(value)).toBeNull()
  }
})

it('opens links without an opener and preserves prompt-only tools', () => {
  const open = vi.spyOn(window, 'open').mockReturnValue(null)
  try {
    expect(openPortalToolLink(null)).toBe(false)
    expect(openPortalToolLink('javascript:alert(1)')).toBe(true)
    expect(open).not.toHaveBeenCalled()
    expect(openPortalToolLink('https://example.com/')).toBe(true)
    expect(open).toHaveBeenCalledWith('https://example.com/', '_blank', 'noopener,noreferrer')
  } finally {
    open.mockRestore()
  }
})
