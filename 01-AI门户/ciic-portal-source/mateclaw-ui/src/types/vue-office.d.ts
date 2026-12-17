declare module '@vue-office/docx/lib/v3/vue-office-docx.mjs' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<{
    src: string | ArrayBuffer | Blob
    options?: Record<string, unknown>
  }>
  export default component
}

declare module '@vue-office/excel/lib/v3/vue-office-excel.mjs' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<{
    src: string | ArrayBuffer | Blob
    options?: Record<string, unknown>
  }>
  export default component
}

declare module '@vue-office/pptx/lib/v3/vue-office-pptx.mjs' {
  import type { DefineComponent } from 'vue'
  const component: DefineComponent<{
    src: string | ArrayBuffer | Blob
    options?: Record<string, unknown>
  }>
  export default component
}
