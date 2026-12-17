import { describe, expect, it } from 'vitest'
import { useMarkdownRenderer } from '../useMarkdownRenderer'

const { renderMarkdown } = useMarkdownRenderer()
function parsed(markdown: string) {
  const root = document.createElement('div')
  root.innerHTML = renderMarkdown(markdown)
  return root
}
describe('protected Markdown file images', () => {
  it('defers a generated raster image until an authenticated fetch', () => {
    const image = parsed('[chart.png](/api/v1/files/generated/test-image)').querySelector('img')!
    expect(image).not.toBeNull()
    expect(image.hasAttribute('src')).toBe(false)
    expect(image.dataset.authFileSrc).toContain('/api/v1/files/generated/test-image')
  })
  it('also defers explicit Markdown uploaded images without embedding credentials', () => {
    const html = renderMarkdown('![photo](/api/v1/chat/files/conv-a/photo.jpg)')
    const image = parsed('![photo](/api/v1/chat/files/conv-a/photo.jpg)').querySelector('img')!
    expect(image.hasAttribute('src')).toBe(false)
    expect(image.dataset.authFileSrc).toContain('/api/v1/chat/files/conv-a/photo.jpg')
    expect(html).not.toContain('token=')
  })
  it('keeps SVG/HTML generated files as download links rather than image previews', () => {
    const root = parsed('[active.svg](/api/v1/files/generated/svg-id) [active.html](/api/v1/files/generated/html-id)')
    expect(root.querySelectorAll('img')).toHaveLength(0)
    expect(root.querySelectorAll('a')).toHaveLength(2)
  })
  it('does not send external image URLs through the authenticated loader', () => {
    const image = parsed('![public](https://example.org/public.png)').querySelector('img')!
    expect(image.getAttribute('src')).toBe('https://example.org/public.png')
    expect(image.hasAttribute('data-auth-file-src')).toBe(false)
  })
})

describe('portal generated file downloads', () => {
  it.each(['https://ai.ciic.com/portal', 'https://ai-prod.ciic.com/portal', '/portal', ''])('uses this portal for %s', base => {
    const anchor = parsed('[文章.docx](' + base + '/api/v1/files/generated/abc-123)').querySelector('a')!
    expect(anchor.getAttribute('href')).toBe('/api/v1/files/generated/abc-123')
    expect(anchor.hasAttribute('target')).toBe(false)
  })
  it('leaves unrelated external links intact', () => {
    const url = 'https://example.org/portal/api/v1/files/other/abc-123'
    expect(parsed('[文档](' + url + ')').querySelector('a')!.href).toBe(url)
  })
})
