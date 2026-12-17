import { mcConfirm } from '@/components/common/useConfirm'

let confirmations: Promise<unknown> = Promise.resolve()

export function isUploadCancelled(error: unknown): boolean {
  return error instanceof Error && error.name === 'AbortError'
}

export async function requestWikiUpload<T>(request: (confirmed: boolean) => Promise<T>): Promise<T> {
  try {
    return await request(false)
  } catch (error) {
    if (!(error instanceof Error) || !error.message.includes('MODE_CHANGE_CONFIRM_REQUIRED')) throw error
    // Batch uploads must not replace each other's confirmation dialog.
    const decision = confirmations.then(() => mcConfirm({
      title: '切换入库方式',
      message: '该文件已存在。切换方式会重新整理知识；全部整理成功后才替换旧结果。失败或取消会保留已有知识。是否继续？',
      confirmText: '确认重新整理',
      tone: 'primary',
    }))
    confirmations = decision.catch(() => undefined)
    if (!await decision) {
      const cancelled = new Error('已取消切换入库方式')
      cancelled.name = 'AbortError'
      throw cancelled
    }
    return request(true)
  }
}
