<script setup lang="ts">
import { computed, onMounted, reactive, ref, nextTick } from 'vue'
import { OfficeBuilding, User, DocumentChecked, Connection, Refresh, Search, ArrowRight, Close } from '@element-plus/icons-vue'
import { http } from '@/api'
import { useRead, endpoint, status, issue, category, date, message, type Page, type Filters, type Organization, type Person, type Receipt, type Sync } from './audit'
import PersonDetail from './PersonDetail.vue'
import OrgDetail from './OrgDetail.vue'
import ReceiptDetail from './ReceiptDetail.vue'

const tabs = { organizations: '组织管理', persons: '人员管理', receipts: '推送记录', issues: '异常管理', sync: '同步监控' }
type Tab = keyof typeof tabs
const tab = ref<Tab>('organizations')
const filters = reactive<Record<Tab,Filters>>({
  organizations: { page: 1, status:'live', group:'', category:'' },
  persons: { page: 1, category:'', status:'' },
  receipts: { page: 1, kind:'', result:'' },
  issues: { page: 1, issue:'failed', kind:'' },
  sync: {},
})
const f = computed(() => filters[tab.value])
const view = computed(() => {
  if (tab.value !== 'issues') return tab.value
  return ({ failed:'receipts', missing:'persons', conflict:'persons', orphan:'organizations', directory:'gaps', admission:'gaps' } as Record<string,string>)[f.value.issue]
})
const { data: stats, error: statsError, load: summary } = useRead<{ organizations:number; employees:number; tests:number; effective:number; received?:string }>()
const { data: sync, error: syncError, load: monitor } = useRead<Sync>()
const { data, loading, error, checked, load, cancel } = useRead<Page<any>>()
const trail = ref<Organization[]>([])
const note = ref('')
const dialog = ref<HTMLDialogElement>()
const person = ref<Person>()
const org = ref<Organization>()
const receipt = ref<Receipt>()
const detailTime = ref('')
const busy = ref(false)
const retryError = ref('')
const cards = computed(() => [
  { name:'组织总数', value:stats.value?.organizations, info:'用户中心 · 未删除组织', icon:OfficeBuilding, tab:'organizations' as const },
  { name:'正式人员', value:stats.value?.employees, info:stats.value ? '有效账号 ' + stats.value.effective + ' · 另有测试身份 ' + stats.value.tests : '用户中心 · 未删除人员', icon:User, tab:'persons' as const },
  { name:'最近接收', value:stats.value && date(stats.value.received), info:'用户中心 · 回执保存时间', icon:DocumentChecked, tab:'receipts' as const },
  { name:'最近同步成功', value:sync.value && date(sync.value.last_success), info:sync.value?.last_error ? '门户 · 最近一次同步异常' : '门户 · 目录轮询', icon:Connection, tab:'sync' as const },
])
function list(page = 1) {
  f.value.page = page
  const params = { ...f.value }
  if (tab.value === 'issues') {
    if (params.issue === 'failed') { delete params.issue; params.result = '0' }
    else if (params.issue === 'orphan') { delete params.issue; params.group = 'missing' }
  }
  if (view.value !== 'sync') load(endpoint + view.value,params)
  else cancel()
}
function refresh() {
  summary(endpoint+'summary')
  monitor('/identity/sync')
  list(Number(f.value.page))
}
onMounted(refresh)
function go(key: Tab, reset = false) {
  tab.value = key
  note.value = ''
  if (reset) {
    if (key === 'organizations') trail.value = []
    filters[key] = { page:1, category:key === 'persons' ? 'EMPLOYEE' : '', status:['persons','organizations'].includes(key) ? 'live' : '', group:'', kind:'', result:'' }
  }
  if (key === 'sync') monitor('/identity/sync')
  list(Number(f.value.page || 1))
}
function changeIssue() {
  filters.issues = { issue:filters.issues.issue, page:1, kind:'' }
  list()
}
function tree(path: Organization[]) {
  if (new Set(path.map(node=>node.code)).size !== path.length) {
    note.value = '上级关系形成循环，已停止展开。请核对上级组织编码。'
    return
  }
  note.value = ''
  trail.value = path
  filters.organizations = { page:1, q:'', status:'', category:'', group:path.length ? '' : 'roots', parent:path.at(-1)?.code || '' }
  list()
}
function show(row: any, time = checked.value) {
  person.value = row.person_code !== undefined ? row : undefined
  org.value = row.code !== undefined ? row : undefined
  receipt.value = row.request_id ? row : undefined
  detailTime.value = time
  nextTick(() => { if (!dialog.value?.open) dialog.value?.showModal() })
}
function changed() {
  dialog.value?.close()
  note.value = '准入设置已更新，角色保持不变。'
  list(Number(f.value.page))
}
async function retry() {
  if (!window.confirm('确认执行一次目录同步？如游标失效，可能需要重建目录基线。此操作将记录到日志。')) return
  busy.value = true
  retryError.value = ''
  try {
    await http.post('/identity/sync/retry')
    await monitor('/identity/sync')
  } catch (e) { retryError.value = message(e) }
  finally { busy.value = false }
}
</script>

<template>
<main class="mdm">
  <header>
    <div><h1>主数据管理</h1><p>核对组织、人员与门户访问状态 · 时间均为北京时间</p></div>
    <button @click="refresh"><Refresh />刷新数据</button>
  </header>
  <div class="metrics">
    <button v-for="(card,i) in cards" :key="card.tab" @click="go(card.tab,true)" :class="{ fault: i===3 && sync?.last_error }">
      <span><component :is="card.icon" />{{ card.name }}</span>
      <b :class="{ small:i>1 || card.value == null }">{{ card.value ?? ((i===3 ? syncError : statsError) ? '不可用' : '加载中…') }}</b>
      <small>{{ card.info }}</small>
    </button>
  </div>
  <p v-if="statsError" role="alert">{{ statsError }} <button @click="summary(endpoint+'summary')">重试概览</button></p>
  <p v-if="syncError" role="alert">同步状态读取失败 · {{ syncError }} <button @click="monitor('/identity/sync')">重试</button></p>
  <section class="panel">
    <nav><button v-for="(label,key) in tabs" :key="key" :aria-pressed="tab===key" @click="go(key)">{{ label }}</button></nav>
    <p v-if="note" class="note" role="status">{{ note }}</p>
    <template v-if="tab==='sync'">
      <div class="sync" v-if="sync">
        <h2>门户目录同步 <span class="pill" :class="{warn: !sync.scheduled || sync.last_error}">{{ !sync.scheduled ? '调度关闭' : sync.last_error ? '最近异常' : '已开启调度' }}</span></h2>
        <dl>
          <dt>最后成功</dt><dd>{{ date(sync.last_success) }}</dd>
          <dt>最近错误</dt><dd>{{ sync.last_error || '无' }}</dd>
          <dt>目录基线</dt><dd>{{ sync.sync_cursor ? '已记录同步游标' : '等待建立基线' }}</dd>
          <dt>检查时间</dt><dd>{{ date(sync.checked_at) }}</dd>
        </dl>
        <p>轮询成功不保证每条人员记录都已收录。重试会执行一次目录同步，不会要求主数据方重新推送。</p>
        <button class="primary" :disabled="busy" @click="retry">{{ busy ? '同步中…' : '重试一次同步' }}</button>
        <p v-if="retryError" role="alert">{{ retryError }}</p>
      </div>
      <p v-else-if="!syncError">正在查询同步状态…</p>
    </template>
    <template v-else>
      <form class="tools" @submit.prevent="list()">
        <select v-if="tab==='issues'" v-model="f.issue" aria-label="异常类型" @change="changeIssue">
          <option value="failed">历史推送失败</option><option value="conflict">启用账号重复</option>
          <option value="missing">人员所属组织缺失</option><option value="orphan">上级组织缺失</option>
          <option value="directory">门户目录未收录</option><option value="admission">准入与初始化待核对</option>
        </select>
        <template v-if="view==='organizations' || view==='persons'">
          <input v-model.trim="f.q" maxlength="128" :placeholder="view==='persons' ? '账号 / 姓名 / 人员编码' : '组织编码 / 名称'" />
          <template v-if="tab!=='issues'">
            <input v-if="tab==='persons'" v-model.trim="f.org" maxlength="100" placeholder="所属组织编码" />
            <select v-model="f.category" aria-label="类别" @change="list()">
              <option value="">全部类别</option>
              <template v-if="tab==='persons'"><option value="EMPLOYEE">正式人员</option><option value="TEST">测试身份</option></template>
              <template v-else><option value="01">公司</option><option value="02">部门</option></template>
            </select>
            <select v-model="f.status" aria-label="状态" @change="list()">
              <option value="">全部状态</option><option value="live">未删除</option><option value="active">启用</option>
              <option value="inactive">停用</option><option value="deleted">已删除</option><option v-if="tab==='persons'" value="locked">锁定</option>
            </select>
          </template>
        </template>
        <template v-if="view==='receipts'">
          <input v-model.trim="f.batch" maxlength="128" placeholder="批次号（精确匹配）" />
          <select v-model="f.kind" aria-label="类型" @change="list()"><option value="">全部类型</option><option value="ORGANIZATION">组织</option><option value="PERSON">人员</option></select>
          <select v-if="tab==='receipts'" v-model="f.result" aria-label="接收结果" @change="list()"><option value="">全部结果</option><option value="1">成功</option><option value="0">含失败</option></select>
          <input v-model="f.from" type="date" aria-label="起始日期" />至<input v-model="f.to" type="date" aria-label="截止日期" />
        </template>
        <button v-if="view!=='gaps'" class="primary"><Search />查询</button>
        <button type="button" v-if="tab!=='issues'" @click="go(tab,true)">重置</button>
      </form>
      <div class="crumb" v-if="tab==='organizations'">
        <button @click="go('organizations',true)">全部组织</button> / <button @click="tree([])">根组织</button>
        <template v-for="(node,i) in trail" :key="node.id"> / <button @click="tree(trail.slice(0,i+1))">{{ node.name }}</button></template>
        <small>{{ trail.length ? '直属下级' : f.group==='roots' ? '无上级组织' : '点击下级逐层展开' }}</small>
      </div>
      <p v-if="view==='receipts'">每行代表一次请求。打开明细可按 pkId、CODE、VERSION 和处理结果核对。</p>
      <p v-if="view==='gaps'">范围为已有门户映射的人员。人工登记可能没有目录事件，目录缺失不等于登录失败。</p>
      <p v-if="error" role="alert">{{ error }} <button @click="list(Number(f.page))">重试</button></p>
      <p v-else-if="loading" class="empty">正在查询…</p>
      <template v-else-if="data">
        <div class="scroll">
          <table>
            <thead><tr>
              <template v-if="view==='organizations'"><th>组织名称 / 编码</th><th>类别</th><th>上级组织</th><th>状态</th><th>工作区</th><th>版本</th><th>操作</th></template>
              <template v-if="view==='persons'"><th>姓名 / 账号</th><th>人员编码</th><th>公司 / 部门</th><th>用户中心</th><th>门户访问</th><th>角色</th><th>操作</th></template>
              <template v-if="view==='gaps'"><th>门户账号</th><th>中心 ID</th><th>目录</th><th>准入</th><th>初始化</th><th>门户状态</th></template>
              <template v-if="view==='receipts'"><th>接收时间</th><th>批次号</th><th>类型</th><th>条数</th><th>结果</th><th>操作</th></template>
            </tr></thead>
            <tbody>
              <tr v-for="r in data.rows" :key="r.id || r.request_id || r.center_user_id">
                <template v-if="view==='organizations'">
                  <td><button class="link" @click="show(r)">{{ r.name }}</button><small>{{ r.code }}</small></td>
                  <td>{{ category(r.org_category) }}</td><td>{{ r.parent_name || (r.parent_code ? '上级缺失' : '无上级') }}<small>{{ r.parent_code }}</small></td>
                  <td><span class="pill" :class="{warn: status(r)!=='已启用'}">{{ status(r) }}</span></td>
                  <td>{{ r.workspace_deleted ? '已删除' : r.workspace ? '已关联' : '未关联' }}</td><td>{{ r.source_version }}</td>
                  <td><button v-if="r.children && tab==='organizations'" class="link" @click="tree([...trail,r])">下级<ArrowRight /></button><button v-else class="link" @click="show(r)">详情</button></td>
                </template>
                <template v-if="view==='persons'">
                  <td><button class="link" @click="show(r)">{{ r.display_name }}</button> <span v-if="r.category==='TEST'" class="pill warn">测试</span><small>{{ r.login_name || '未提供账号' }}</small></td>
                  <td>{{ r.person_code || '—' }}</td><td>{{ r.company_name || r.company_code || '—' }}<small>{{ r.department_name || r.department_code }}</small></td>
                  <td>{{ status(r) }}</td><td><span class="pill" :class="{warn:issue(r)!=='已准入'}">{{ issue(r) }}</span></td>
                  <td>{{ r.role==='admin' ? '管理员' : r.role==='user' ? '普通用户' : '—' }}</td><td><button class="link" @click="show(r)">详情</button></td>
                </template>
                <template v-if="view==='receipts'">
                  <td>{{ date(r.received_at) }}</td><td>{{ r.batch_id || '未提供' }}</td><td>{{ r.kind==='PERSON' ? '人员' : r.kind==='ORGANIZATION' ? '组织' : '其他' }}</td>
                  <td>{{ r.item_count }}</td><td><span class="pill" :class="{warn:r.overall_status!=='1'}">{{ r.overall_status==='1' ? '成功' : '含失败' }}</span></td>
                  <td><button class="link" @click="show(r)">明细<ArrowRight /></button></td>
                </template>
                <template v-if="view==='gaps'">
                  <td>{{ r.nickname || '未关联' }}<small>{{ r.username }}</small></td><td>{{ r.center_user_id }}</td>
                  <td>{{ r.directory_id ? '已收录' : '未收录' }}</td><td>{{ r.admitted ? '已准入' : '已撤销' }}</td>
                  <td>{{ r.initialized ? '已初始化' : '未初始化' }}</td><td>{{ !r.username ? '未关联' : r.enabled && !r.deleted ? '启用' : '停用' }}</td>
                </template>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-if="!data.rows.length" class="empty">没有符合条件的记录</p>
        <footer>共 {{ data.total }} 条 <button :disabled="data.page<=1" @click="list(data.page-1)">上一页</button>
          {{ data.page }} / {{ Math.max(1,Math.ceil(data.total/data.size)) }}
          <button :disabled="data.page*data.size>=data.total" @click="list(data.page+1)">下一页</button>
        </footer>
      </template>
    </template>
  </section>
  <dialog ref="dialog" aria-label="记录详情" @click.self="dialog?.close()" @close="person=undefined; org=undefined; receipt=undefined">
    <article>
      <button class="close" aria-label="关闭" @click="dialog?.close()"><Close /></button>
      <PersonDetail v-if="person" :person="person" :checked="detailTime" @changed="changed" />
      <OrgDetail v-else-if="org" :org="org" @select="show" />
      <ReceiptDetail v-else-if="receipt" :receipt="receipt" :failed-only="tab==='issues'" />
    </article>
  </dialog>
</main>
</template>
<style src="./management.css"></style>
