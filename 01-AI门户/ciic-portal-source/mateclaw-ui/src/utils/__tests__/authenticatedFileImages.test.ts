import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { installAuthenticatedFileImages } from '../authenticatedFileImages'
const api = vi.hoisted(() => ({ fetchAuthenticatedBlob: vi.fn() }))
vi.mock('@/api', () => api)
let stop: (() => void) | undefined
const settle = async () => { await new Promise(resolve => setTimeout(resolve, 0)) }
beforeEach(() => {
  vi.clearAllMocks(); document.body.innerHTML = ''
  vi.stubGlobal('URL', Object.assign(URL, { createObjectURL: vi.fn(() => 'blob:audit-raster'), revokeObjectURL: vi.fn() }))
})
afterEach(() => { stop?.(); stop = undefined; document.body.innerHTML = ''; vi.unstubAllGlobals() })
it('loads protected images with authenticated fetch and revokes the blob on removal', async () => {
  api.fetchAuthenticatedBlob.mockResolvedValue(new Blob(['png'], { type: 'image/png' }))
  document.body.innerHTML = '<img data-auth-file-src="/api/v1/files/generated/one" alt="cover">'
  stop = installAuthenticatedFileImages(); await settle()
  expect(api.fetchAuthenticatedBlob).toHaveBeenCalledWith('/api/v1/files/generated/one')
  expect(document.querySelector('img')!.src).toBe('blob:audit-raster')
  document.querySelector('img')!.remove(); await settle()
  expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:audit-raster')
})
it('does not turn HTML or SVG bytes into a navigable blob preview', async () => {
  api.fetchAuthenticatedBlob.mockResolvedValue(new Blob(['<svg/>'], { type: 'image/svg+xml' }))
  document.body.innerHTML = '<img data-auth-file-src="/api/v1/files/generated/one" alt="cover">'
  stop = installAuthenticatedFileImages(); await settle()
  expect(document.querySelector('img')!.hasAttribute('src')).toBe(false)
  expect(URL.createObjectURL).not.toHaveBeenCalled()
})
it('does not attach an in-flight result to an unmounted page', async () => {
  let resolve!: (blob: Blob) => void
  api.fetchAuthenticatedBlob.mockReturnValue(new Promise<Blob>(done => { resolve = done }))
  document.body.innerHTML = '<img data-auth-file-src="/api/v1/files/generated/one">'
  stop = installAuthenticatedFileImages(); stop(); stop = undefined
  resolve(new Blob(['png'], { type: 'image/png' })); await settle()
  expect(URL.createObjectURL).not.toHaveBeenCalled()
})
