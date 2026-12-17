export interface PortalLink {
  id: string
  name: string
  icon: string
  tooltip: string
  url: string
  newTab: boolean
  adminOnly: boolean
  enabled: boolean
}
export const portalIconOptions = [
  { value: 'building', label: '平台' }, { value: 'server', label: '服务' },
  { value: 'help', label: '帮助' }, { value: 'link', label: '链接' },
  { value: 'globe', label: '网站' }, { value: 'book', label: '文档' },
  { value: 'sparkles', label: '智能应用' }, { value: 'grid', label: '应用中心' },
]
export const portalIconPaths: Record<string, string[]> = {
  building: ['M3 10h18M5 10v10h14V10M4 10l2-6h12l2 6M8 14h3v6'],
  server: ['M4 4h16v6H4zM4 14h16v6H4zM7 7h.01M7 17h.01'],
  help: ['M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20', 'M9.1 9a3 3 0 0 1 5.8 1c0 2-3 3-3 3M12 17h.01'],
  link: ['M10 13a5 5 0 0 0 7 .1l3-3a5 5 0 0 0-7-7l-2 2', 'M14 11a5 5 0 0 0-7-.1l-3 3a5 5 0 0 0 7 7l2-2'],
  globe: ['M12 22a10 10 0 1 0 0-20 10 10 0 0 0 0 20', 'M2 12h20M12 2c5 5 5 15 0 20-5-5-5-15 0-20'],
  book: ['M4 3h16v18H6a2 2 0 0 1-2-2V3zM4 17h16M8 7h8M8 11h6'],
  sparkles: ['m12 3 2.5 6.5L21 12l-6.5 2.5L12 21l-2.5-6.5L3 12l6.5-2.5L12 3z'],
  grid: ['M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z'],
}
export function defaultPortalLinks(): PortalLink[] {
  return [
    { id: 'platform', name: '中台', icon: 'building', tooltip: '智能体创建和管理', url: '/agents', newTab: false, adminOnly: true, enabled: true },
    { id: 'mass', name: 'MASS', icon: 'server', tooltip: '系统设置', url: '/settings', newTab: false, adminOnly: false, enabled: true },
    { id: 'help', name: '使用手册', icon: 'help', tooltip: '查看使用手册', url: '/help', newTab: false, adminOnly: false, enabled: true },
  ]
}
export function isSafePortalUrl(value: string): boolean {
  if (!value || value.length > 2048 || /[\\\s\u0000-\u001f\u007f]/.test(value)) return false
  if (value.startsWith('/')) return !value.startsWith('//') && !value.startsWith('/%')
  try {
    if (!/^https?:\/\//i.test(value)) return false
    const url = new URL(value)
    return ['http:', 'https:'].includes(url.protocol) && !!url.hostname && !url.username && !url.password
  } catch { return false }
}
export function validatePortalLinks(links: PortalLink[]): string {
  if (links.length > 24) return '最多配置 24 个链接'
  for (const link of links) {
    if (!link.name.trim() || link.name.trim().length > 40) return '请填写 1–40 个字符的显示名称'
    if (link.tooltip.trim().length > 200) return '悬浮提示不能超过 200 个字符'
    if (!portalIconPaths[link.icon]) return '请选择有效图标'
    if (!isSafePortalUrl(link.url.trim())) return '链接需为 http(s) 地址或以 / 开头的站内路径'
  }
  return ''
}
