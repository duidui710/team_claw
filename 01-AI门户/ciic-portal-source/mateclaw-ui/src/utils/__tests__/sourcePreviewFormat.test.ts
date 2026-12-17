import { describe, expect, it } from 'vitest'
import { detectSourcePreviewKind, parseCsvPreview, preparePdfPreview } from '../sourcePreviewFormat'

describe('preparePdfPreview', () => {
  it('normalizes the MIME type of a PDF served as a generic download', async () => {
    const original = new Blob(['%PDF-1.7\n'], { type: 'application/octet-stream' })
    const pdf = await preparePdfPreview(original)
    expect(pdf.type).toBe('application/pdf')
    expect(await pdf.text()).toBe(await original.text())
  })

  it('rejects HTML renamed to .pdf', async () => {
    await expect(preparePdfPreview(new Blob(['<html></html>'], { type: 'application/pdf' }))).rejects.toThrow('Invalid PDF')
  })
})

describe('detectSourcePreviewKind', () => {
  it.each([
    ['manual.pdf', 'application/pdf', 'pdf'],
    ['manual.docx', 'application/octet-stream', 'docx'],
    ['report.xlsx', '', 'excel'],
    ['legacy.xls', '', 'excel'],
    ['deck.pptx', '', 'pptx'],
    ['page.html', 'text/plain', 'html'],
    ['notes.md', '', 'markdown'],
    ['data.csv', '', 'csv'],
    ['photo.png', '', 'image'],
    ['legacy.doc', '', 'legacy-office'],
  ])('maps %s to %s', (title, mime, expected) => {
    expect(detectSourcePreviewKind(title, mime, '')).toBe(expected)
  })
})

describe('parseCsvPreview', () => {
  it('preserves commas, quotes and line breaks inside quoted fields', () => {
    expect(parseCsvPreview('name,note\r\nAlice,"a,b"\r\nBob,"line 1\nline 2"')).toEqual([
      ['name', 'note'],
      ['Alice', 'a,b'],
      ['Bob', 'line 1\nline 2'],
    ])
  })
})
