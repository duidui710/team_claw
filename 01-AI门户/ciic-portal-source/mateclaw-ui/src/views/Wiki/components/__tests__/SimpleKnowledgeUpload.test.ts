import { createApp, nextTick } from 'vue'
import { createI18n } from 'vue-i18n'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import zh from '@/i18n/locales/zh-CN'
import SimpleKnowledgeUpload from '../SimpleKnowledgeUpload.vue'

const api = vi.hoisted(() => ({
  listRaw: vi.fn(), changeRawMode: vi.fn(), confirm: vi.fn(), uploadRawFile: vi.fn(),
  fetchRawMaterials: vi.fn(), currentKB: { id: 42 },
}))
vi.mock('@/api/index', () => ({ wikiApi: api }))
vi.mock('@/stores/useWikiStore', () => ({ useWikiStore: () => api }))
vi.mock('@/components/common/useConfirm', () => ({ mcConfirm: api.confirm }))
vi.mock('@/composables/useMcToast', () => ({ mcToast: { error: vi.fn() } }))

const raw = { id: '2132723744161165313', kbId: 42, title: 'test.docx', ingestMode: 'wiki' }
const host = document.createElement('div')
let app: ReturnType<typeof createApp>
const button = (selector: string) => host.querySelector<HTMLButtonElement>(selector)
async function tick(ms = 0) {
  await vi.advanceTimersByTimeAsync(ms)
  await nextTick()
}
async function upload(status: object) {
  api.uploadRawFile.mockResolvedValue({ ...raw, processingStatus: 'pending' })
  api.listRaw.mockResolvedValue({ data: [{ ...raw, ...status }] })
  const input = host.querySelector('input[type=file]')!
  Object.defineProperty(input, 'files', { value: [new File(['test'], raw.title)] })
  input.dispatchEvent(new Event('change'))
  await nextTick()
  button('.simple-start-btn')!.click()
  await tick()
}

describe('knowledge extraction progress and recovery', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.resetAllMocks()
    app = createApp(SimpleKnowledgeUpload)
    app.use(createI18n({ legacy: false, locale: 'zh-CN', messages: { 'zh-CN': zh } }))
    app.mount(host)
  })
  afterEach(() => {
    app.unmount()
    vi.useRealTimers()
  })

  it('shows chunk and page counts, then switches a timed-out material only after confirmation', async () => {
    await upload({ processingStatus: 'processing', progressPhase: 'route', progressDone: 1, progressTotal: 3 })
    expect(host.textContent).toContain('1/3 块')
    api.listRaw.mockResolvedValue({ data: [{ ...raw, processingStatus: 'processing', progressPhase: 'phase-b', progressDone: 2, progressTotal: 5 }] })
    await tick(2500)
    expect(host.textContent).toContain('2/5 页')
    api.listRaw.mockResolvedValue({ data: [{ ...raw, processingStatus: 'failed', errorCode: 'TIMEOUT' }] })
    await tick(2500)
    expect(host.textContent).toContain('模型响应超时')
    api.confirm.mockResolvedValueOnce(false).mockResolvedValueOnce(true)
    button('.keep-original')!.click()
    await tick()
    expect(api.changeRawMode).not.toHaveBeenCalled()
    api.listRaw.mockResolvedValue({ data: [{ ...raw, ingestMode: 'standard', processingStatus: 'completed' }] })
    button('.keep-original')!.click()
    await tick()
    expect(api.changeRawMode).toHaveBeenCalledWith(42, raw.id, 'standard')
    expect(api.uploadRawFile).toHaveBeenCalledTimes(1)
    expect(host.textContent).toContain('文件处理完成')
    expect(button('.keep-original')).toBeNull()
  })

  it.each([
    ['cancelled', 'wiki', '已取消', false],
    ['partial', 'wiki', '部分完成', true],
    ['failed', 'standard', '处理失败', false],
    ['failed', 'wiki', '模型拒绝了提取请求', true],
  ])('renders %s in %s mode', async (processingStatus, ingestMode, label, canSwitch) => {
    await upload({ processingStatus, ingestMode, errorCode: processingStatus === 'failed' ? 'BAD_REQUEST' : null })
    expect(host.textContent).toContain(label)
    expect(Boolean(button('.keep-original'))).toBe(canSwitch)
    expect(api.changeRawMode).not.toHaveBeenCalled()
    expect(vi.getTimerCount()).toBe(0)
  })
})
