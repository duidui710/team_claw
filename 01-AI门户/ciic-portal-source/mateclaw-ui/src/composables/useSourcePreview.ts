import { ref } from 'vue'

export interface SourcePreviewTarget {
  kbId: string
  rawId: string
  title?: string
}

export const sourcePreviewVisible = ref(false)
export const sourcePreviewTarget = ref<SourcePreviewTarget | null>(null)

export function useSourcePreview() {
  function openSourcePreview(target: SourcePreviewTarget) {
    sourcePreviewTarget.value = target
    sourcePreviewVisible.value = true
  }

  function closeSourcePreview() {
    sourcePreviewVisible.value = false
  }

  return {
    sourcePreviewVisible,
    sourcePreviewTarget,
    openSourcePreview,
    closeSourcePreview,
  }
}
