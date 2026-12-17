import { describe, expect, it } from 'vitest'
import { withPublicBase } from '../publicPath'

describe('withPublicBase', () => {
  it('keeps root deployment paths unchanged', () => {
    expect(withPublicBase('/api/v1/auth/login', '/')).toBe('/api/v1/auth/login')
    expect(withPublicBase('/icons/channels/web.svg', '/')).toBe('/icons/channels/web.svg')
  })

  it('prefixes API, assets, and the root page for a portal build', () => {
    expect(withPublicBase('/', '/portal/')).toBe('/portal/')
    expect(withPublicBase('/api/v1/auth/login', '/portal/')).toBe('/portal/api/v1/auth/login')
    expect(withPublicBase('/icons/channels/web.svg', '/portal/')).toBe('/portal/icons/channels/web.svg')
  })

  it('does not double-prefix paths or change external URLs', () => {
    expect(withPublicBase('/portal/api/v1/auth/login', '/portal/')).toBe('/portal/api/v1/auth/login')
    expect(withPublicBase('https://example.com/image.png', '/portal/')).toBe('https://example.com/image.png')
    expect(withPublicBase('//example.com/image.png', '/portal/')).toBe('//example.com/image.png')
  })
})
