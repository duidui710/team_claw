import { fetchAuthenticatedBlob } from '@/api'

/** Populate sanitized Markdown images without putting login tokens in URLs. */
export function installAuthenticatedFileImages(root: Document | HTMLElement = document) {
  const attempted = new WeakSet<HTMLImageElement>()
  const urls = new Map<HTMLImageElement, string>()
  let active = true
  async function load(image: HTMLImageElement) {
    if (attempted.has(image)) return
    attempted.add(image)
    try {
      const blob = await fetchAuthenticatedBlob(image.dataset.authFileSrc || '')
      if (!active || !image.isConnected) return
      if (!/^image\/(png|jpeg|gif|webp)$/i.test(blob.type)) throw new Error('File is not a safe raster image')
      const url = URL.createObjectURL(blob)
      urls.set(image, url); image.src = url
    } catch {
      if (active && image.isConnected) image.alt = `${image.alt || '图片'}（无法预览，可通过文件入口下载）`
    }
  }
  function scan() {
    for (const [image, url] of urls) {
      if (!image.isConnected) { URL.revokeObjectURL(url); urls.delete(image) }
    }
    root.querySelectorAll<HTMLImageElement>('img[data-auth-file-src]').forEach(image => { void load(image) })
  }
  const observer = new MutationObserver(scan)
  observer.observe(root, { childList: true, subtree: true })
  scan()
  return () => { active = false; observer.disconnect(); urls.forEach(url => URL.revokeObjectURL(url)); urls.clear() }
}
