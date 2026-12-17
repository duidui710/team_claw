import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, defineComponent, h, KeepAlive, nextTick, onMounted, ref } from 'vue'
import { createI18n } from 'vue-i18n'
import { useChatCatalogRefresh } from '../useChatCatalogRefresh'
import ModelSelector from '@/components/chat/ModelSelector.vue'
import { chatCatalogProviders, type ChatModelCatalog } from '@/utils/chatModelCatalog'
import type { ProviderInfo } from '@/types'

const catalog = (live: boolean) => ({
  providers: [{ id:'company',name:'My provider',liveness:live?'LIVE':'REMOVED',available:live,
    enabled:true,configured:true,isCustom:true,isLocal:false,protocol:'openai-compatible',models:[{id:'model',name:'Test model'}] }],
  models:[],defaultModel:null,
} as ChatModelCatalog)
const read = vi.fn<(signal:AbortSignal)=>Promise<ChatModelCatalog>>()
let app: ReturnType<typeof createApp>
let live = false
const visible = ref(true)
const selected = vi.fn()
const flush = async () => { await Promise.resolve(); await Promise.resolve(); await nextTick(); await nextTick() }
async function mount() {
  const host = document.createElement('div')
  document.body.append(host)
  const Chat = defineComponent({ setup() {
    const providers = ref<ProviderInfo[]>([])
    const {refresh} = useChatCatalogRefresh(read, data=>{providers.value=chatCatalogProviders(data)},
      ()=>providers.value[0]?.liveness==='REMOVED',vi.fn())
    onMounted(refresh)
    return () => h('main',[
      h('textarea',{disabled:providers.value[0]?.liveness!=='LIVE'}),
      h(ModelSelector,{providers:providers.value,activeLabel:'Company',activeValue:'company::model',
        showAllStates:true,onOpen:refresh,onSelect:selected,showConfigureLink:false}),
    ])
  }})
  app=createApp({render:()=>h(KeepAlive,{},()=>visible.value?h(Chat):null)})
  app.use(createI18n({legacy:false,locale:'en',messages:{en:{}},missingWarn:false,fallbackWarn:false}))
  app.mount(host)
  await flush()
}
beforeEach(()=>{
  vi.useFakeTimers()
  // jsdom does not implement the selector's native scrolling method.
  Object.defineProperty(HTMLElement.prototype,'scrollIntoView',{configurable:true,value:vi.fn()})
  vi.spyOn(document,'visibilityState','get').mockReturnValue('visible')
  live=false
  visible.value=true
  selected.mockReset()
  read.mockReset().mockImplementation(async()=>catalog(live))
})
afterEach(()=>{app?.unmount();Reflect.deleteProperty(HTMLElement.prototype,"scrollIntoView"); document.body.innerHTML='';vi.restoreAllMocks();vi.useRealTimers()})
describe('chat catalog recovery',()=>{
  it('returns from provider settings with fresh liveness even with the route cached',async()=>{
    await mount()
    expect(read).toHaveBeenCalledTimes(1)
    expect(document.querySelector('textarea')?.disabled).toBe(true)
    visible.value=false; await flush()
    live=true
    window.dispatchEvent(new Event('focus'))
    await vi.advanceTimersByTimeAsync(31000)
    expect(read).toHaveBeenCalledTimes(1)
    visible.value=true;await flush()
    expect(read).toHaveBeenCalledTimes(2)
    expect(document.querySelector('textarea')?.disabled).toBe(false)
  })
  it('shows unavailable rows, protects ordinary accounts, and refreshes when opening',async()=>{
    await mount()
    document.querySelector<HTMLButtonElement>('.model-select-trigger')!.click()
    await flush()
    expect(read).toHaveBeenCalledTimes(2)
    expect(document.querySelector('.model-dropdown-item.dimmed')?.textContent).toContain('Test model')
    expect(document.querySelector('.model-empty')).toBeNull()
    expect(document.querySelector('.model-group-header__fix')).toBeNull()
    document.querySelector<HTMLElement>('.model-dropdown-item')!.click()
    expect(selected).not.toHaveBeenCalled()
    live=true
    await vi.advanceTimersByTimeAsync(30000);await flush()
    expect(document.querySelector('.model-dropdown-item.dimmed')).toBeNull()
    document.querySelector<HTMLElement>('.model-dropdown-item')!.click()
    expect(selected).toHaveBeenCalledWith('company::model')
    await vi.advanceTimersByTimeAsync(60000)
    expect(read).toHaveBeenCalledTimes(3)
  })
  it('rejects a late response from a prior activation and keeps a good result on transient failure',async()=>{
    let resolve!: (value:ChatModelCatalog)=>void
    read.mockImplementationOnce(()=>new Promise(done=>{resolve=done}))
    await mount()
    visible.value=false;await flush()
    expect(read.mock.calls[0][0].aborted).toBe(true)
    live=true
    visible.value=true;await flush()
    resolve(catalog(false));await flush()
    expect(document.querySelector('textarea')?.disabled).toBe(false)
    read.mockRejectedValueOnce(new Error('502'))
    window.dispatchEvent(new Event('focus'));await flush()
    expect(document.querySelector('textarea')?.disabled).toBe(false)
    await vi.advanceTimersByTimeAsync(30000);await flush()
    expect(read).toHaveBeenCalledTimes(4)
  })
})
