import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createApp, nextTick } from 'vue'
import Management from './Management.vue'
const http = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn(), post: vi.fn() }))
vi.mock('@/api', () => ({ http }))

let app: ReturnType<typeof createApp>
const tick = async () => { await Promise.resolve(); await nextTick(); await nextTick() }
const select = (name:string) => {
  const btn = Array.from(document.querySelectorAll('button')).find(item=>item.textContent?.trim() === name)
  if (!btn) throw new Error('missing '+name)
  btn.click()
}
function mount() {
  const div = document.createElement('div')
  document.body.append(div)
  app = createApp(Management)
  app.mount(div)
}
beforeEach(() => {
  vi.resetAllMocks()
  http.get.mockImplementation(async (path: string) => {
    if(path === '/identity/mdm/summary') return {data:{organizations:0,employees:0,tests:1,effective:0}}
    if(path === '/identity/sync') return {data:{scheduled:true}}
    if(path === '/identity/mdm/persons') return {data:{page:1,size:20,total:1,rows:[
      {id:'test',category:'TEST',login_name:'sample',person_code:'T1',display_name:'测试人员',active:true,
        admitted:true,initialized:true,portal_enabled:true,cached:false,role:'user',user_id:'2100000000000000001'}
    ]}}
    if(path === '/identity/mdm/organizations') return {data:{rows:[],page:1,size:20,total:0}}
    throw new Error('unexpected '+path)
  })
})
afterEach(()=>{app?.unmount();document.body.innerHTML=''})
describe('MDM portal administration',()=>{
  it('distinguishes empty responses, service failure and manual accounts',async()=>{
    mount()
    await tick()
    expect(document.body.textContent).toContain('没有符合条件的记录')
    http.get.mockRejectedValueOnce(new Error('服务暂不可用'))
    select('人员管理')
    await tick()
    expect(document.body.textContent).toContain('服务暂不可用')
    expect(document.body.textContent).not.toContain('没有符合条件的记录')
    select('重试')
    await tick()
    document.querySelector('dialog')!.showModal = vi.fn()
    select('测试人员')
    await tick()
    expect(document.body.textContent).toContain('已登记，目录未收录')
    expect(document.body.textContent).toContain('2100000000000000001')
    select('角色变更工单')
    await tick()
    expect(document.body.textContent).toContain('预期影响 1 行')
    expect(http.put).not.toHaveBeenCalled()
    expect(http.post).not.toHaveBeenCalled()
  })
  it('aborts obsolete responses and keeps refresh read only',async()=>{
    let resolve!: (value:unknown)=>void
    mount()
    await tick()
    http.get.mockImplementationOnce(() => new Promise(done=>{resolve=done}))
    select('人员管理')
    await tick()
    const signal = http.get.mock.calls.at(-1)![1].signal
    select('组织管理')
    await tick()
    expect(signal.aborted).toBe(true)
    resolve({data:{rows:[{name:'过期结果'}]}})
    await tick()
    expect(document.body.textContent).not.toContain('过期结果')
    select('刷新数据')
    await tick()
    expect(http.get.mock.calls.every(([url])=>url.startsWith('/identity/'))).toBe(true)
    expect(http.post).not.toHaveBeenCalled()
    expect(http.put).not.toHaveBeenCalled()
  })
})
