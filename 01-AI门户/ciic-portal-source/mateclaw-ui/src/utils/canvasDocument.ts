export function htmlToMarkdown(html: string): string {
  if (!html) return ''
  const doc = new DOMParser().parseFromString(html, 'text/html')

  const render = (node: Node, depth = 0): string => {
    if (node.nodeType === Node.TEXT_NODE) return node.textContent || ''
    if (!(node instanceof HTMLElement)) return ''

    const children = Array.from(node.childNodes).map(child => render(child, depth)).join('')
    const tag = node.tagName.toLowerCase()
    switch (tag) {
      case 'h1': return `# ${children.trim()}\n\n`
      case 'h2': return `## ${children.trim()}\n\n`
      case 'h3': return `### ${children.trim()}\n\n`
      case 'h4': return `#### ${children.trim()}\n\n`
      case 'p': return `${children.trim()}\n\n`
      case 'strong':
      case 'b': return `**${children}**`
      case 'em':
      case 'i': return `*${children}*`
      case 's': return `~~${children}~~`
      case 'code': return node.parentElement?.tagName.toLowerCase() === 'pre' ? children : `\`${children}\``
      case 'pre': return `\`\`\`\n${node.textContent || ''}\n\`\`\`\n\n`
      case 'blockquote': return children.trim().split('\n').map(line => `> ${line}`).join('\n') + '\n\n'
      case 'a': return `[${children}](${node.getAttribute('href') || ''})`
      case 'br': return '\n'
      case 'hr': return '---\n\n'
      case 'ul': return Array.from(node.children).map(child => render(child, depth + 1)).join('') + (depth === 0 ? '\n' : '')
      case 'ol': return Array.from(node.children).map((child, index) => {
        const text = Array.from(child.childNodes).map(n => render(n, depth + 1)).join('').trim()
        return `${'  '.repeat(depth)}${index + 1}. ${text}\n`
      }).join('') + (depth === 0 ? '\n' : '')
      case 'li': return `${'  '.repeat(Math.max(0, depth - 1))}- ${children.trim()}\n`
      default: return children
    }
  }

  return Array.from(doc.body.childNodes)
    .map(node => render(node))
    .join('')
    .replace(/\n{3,}/g, '\n\n')
    .trim()
}

export function canvasStorageKey(conversationId: string): string {
  return `mateclaw_canvas_document:${conversationId || 'draft'}`
}

export function normalizeCanvasMarkdown(markdown: string): string {
  const trimmed = markdown.trim()
  const fenced = trimmed.match(/^```(?:markdown|md)?\s*\n([\s\S]*?)\n```$/i)
  return (fenced?.[1] || trimmed).trim()
}

export function isSafeCanvasRevision(base: string, candidate: string, instruction: string): boolean {
  const previous = base.trim()
  const next = candidate.trim()
  if (!previous || !next) return Boolean(next)
  // A failed document lookup can repeat enough words from a short document to
  // pass similarity checks. Treat these conversational recovery replies as an
  // invalid revision so the editor always keeps the user's current document.
  if (/(?:没有|未能|无法).{0,18}(?:找到|访问|获取).{0,18}(?:文档|原文)|(?:请|需要您?).{0,12}(?:提供|粘贴|告诉).{0,18}(?:文档|原文|完整内容)|I (?:cannot|can't|couldn't).{0,24}(?:find|access).{0,18}(?:document|original)/i.test(next)) {
    return false
  }
  if (/(重写|改写全文|全文改|全部改|整体替换|替换全文|翻译|清空|重新生成|rewrite|translate|replace\s+all)/i.test(instruction)) {
    return true
  }
  if (next.includes(previous)) return true

  const bigrams = (value: string) => {
    const normalized = value.replace(/\s+/g, '')
    const result = new Set<string>()
    for (let index = 0; index < normalized.length - 1; index += 1) {
      result.add(normalized.slice(index, index + 2))
    }
    return result
  }
  const beforePairs = bigrams(previous)
  const afterPairs = bigrams(next)
  if (beforePairs.size === 0) return next.includes(previous)
  let retained = 0
  beforePairs.forEach(pair => {
    if (afterPairs.has(pair)) retained += 1
  })
  return retained / beforePairs.size >= 0.35
}
