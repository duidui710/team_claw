export type SourcePreviewKind =
  | 'pdf'
  | 'image'
  | 'docx'
  | 'excel'
  | 'pptx'
  | 'html'
  | 'markdown'
  | 'csv'
  | 'text'
  | 'legacy-office'

function extensionOf(title?: string | null): string {
  const clean = (title || '').split(/[?#]/, 1)[0]
  const dot = clean.lastIndexOf('.')
  return dot >= 0 ? clean.slice(dot + 1).toLowerCase() : ''
}

export function detectSourcePreviewKind(
  title?: string | null,
  mimeType?: string | null,
  sourceType?: string | null,
): SourcePreviewKind {
  const extension = extensionOf(title)
  const mime = (mimeType || '').toLowerCase()
  const source = (sourceType || '').toLowerCase()

  if (extension === 'pdf' || mime.includes('pdf') || source === 'pdf') return 'pdf'
  if (
    ['png', 'jpg', 'jpeg', 'gif', 'webp', 'bmp', 'svg', 'tif', 'tiff'].includes(extension)
    || mime.startsWith('image/')
    || source === 'image'
  ) return 'image'
  if (extension === 'docx') return 'docx'
  if (extension === 'xlsx' || extension === 'xls') return 'excel'
  if (extension === 'pptx') return 'pptx'
  if (extension === 'doc' || extension === 'ppt') return 'legacy-office'
  if (extension === 'html' || extension === 'htm' || mime.includes('text/html') || source === 'html') {
    return 'html'
  }
  if (extension === 'md' || extension === 'markdown' || mime.includes('markdown')) return 'markdown'
  if (extension === 'csv' || mime.includes('text/csv')) return 'csv'
  return 'text'
}

/** Give the embedded viewer a PDF MIME type without framing arbitrary uploaded HTML. */
export async function preparePdfPreview(blob: Blob): Promise<Blob> {
  if (await blob.slice(0, 5).text() !== '%PDF-') {
    throw new Error('Invalid PDF file')
  }
  return blob.type === 'application/pdf' ? blob : blob.slice(0, blob.size, 'application/pdf')
}

/** RFC 4180-style CSV parser used only for preview rendering. */
export function parseCsvPreview(content: string): string[][] {
  const rows: string[][] = []
  let row: string[] = []
  let field = ''
  let quoted = false

  for (let i = 0; i < content.length; i += 1) {
    const char = content[i]
    if (quoted) {
      if (char === '"' && content[i + 1] === '"') {
        field += '"'
        i += 1
      } else if (char === '"') {
        quoted = false
      } else {
        field += char
      }
      continue
    }
    if (char === '"') {
      quoted = true
    } else if (char === ',') {
      row.push(field)
      field = ''
    } else if (char === '\n') {
      row.push(field.replace(/\r$/, ''))
      rows.push(row)
      row = []
      field = ''
    } else {
      field += char
    }
  }
  if (field.length > 0 || row.length > 0) {
    row.push(field.replace(/\r$/, ''))
    rows.push(row)
  }
  return rows
}
