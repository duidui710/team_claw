import { beforeEach, describe, expect, it, vi } from 'vitest'
const mocks = vi.hoisted(() => ({ confirm: vi.fn() }))
vi.mock('@/components/common/useConfirm', () => ({ mcConfirm: mocks.confirm }))
import { isUploadCancelled, requestWikiUpload } from '../wikiUpload'

describe('knowledge upload confirmation', () => {
  beforeEach(() => vi.clearAllMocks())
  it('does not prompt for a normal or reused upload', async () => {
    const request = vi.fn().mockResolvedValue({ id: 1, processingStatus: 'completed' })
    expect(await requestWikiUpload(request)).toEqual({ id: 1, processingStatus: 'completed' })
    expect(mocks.confirm).not.toHaveBeenCalled()
    expect(request).toHaveBeenCalledWith(false)
  })
  it('retries only after explicit confirmation', async () => {
    const request = vi.fn().mockRejectedValueOnce(new Error('MODE_CHANGE_CONFIRM_REQUIRED')).mockResolvedValueOnce('ok')
    mocks.confirm.mockResolvedValueOnce(true)
    expect(await requestWikiUpload(request)).toBe('ok')
    expect(request.mock.calls).toEqual([[false], [true]])
  })
  it('cancelling does not send a confirmed mutation', async () => {
    const request = vi.fn().mockRejectedValue(new Error('MODE_CHANGE_CONFIRM_REQUIRED'))
    mocks.confirm.mockResolvedValueOnce(false)
    try { await requestWikiUpload(request); expect.fail('must cancel') } catch (error) { expect(isUploadCancelled(error)).toBe(true) }
    expect(request).toHaveBeenCalledTimes(1)
  })
  it('busy requests are surfaced without a confirmation retry', async () => {
    const request = vi.fn().mockRejectedValue(new Error('MATERIAL_BUSY'))
    await expect(requestWikiUpload(request)).rejects.toThrow('MATERIAL_BUSY')
    expect(mocks.confirm).not.toHaveBeenCalled()
  })
})
