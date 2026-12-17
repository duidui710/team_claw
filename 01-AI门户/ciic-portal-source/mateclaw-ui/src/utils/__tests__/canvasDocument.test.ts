import { describe, expect, it } from 'vitest'
import { canvasStorageKey, htmlToMarkdown, isSafeCanvasRevision, normalizeCanvasMarkdown } from '../canvasDocument'

describe('canvas document helpers', () => {
  it('exports common rich text as markdown', () => {
    const markdown = htmlToMarkdown('<h1>需求说明</h1><p>支持 <strong>编辑</strong>。</p><ul><li>自动保存</li></ul>')
    expect(markdown).toContain('# 需求说明')
    expect(markdown).toContain('支持 **编辑**。')
    expect(markdown).toContain('- 自动保存')
  })

  it('scopes drafts by conversation', () => {
    expect(canvasStorageKey('conv-1')).toBe('mateclaw_canvas_document:conv-1')
    expect(canvasStorageKey('')).toBe('mateclaw_canvas_document:draft')
  })

  it('removes a whole-document markdown fence from an AI revision', () => {
    expect(normalizeCanvasMarkdown('```markdown\n# 标题\n\n正文\n```')).toBe('# 标题\n\n正文')
    expect(normalizeCanvasMarkdown('# 标题')).toBe('# 标题')
  })

  it('rejects a conversational answer that would discard the current document', () => {
    const base = '# 需求\n\n- 保留登录能力\n- 支持导出'
    expect(isSafeCanvasRevision(base, '请告诉我要修改哪个文件。', '新增第三点')).toBe(false)
    expect(isSafeCanvasRevision(
      '产品需求\n第一点：保留登录能力\n第二点：支持图片导出',
      '我在当前对话中没有找到您提到的原文档内容。请您提供原文档的完整内容，我将保留第一点，只把第二点改为“支持 PDF 导出”。',
      '只将第二点更新为支持 PDF 导出',
    )).toBe(false)
    expect(isSafeCanvasRevision(base, `${base}\n- 新增审计日志`, '新增第三点')).toBe(true)
    expect(isSafeCanvasRevision(base, '# Requirements\n\n- Login\n- Export', '把全文翻译成英文')).toBe(true)
  })
})
