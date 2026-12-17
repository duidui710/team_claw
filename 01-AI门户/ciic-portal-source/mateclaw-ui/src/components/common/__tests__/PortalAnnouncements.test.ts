import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createApp, nextTick } from 'vue'
import ElementPlus from 'element-plus'
import PortalAnnouncements from '../PortalAnnouncements.vue'

const api = vi.hoisted(() => ({
  pending: vi.fn(), list: vi.fn(), detail: vi.fn(), claim: vi.fn(),
  create: vi.fn(), edit: vi.fn(), publish: vi.fn(), withdraw: vi.fn(),
  imagePath: vi.fn(() => '/api/v1/announcements/9007199254740993/images/0'),
}))
const access = vi.hoisted(() => ({ isGlobalAdmin: false }))
vi.mock('@/api/announcements', () => ({ announcementApi: api }))
vi.mock('@/stores/useWorkspaceStore', () => ({ useWorkspaceStore: () => access }))
vi.mock('../ProtectedMediaImage.vue', () => ({ default: { props: ['path', 'alt'], template: '<img :src="path" :alt="alt">' } }))
const item = { id: '9007199254740993', title: '培训通知', content: '<script>unsafe()</script>\n请观看培训',
  images: [] as string[], status: 'PUBLISHED', createdAt: '1794355200000', publishedAt: '1794358800000', autoShown: false }
let app: ReturnType<typeof createApp> | undefined
async function settle() { for (let i = 0; i < 12; i++) await nextTick(); await new Promise(resolve => setTimeout(resolve, 0)) }
async function mount() {
  const host = document.createElement('div')
  document.body.appendChild(host)
  app = createApp(PortalAnnouncements).use(ElementPlus)
  app.mount(host)
  await settle()
}
async function click(text: string) {
  const button = [...document.querySelectorAll<HTMLButtonElement>('button')].find(b => b.textContent?.trim() === text)
  expect(button, `missing button ${text}`).toBeTruthy()
  button!.click()
  await settle()
}
beforeEach(() => {
  vi.clearAllMocks()
  localStorage.clear()
  localStorage.setItem('token', 'test-token')
  access.isGlobalAdmin = false
  api.pending.mockResolvedValue({ data: [] })
  api.list.mockResolvedValue({ data: [{ ...item, autoShown: true }] })
  api.claim.mockResolvedValue({ data: item })
  api.detail.mockResolvedValue({ data: item })
  api.create.mockResolvedValue({ data: { ...item, status: 'DRAFT' } })
  api.publish.mockResolvedValue({})
})
afterEach(async () => { app?.unmount(); app = undefined; await settle(); document.body.innerHTML = '' })

it('automatically opens a claimed new announcement once and renders its body as text', async () => {
  api.pending.mockResolvedValueOnce({ data: [{ ...item }] })
  await mount()
  expect(api.claim).toHaveBeenCalledWith('9007199254740993')
  expect(document.querySelector('.announcement-detail')?.textContent).toContain('培训通知')
  expect(document.querySelector('.announcement-detail .hint')?.textContent)
    .toBe(new Date(Number(item.publishedAt)).toLocaleString('zh-CN'))
  expect(document.querySelector('.announcement-body script')).toBeNull()
  expect(document.querySelector('.announcement-body')?.textContent).toContain('<script>')
  expect(document.body.textContent).not.toContain('公告管理')
  await click('关闭')
  await settle()
  expect(api.claim).toHaveBeenCalledTimes(1)
})

it('does not open when another browser has already claimed the same announcement', async () => {
  api.pending.mockResolvedValue({ data: [{ ...item }] })
  api.claim.mockResolvedValue({ data: null })
  await mount()
  expect(document.querySelector('.announcement-detail')).toBeNull()
  expect(api.claim).toHaveBeenCalledTimes(1)
})

it('renders attached images without any embedded video player', async () => {
  const imageItem = { ...item, images: ['images/example.png'], videos: ['legacy.mp4'], autoShown: true }
  api.list.mockResolvedValue({ data: [imageItem] })
  api.claim.mockResolvedValue({ data: null })
  api.detail.mockResolvedValue({ data: imageItem })
  await mount()
  document.querySelector<HTMLButtonElement>('.announcement-trigger')!.click()
  await settle()
  document.querySelector<HTMLButtonElement>('.announcement-title')!.click()
  await settle()
  expect(api.detail).toHaveBeenCalledWith(item.id)
  expect(api.imagePath).toHaveBeenCalledWith(item.id, 0)
  expect(document.querySelector('.announcement-images img')?.getAttribute('alt')).toBe('公告图片 1')
  expect(document.querySelector('video')).toBeNull()
})

it('offers administrators a draft editor and a separate publish action', async () => {
  access.isGlobalAdmin = true
  api.list.mockResolvedValue({ data: [{ ...item, status: 'DRAFT', publishedAt: null }] })
  await mount()
  document.querySelector<HTMLButtonElement>('.announcement-trigger')!.click()
  await settle()
  await click('公告管理')
  expect(document.querySelector('.announcement-title small')?.textContent)
    .toBe(new Date(Number(item.createdAt)).toLocaleString('zh-CN'))
  await click('新建公告')
  const title = document.querySelector<HTMLInputElement>('form input')!
  const body = document.querySelector<HTMLTextAreaElement>('form textarea')!
  title.value = '新培训'; title.dispatchEvent(new Event('input'))
  body.value = '正文内容'; body.dispatchEvent(new Event('input'))
  await settle()
  await click('保存草稿')
  expect(api.create).toHaveBeenCalledWith({ title: '新培训', content: '正文内容', images: [] }, [])
  expect(api.publish).not.toHaveBeenCalled()
  await click('发布')
  expect(api.publish).toHaveBeenCalledWith(item.id)
})
