// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import { useMarkdownRenderer } from '../useMarkdownRenderer'

describe('source citation rendering', () => {
  it('keeps actionable source metadata while hiding the transport marker', () => {
    const { renderMarkdown } = useMarkdownRenderer()
    const html = renderMarkdown([
      '结论来自原始文件 [1]。',
      '',
      '来源：',
      '[1] 员工手册.docx - 第 3 页 <!--mate-source:type=source&kbId=42&rawId=84&chunkId=126&pageNumber=3-->',
    ].join('\n'))

    const root = document.createElement('div')
    root.innerHTML = html
    const links = root.querySelectorAll<HTMLAnchorElement>('a.wiki-citation')

    expect(links).toHaveLength(2)
    for (const link of links) {
      expect(link.dataset.citationType).toBe('source')
      expect(link.dataset.citationKbId).toBe('42')
      expect(link.dataset.citationRawId).toBe('84')
      expect(link.dataset.citationChunkId).toBe('126')
      expect(link.dataset.citationPageNumber).toBe('3')
    }
    expect(root.textContent).toContain('员工手册.docx - 第 3 页')
    expect(root.innerHTML).not.toContain('mate-source')
  })

  it('keeps Wiki citations linked to the exact knowledge page', () => {
    const { renderMarkdown } = useMarkdownRenderer()
    const html = renderMarkdown([
      '制度依据见 [2]。',
      '',
      '来源：',
      '[2] 财务负责人管理办法 <!--mate-source:type=wiki&kbId=42&slug=finance-manager-->',
    ].join('\n'))

    const root = document.createElement('div')
    root.innerHTML = html
    const link = root.querySelector<HTMLAnchorElement>('a.wiki-citation')

    expect(link?.dataset.citationType).toBe('wiki')
    expect(link?.dataset.citationKbId).toBe('42')
    expect(link?.dataset.slug).toBe('finance-manager')
  })

  it('keeps numbered web sources as external links instead of Wiki citations', () => {
    const { renderMarkdown } = useMarkdownRenderer()
    const html = renderMarkdown([
      '今日金价可参考 [1]。',
      '',
      '来源：',
      '[1] [上海黄金交易所](https://www.sge.com.cn/) — sge.com.cn',
    ].join('\n'))

    const root = document.createElement('div')
    root.innerHTML = html

    expect(root.querySelectorAll('a.wiki-citation')).toHaveLength(0)
    const webLink = root.querySelector<HTMLAnchorElement>('a[href="https://www.sge.com.cn/"]')
    expect(webLink?.textContent).toBe('上海黄金交易所')
    expect(webLink?.target).toBe('_blank')
    expect(webLink?.rel).toBe('noopener noreferrer')
  })
})
