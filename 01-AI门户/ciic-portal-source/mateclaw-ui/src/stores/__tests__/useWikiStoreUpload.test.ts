import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
const mocks = vi.hoisted(() => ({ upload: vi.fn(), text: vi.fn(), info: vi.fn() }))
vi.mock('@/api/index', () => ({ wikiApi: { uploadRaw: mocks.upload, addRawText: mocks.text } }))
vi.mock('@/composables/useMcToast', () => ({ mcToast: { info: mocks.info } }))
import { useWikiStore } from '../useWikiStore'

describe('authoritative upload status', () => {
  beforeEach(() => { setActivePinia(createPinia()); vi.clearAllMocks() })
  it('keeps a completed duplicate completed instead of starting a fictitious task', async () => {
    mocks.upload.mockResolvedValue({ data: { id: 42, processingStatus: 'completed', uploadAction: 'reused', progressDone: 2 } })
    const store = useWikiStore()
    const file = new File(['same content'], 'policy.txt', { type: 'text/plain' })
    const raw = await store.uploadRawFile(1, file, undefined, 'auto')
    expect(raw.processingStatus).toBe('completed')
    expect(raw.progressDone).toBe(2)
    expect(store.rawMaterials[0]?.processingStatus).toBe('completed')
    expect(mocks.info).toHaveBeenCalledTimes(1)
    await store.uploadRawFile(1, file, undefined, 'auto')
    expect(store.rawMaterials).toHaveLength(1)
  })
  it('also preserves the state returned for text uploads', async () => {
    mocks.text.mockResolvedValue({ data: { id: 43, processingStatus: 'completed', uploadAction: 'reused' } })
    const store = useWikiStore()
    const raw = await store.addRawText(1, 'policy', 'same content', 'auto')
    expect(raw.processingStatus).toBe('completed')
    expect(store.rawMaterials[0]?.processingStatus).toBe('completed')
  })
})
