<template>
  <div class="page-container">
    <div class="page-shell">
      <div class="page-header">
        <div class="page-lead">
          <div class="page-kicker">MDM 主数据接入</div>
          <h1 class="page-title">主数据管理</h1>
          <p class="page-desc">查看 MDM 已推送到门户的组织与人员资料（只读）。</p>
        </div>
        <button class="btn-primary" :disabled="loading" @click="refreshAll">
          <span v-if="loading" class="spinner"></span>
          <svg v-else width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M21 12a9 9 0 1 1-2.64-6.36"/><polyline points="21 3 21 9 15 9"/></svg>
          刷新
        </button>
      </div>
      <p v-if="loadError" role="alert" class="load-error">{{ loadError }}</p>

      <!-- 概览统计 -->
      <div class="stat-grid">
        <div class="stat-card">
          <div class="stat-label">组织总数</div>
          <div class="stat-value">{{ stats.organizations }}</div>
          <div class="stat-sub">启用 {{ stats.organizationsActive }}</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">人员总数</div>
          <div class="stat-value">{{ stats.persons }}</div>
          <div class="stat-sub">有效账号 {{ stats.personsActive }}</div>
        </div>
        <div class="stat-card stat-card-wide">
          <div class="stat-label">最近一次接收</div>
          <div class="stat-value stat-value-sm">{{ stats.lastSyncAt ? formatTime(stats.lastSyncAt) : '—' }}</div>
          <div class="stat-sub">按人员或组织 CODE 和 VERSION 识别重复数据</div>
        </div>
      </div>

      <!-- 工具栏 -->
      <div class="toolbar">
        <div class="search-wrap">
          <input
            v-model="keyword"
            class="form-input search-input"
            type="text"
            placeholder="搜索 CODE / 名称 / 用户名 / 邮箱"
            @keyup.enter="onSearch"
          />
          <button class="btn-secondary" @click="onSearch">搜索</button>
        </div>
        <div class="tab-switch">
          <button class="tab-btn" :class="{ active: activeTab === 'orgs' }" @click="switchTab('orgs')">组织（{{ stats.organizations }}）</button>
          <button class="tab-btn" :class="{ active: activeTab === 'persons' }" @click="switchTab('persons')">人员（{{ stats.persons }}）</button>
        </div>
      </div>

      <!-- 组织表格 -->
      <div v-if="activeTab === 'orgs'" class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>CODE</th>
              <th>名称</th>
              <th>维度</th>
              <th>状态</th>
              <th>版本</th>
              <th>上级组织</th>
              <th>最近接收</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in orgs" :key="row.code" class="data-row">
              <td><code class="cell-code" :title="row.code">{{ row.code }}</code></td>
              <td><div class="cell-name" :title="row.name">{{ row.name }}</div></td>
              <td><div class="cell-sub" :title="row.orgDimensions">{{ row.orgDimensions || '—' }}</div></td>
              <td>
                <span class="status-badge" :class="isInactiveOrg(row.sysStatus) ? 'badge-off' : 'badge-on'">{{ row.sysStatus }}</span>
              </td>
              <td><code class="cell-code">{{ row.versionNumber ?? '—' }}</code></td>
              <td><div class="cell-sub" :title="row.managementUnit">{{ row.managementUnit || '—' }}</div></td>
              <td><div class="cell-sub">{{ formatTime(row.receivedAt) }}</div></td>
            </tr>
            <tr v-if="orgs.length === 0 && !loading">
              <td :colspan="7" class="empty-row">
                <div class="empty-state">暂无组织数据 — 先通过 MDM 推送接口接收组织</div>
              </td>
            </tr>
          </tbody>
        </table>
        <el-pagination
          v-if="orgTotal > 0"
          class="pagination"
          layout="prev, pager, next, total"
          :total="orgTotal"
          :page-size="pageSize"
          :current-page="orgPage"
          @current-change="(p: number) => { orgPage = p; loadOrgs() }"
        />
      </div>

      <!-- 人员表格 -->
      <div v-if="activeTab === 'persons'" class="table-wrap">
        <table class="data-table">
          <thead>
            <tr>
              <th>CODE</th>
              <th>用户名</th>
              <th>姓名</th>
              <th>公司</th>
              <th>部门</th>
              <th>状态</th>
              <th>删除标志</th>
              <th>邮箱</th>
              <th>版本</th>
              <th>最近接收</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in persons" :key="row.code" class="data-row">
              <td><code class="cell-code" :title="row.code">{{ row.code }}</code></td>
              <td><code class="cell-code">{{ row.username }}</code></td>
              <td><div class="cell-name" :title="row.name">{{ row.name }}</div></td>
              <td><div class="cell-sub" :title="row.company">{{ row.company || '—' }}</div></td>
              <td><div class="cell-sub" :title="row.department">{{ row.department || '—' }}</div></td>
              <td><div class="cell-sub" :title="row.empStatus">{{ row.empStatus || '—' }}</div></td>
              <td>
                <span class="status-badge" :class="isDeletedPerson(row.sysDelete) ? 'badge-off' : 'badge-on'">{{ row.sysDelete }}</span>
              </td>
              <td><div class="cell-sub" :title="row.email">{{ row.email || '—' }}</div></td>
              <td><code class="cell-code">{{ row.versionNumber ?? '—' }}</code></td>
              <td><div class="cell-sub">{{ formatTime(row.receivedAt) }}</div></td>
            </tr>
            <tr v-if="persons.length === 0 && !loading">
              <td :colspan="10" class="empty-row">
                <div class="empty-state">暂无人员数据 — 先通过 MDM 推送接口接收人员</div>
              </td>
            </tr>
          </tbody>
        </table>
        <el-pagination
          v-if="personTotal > 0"
          class="pagination"
          layout="prev, pager, next, total"
          :total="personTotal"
          :page-size="pageSize"
          :current-page="personPage"
          @current-change="(p: number) => { personPage = p; loadPersons() }"
        />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import dayjs from 'dayjs'
import { http } from '@/api'

interface MdmRow {
  code: string
  name?: string
  username?: string
  company?: string
  department?: string
  orgDimensions?: string
  managementUnit?: string
  sysStatus?: string
  empStatus?: string
  sysDelete?: string
  email?: string
  versionNumber?: number | string
  receivedAt?: string
}

interface MdmStats {
  organizations: number
  organizationsActive: number
  persons: number
  personsActive: number
  lastSyncAt: string | null
}

const loading = ref(false)
const loadError = ref('')
const keyword = ref('')
const activeTab = ref<'orgs' | 'persons'>('orgs')

const inactiveOrgStatuses = new Set(['qyzt-ty', '停用', '0', 'zt', '2', 'disabled', 'inactive'])
const deletedPersonFlags = new Set(['00901', '是', '1', 'y', 'true', 'deleted', 'yes'])
const isInactiveOrg = (value?: string) => inactiveOrgStatuses.has((value || '').trim().toLocaleLowerCase())
const isDeletedPerson = (value?: string) => deletedPersonFlags.has((value || '').trim().toLocaleLowerCase())
const pageSize = 20
const orgPage = ref(1)
const personPage = ref(1)
const orgTotal = ref(0)
const personTotal = ref(0)
const orgs = ref<MdmRow[]>([])
const persons = ref<MdmRow[]>([])
const stats = ref<MdmStats>({ organizations: 0, organizationsActive: 0, persons: 0, personsActive: 0, lastSyncAt: null })

function formatTime(value?: string | null): string {
  if (!value) return '—'
  return dayjs(value).format('YYYY-MM-DD HH:mm:ss')
}

async function loadStats() {
  try {
    const res: any = await http.get('/mdm/stats')
    stats.value = (res?.data || res) as MdmStats
  } catch (error: any) {
    loadError.value = error?.message || '主数据统计加载失败，请确认 MDM 接入已启用'
  }
}

async function loadOrgs() {
  loading.value = true
  try {
    const res: any = await http.get('/mdm/organizations', {
      params: { keyword: keyword.value, offset: (orgPage.value - 1) * pageSize, limit: pageSize },
    })
    const page = (res?.data || res) as { total: number; items: MdmRow[] }
    orgs.value = page.items || []
    orgTotal.value = page.total
  } catch (error: any) {
    orgs.value = []
    loadError.value = error?.message || '组织主数据加载失败'
  } finally {
    loading.value = false
  }
}

async function loadPersons() {
  loading.value = true
  try {
    const res: any = await http.get('/mdm/persons', {
      params: { keyword: keyword.value, offset: (personPage.value - 1) * pageSize, limit: pageSize },
    })
    const page = (res?.data || res) as { total: number; items: MdmRow[] }
    persons.value = page.items || []
    personTotal.value = page.total
  } catch (error: any) {
    persons.value = []
    loadError.value = error?.message || '人员主数据加载失败'
  } finally {
    loading.value = false
  }
}

async function refreshAll() {
  loadError.value = ''
  await Promise.all([loadStats(), activeTab.value === 'orgs' ? loadOrgs() : loadPersons()])
}

function onSearch() {
  orgPage.value = 1
  personPage.value = 1
  refreshAll()
}

function switchTab(tab: 'orgs' | 'persons') {
  activeTab.value = tab
  refreshAll()
}

onMounted(refreshAll)
</script>

<style scoped>
.page-container { padding: 20px 24px; }
.load-error { color: #a33939; padding: 10px 0; }
.page-shell { max-width: 1280px; }
.page-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; margin-bottom: 16px; }
.page-kicker { font-size: 12px; letter-spacing: 0.08em; color: #9c6fd1; text-transform: uppercase; margin-bottom: 4px; font-weight: 600; }
.page-title { font-size: 22px; font-weight: 700; margin: 0 0 6px; color: #4a2f63; }
.page-desc { font-size: 13px; color: #8a7f95; margin: 0; }
.inline-code { background: #f3ecfa; padding: 1px 5px; border-radius: 4px; font-size: 12px; color: #6b3fa0; }
.btn-primary { display: inline-flex; align-items: center; gap: 6px; background: #7c4dbb; color: #fff; border: none; border-radius: 8px; padding: 8px 16px; font-size: 13px; cursor: pointer; transition: background 0.15s; }
.btn-primary:hover { background: #6b3fa0; }
.btn-primary:disabled { opacity: 0.6; cursor: not-allowed; }
.btn-secondary { background: #fff; color: #5a4a6e; border: 1px solid #e0d3ee; border-radius: 8px; padding: 7px 14px; font-size: 13px; cursor: pointer; }
.btn-secondary:hover { border-color: #b89ddc; color: #6b3fa0; }
.spinner { width: 14px; height: 14px; border: 2px solid rgba(255,255,255,0.4); border-top-color: #fff; border-radius: 50%; animation: spin 0.7s linear infinite; display: inline-block; }
@keyframes spin { to { transform: rotate(360deg); } }

.stat-grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; margin-bottom: 16px; }
.stat-card { background: linear-gradient(135deg, #faf5ff 0%, #f2e9fb 100%); border: 1px solid #e6d9f0; border-radius: 12px; padding: 14px 16px; }
.stat-label { font-size: 12px; color: #8a7f95; margin-bottom: 6px; }
.stat-value { font-size: 26px; font-weight: 700; color: #6b3fa0; line-height: 1.1; }
.stat-value-sm { font-size: 17px; font-weight: 600; padding-top: 6px; }
.stat-sub { font-size: 12px; color: #a094ac; margin-top: 6px; }

.toolbar { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; flex-wrap: wrap; }
.search-wrap { display: flex; gap: 8px; align-items: center; }
.search-input { width: 280px; }
.form-input { border: 1px solid #e0d3ee; border-radius: 8px; padding: 7px 12px; font-size: 13px; outline: none; }
.form-input:focus { border-color: #b89ddc; box-shadow: 0 0 0 2px rgba(124, 77, 187, 0.12); }
.tab-switch { display: flex; gap: 6px; }
.tab-btn { background: #fff; border: 1px solid #e0d3ee; border-radius: 8px; padding: 7px 14px; font-size: 13px; color: #5a4a6e; cursor: pointer; }
.tab-btn.active { background: #7c4dbb; border-color: #7c4dbb; color: #fff; font-weight: 600; }

.table-wrap { background: #fff; border: 1px solid #ece4f5; border-radius: 12px; overflow: hidden; }
.data-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.data-table th { background: #faf6fd; color: #6f5f83; text-align: left; padding: 10px 12px; font-weight: 600; font-size: 12px; white-space: nowrap; }
.data-table td { padding: 10px 12px; border-top: 1px solid #f1eaf8; vertical-align: middle; }
.data-row:hover { background: #faf7fd; }
.cell-code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; color: #6b3fa0; }
.cell-name { max-width: 240px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-weight: 500; color: #2b2333; }
.cell-sub { max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: #8a7f95; }
.status-badge { display: inline-block; padding: 2px 8px; border-radius: 999px; font-size: 12px; }
.badge-on { background: #eaf6ec; color: #389e0d; }
.badge-off { background: #f4f1f6; color: #a094ac; }
.empty-row td { text-align: center; padding: 32px 12px; color: #a094ac; }
.pagination { padding: 12px 16px; display: flex; justify-content: flex-end; border-top: 1px solid #f1eaf8; }
:deep(.el-pagination) { --el-pagination-text-color: #5a4a6e; --el-pagination-hover-color: #7c4dbb; --el-color-primary: #7c4dbb; font-size: 13px; }
@media (max-width: 720px) {
  .stat-grid { grid-template-columns: 1fr 1fr; }
  .page-header { flex-direction: column; }
  .search-input { width: 100%; }
  .toolbar { flex-direction: column; align-items: stretch; }
  .tab-switch { justify-content: center; }
}
</style>
