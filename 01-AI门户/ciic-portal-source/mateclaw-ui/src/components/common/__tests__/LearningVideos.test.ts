import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createApp, nextTick } from 'vue'
import ElementPlus from 'element-plus'
import LearningVideos from '../LearningVideos.vue'

const api = vi.hoisted(() => ({
  list: vi.fn(), existing: vi.fn(), save: vi.fn(), upload: vi.fn(), mediaSession: vi.fn(),
  coverPath: vi.fn(() => '/api/v1/learning-videos/17/cover'),
  streamUrl: vi.fn(() => '/portal/api/v1/learning-videos/17/stream'),
}))
const workspace = vi.hoisted(() => ({ isGlobalAdmin: false }))
vi.mock('@/api/learningVideos', () => ({ learningVideosApi: api }))
vi.mock('@/stores/useWorkspaceStore', () => ({ useWorkspaceStore: () => workspace }))
vi.mock('../ProtectedMediaImage.vue', () => ({ default: { props: ['path', 'alt'], template: '<img :src="path" :alt="alt">' } }))

const video = { id: '17', title: '知识库操作演示', description: '学习如何上传制度文件', playable: true, hasCover: true }
const draft = { ...video, id: '18', playable: false }
let app: ReturnType<typeof createApp> | undefined
async function settle() { await nextTick(); await new Promise(resolve => setTimeout(resolve, 0)); await nextTick() }
async function mount() {
  const host = document.body.appendChild(document.createElement('div'))
  app = createApp(LearningVideos).use(ElementPlus)
  app.mount(host)
  await settle()
}
async function click(text: string) {
  const button = [...document.querySelectorAll('button')].find(node => node.textContent?.trim() === text)
  expect(button).toBeTruthy()
  button!.click()
  await settle()
}
beforeEach(() => {
  vi.resetAllMocks()
  workspace.isGlobalAdmin = false
  api.list.mockResolvedValue({ data: [video] })
  api.existing.mockResolvedValue({ data: [] })
  api.streamUrl.mockReturnValue('/portal/api/v1/learning-videos/17/stream')
  api.coverPath.mockReturnValue('/api/v1/learning-videos/17/cover')
})
afterEach(async () => { app?.unmount(); app = undefined; await settle(); document.body.innerHTML = '' })

it('shows signed-in viewers only the catalog and obtains playback permission on demand', async () => {
  let allowPlayback!: () => void
  api.mediaSession.mockImplementation(() => new Promise<void>(resolve => { allowPlayback = resolve }))
  await mount()
  expect(api.list).toHaveBeenCalledWith(false, 0)
  expect(document.querySelector('.card-copy')?.textContent).toContain('学习如何上传制度文件')
  expect(document.querySelector('.cover img')).toBeTruthy()
  expect(document.body.textContent).not.toContain('上传视频')
  document.querySelector<HTMLButtonElement>('.card-button')!.click()
  await settle()
  expect(api.mediaSession).toHaveBeenCalledWith('17')
  expect(document.querySelector('video')).toBeNull()
  allowPlayback()
  await settle()
  const player = document.querySelector('video')
  expect(player?.getAttribute('src')).toBe('/portal/api/v1/learning-videos/17/stream')
  expect(player?.hasAttribute('autoplay')).toBe(false)
})

it('lets a global administrator retry a video upload without creating a second draft', async () => {
  workspace.isGlobalAdmin = true
  api.save.mockResolvedValue({ data: draft })
  api.upload.mockRejectedValueOnce(new Error('模拟网络中断')).mockResolvedValueOnce({ data: { ...draft, playable: true } })
  await mount()
  expect(api.list).toHaveBeenCalledWith(true, 0)
  await click('上传视频')
  const title = document.querySelector<HTMLInputElement>('.el-dialog form input:not([type=file])')!
  title.value = '知识库操作演示'
  title.dispatchEvent(new Event('input'))
  const fileInput = document.querySelector<HTMLInputElement>('input[aria-label="选择视频文件"]')!
  const file = new File(['video'], '演示.mp4', { type: 'video/mp4' })
  Object.defineProperty(fileInput, 'files', { value: { item: () => file } })
  fileInput.dispatchEvent(new Event('change'))
  await settle()
  await click('保存并上传')
  expect(api.save).toHaveBeenNthCalledWith(1, null, '知识库操作演示', '', null, '')
  expect(api.upload).toHaveBeenCalledWith('18', file, expect.any(Function))
  expect(document.body.textContent).toContain('可在此重试')
  await click('保存并上传')
  expect(api.save).toHaveBeenNthCalledWith(2, '18', '知识库操作演示', '', null, '')
  expect(api.upload).toHaveBeenCalledTimes(2)
})
