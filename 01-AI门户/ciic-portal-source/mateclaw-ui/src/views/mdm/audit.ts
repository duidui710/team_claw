import { onScopeDispose, ref, shallowRef } from 'vue'
import { http } from '@/api'

export interface Person {
  id: string; display_name: string; login_name: string; person_code: string; category: string
  active: boolean; deleted: boolean; locked: boolean; iam_bound: boolean
  company_code?: string; department_code?: string; company_name?: string; department_name?: string
  source_version?: string; state_version: string; cached: boolean; cached_version?: string
  admitted?: boolean; initialized?: boolean; user_id?: string; role?: string; username?: string; portal_enabled?: boolean
}
export interface Organization {
  id: string; name: string; code: string; parent_code?: string; dimension: string; org_category?: string
  active: boolean; deleted: boolean; parent_name?: string; parent_active: boolean; parent_deleted: boolean
  children: boolean; workspace?: string; workspace_id?: string; workspace_deleted?: boolean
  source_version: string; cached: boolean; cached_version?: string
}
export interface Receipt {
  request_id: string; batch_id: string; received_at: string; kind: string
  item_count: number; http_status: number; overall_status: string
}
export interface Page<T> { rows: T[]; total: number; page: number; size: number }
export interface Sync { scheduled: boolean; last_success?: string; last_error?: string; checked_at: string; sync_cursor?: string }
export type Filters = Record<string, string | number>
export const endpoint = '/identity/mdm/'
export const date = (v?: string) => v ? new Date(v).toLocaleString('zh-CN', {
  timeZone: 'Asia/Shanghai', hour12: false, year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit',
}) : '暂无记录'
export const status = (v: Person | Organization) => v.deleted ? '已删除' : !v.active ? '已停用' :
  'locked' in v && v.locked ? '已锁定' : '已启用'
export const category = (v?: string) => v === '01' ? '公司 · 01' : v === '02' ? '部门 · 02' : v || '未提供'
export const issue = (p: Person) => !p.admitted ? (p.admitted == null ? '未准入' : '已撤销') :
  !p.initialized ? '待初始化' : !p.portal_enabled ? '门户账号异常' : '已准入'
export const message = (e: any) => e.response?.status === 403 ? '无操作权限，请确认当前账号是门户全局管理员' :
  e.response?.data?.msg || (e.response?.status === 404 ? '未找到查询接口，请检查服务版本' :
    e.isAxiosError ? '请求失败，请稍后重试' : e.message || '查询失败')

export function useRead<T>() {
  const data = shallowRef<T>()
  const error = ref('')
  const loading = ref(false)
  const checked = ref('')
  let current: AbortController | undefined
  function cancel() { current?.abort(); loading.value = false }
  onScopeDispose(cancel)
  async function load(path: string, params: Filters = {}) {
    cancel()
    const request = new AbortController()
    current = request
    data.value = undefined
    loading.value = true
    error.value = ''
    try {
      const response = await http.get(path, { params: { ...params }, signal: request.signal })
      if (request.signal.aborted) return
      if (!response.data) throw new Error('未收到有效数据')
      data.value = response.data
      checked.value = new Date().toISOString()
    } catch (e) {
      if (!request.signal.aborted) error.value = message(e)
    } finally {
      if (!request.signal.aborted) loading.value = false
    }
  }
  return { data, error, checked, loading, load, cancel }
}
