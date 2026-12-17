import { afterEach, describe, expect, it, vi } from 'vitest'
import { http, wikiApi } from '@/api/index'

const part = 2 * 1024 * 1024
function uploadData(size: number) {
  const data = new FormData()
  data.append('file', new File([new Uint8Array(size)], '教材.PDF'))
  data.append('ingestMode', 'auto')
  return data
}

describe('knowledge PDF transport', () => {
  afterEach(() => { vi.restoreAllMocks() })

  it('sends sequential parts, accepts string offsets and reports completion only after the material ID', async () => {
    const total = 8987502
    const progress = vi.fn()
    const offsets: number[] = []
    vi.spyOn(http, 'post').mockImplementation(async (path, body): Promise<any> => {
      expect(path).toBe('/wiki/knowledge-bases/41/raw/pdf-part')
      const data = body as FormData
      const offset = Number(data.get('offset'))
      expect(data.get('uploadId')).toBe(offset ? 'abc' : null)
      expect(data.get('title')).toBe('教材.PDF')
      expect(data.get('ingestMode')).toBe('auto')
      const end = offset + (data.get('file') as File).size
      offsets.push(offset)
      expect(progress).not.toHaveBeenCalledWith(100)
      return { data: end === total ? { id: '43' } : { uploadId: 'abc', nextOffset: String(end) } }
    })
    expect((await wikiApi.uploadRaw(41, uploadData(total), progress)).data.id).toBe('43')
    expect(offsets).toEqual([0, part, 2 * part, 3 * part, 4 * part])
    expect(progress).toHaveBeenCalledWith(100)
  })

  it('stops on an inconsistent acknowledgement', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: { uploadId: 'abc', nextOffset: 1 } })
    await expect(wikiApi.uploadRaw(41, uploadData(3 * part))).rejects.toThrow('进度不一致')
    expect(post).toHaveBeenCalledTimes(1)
  })

  it('keeps the original endpoint through 4 MiB', async () => {
    const post = vi.spyOn(http, 'post').mockResolvedValue({ data: { id: '43' } })
    await wikiApi.uploadRaw(41, uploadData(2 * part))
    expect(post.mock.calls[0][0]).toBe('/wiki/knowledge-bases/41/raw/upload')
  })
})
