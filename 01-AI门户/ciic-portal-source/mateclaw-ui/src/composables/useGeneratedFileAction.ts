import { ref } from 'vue'

export interface GeneratedFileTarget {
  url: string
  name: string
}

export const activeGeneratedFile = ref<GeneratedFileTarget | null>(null)

export function openGeneratedFileAction(target: GeneratedFileTarget) {
  activeGeneratedFile.value = target
}

export function closeGeneratedFileAction() {
  activeGeneratedFile.value = null
}
