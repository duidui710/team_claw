<template>
  <div class="settings-section">
    <div class="workspace-tabs">
      <button
        class="workspace-tab"
        :class="{ active: activeTab === 'overview' }"
        @click="activeTab = 'overview'"
      >
        {{ t('security.workspaces.tabs.overview') }}
      </button>
      <button
        class="workspace-tab"
        :class="{ active: activeTab === 'memory' }"
        @click="activeTab = 'memory'"
      >
        {{ t('security.workspaces.tabs.sharedMemory') }}
      </button>
    </div>

    <template v-if="activeTab === 'overview'">
    <div class="section-header">
      <div>
        <h2 class="section-title">{{ t('security.workspaces.title') }}</h2>
        <p class="section-desc">{{ t('security.workspaces.desc') }}</p>
      </div>
      <button class="btn-primary" @click="openCreateDialog">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
        </svg>
        {{ t('security.workspaces.newWorkspace') }}
      </button>
    </div>

    <!-- Workspaces Table -->
    <div class="rules-table-wrapper">
      <div v-if="loading" class="empty-state">{{ t('security.workspaces.loading') }}</div>
      <div v-else-if="visibleWorkspaces.length === 0" class="empty-state">{{ t('security.workspaces.noWorkspaces') }}</div>
      <table v-else class="rules-table">
        <thead>
          <tr>
            <th>{{ t('security.workspaces.columns.name') }}</th>
            <th>{{ t('security.workspaces.columns.description') }}</th>
            <th v-if="hasEditableWorkspace">{{ t('security.workspaces.columns.basePath') }}</th>
            <th>{{ t('security.workspaces.columns.created') }}</th>
            <th v-if="hasEditableWorkspace" style="width: 120px;">{{ t('security.workspaces.columns.actions') }}</th>
          </tr>
        </thead>
        <tbody>
          <template v-for="ws in visibleWorkspaces" :key="ws.id">
          <tr :class="{ 'current-ws': ws.id === currentWorkspaceId }">
            <td>
              <div class="ws-name-cell">
                <span class="ws-name">{{ ws.name }}</span>
                <span v-if="ws.id === currentWorkspaceId" class="ws-badge">{{ t('security.workspaces.current') }}</span>
              </div>
            </td>
            <td class="desc-cell">{{ ws.description || '-' }}</td>
            <td v-if="hasEditableWorkspace" class="slug-cell">{{ canEditWorkspace(ws) ? (ws.basePath || '-') : '-' }}</td>
            <td class="date-cell">{{ formatDate(ws.createTime) }}</td>
            <td v-if="hasEditableWorkspace">
              <div class="action-btns">
                <button v-if="canEditWorkspace(ws)" class="action-btn member-manage-btn" @click="toggleMemberPanel(ws)" title="成员管理">
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/><path d="M23 21v-2a4 4 0 0 0-3-3.87"/></svg>
                </button>
                <button v-if="canEditWorkspace(ws)" class="action-btn" @click="openEditDialog(ws)" :title="t('security.workspaces.actions.edit')">
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"/>
                    <path d="M18.5 2.5a2.121 2.121 0 0 1 3 3L12 15l-4 1 1-4 9.5-9.5z"/>
                  </svg>
                </button>
                <button
                  v-if="canDeleteWorkspace(ws) && ws.slug !== 'default'"
                  class="action-btn danger"
                  @click="confirmDelete(ws)"
                  :title="t('security.workspaces.actions.delete')"
                >
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <polyline points="3 6 5 6 21 6"/><path d="M19 6l-2 14H7L5 6"/>
                    <path d="M10 11v6"/><path d="M14 11v6"/>
                    <path d="M9 6V4h6v2"/>
                  </svg>
                </button>
              </div>
            </td>
          </tr>
          <tr v-if="expandedMembersWorkspaceId === String(ws.id)" class="member-panel-row">
            <td :colspan="hasEditableWorkspace ? 5 : 4">
              <div class="member-panel">
                <div class="member-panel-header">
                  <div><strong>{{ ws.name }} · 成员管理</strong><span>邀请已有平台账号加入此工作区</span></div>
                  <button class="btn-primary btn-sm" :disabled="!canManageExpandedMembers" @click="openMemberDialog">添加成员</button>
                </div>
                <div v-if="membersLoading" class="empty-state">正在加载成员…</div>
                <div v-else-if="members.length === 0" class="empty-state">该工作区暂无成员</div>
                <table v-else class="member-table">
                  <thead><tr><th>用户</th><th>工作区角色</th><th>加入时间</th><th style="width: 60px">操作</th></tr></thead>
                  <tbody>
                    <tr v-for="member in members" :key="member.id">
                      <td><div class="member-info"><div class="member-avatar">{{ (member.username || String(member.userId)).charAt(0).toUpperCase() }}</div><div><div class="member-name">{{ member.nickname || member.username || `用户 #${member.userId}` }}</div><div v-if="member.username && member.nickname" class="member-username">@{{ member.username }}</div></div></div></td>
                      <td><select v-if="!isCurrentUser(member)" :value="member.role" class="config-select" :disabled="member.role === 'owner'" @change="updateMemberRole(member, ($event.target as HTMLSelectElement).value)"><option value="owner" disabled>所有者</option><option value="admin">管理员</option><option value="member">成员</option><option value="viewer">访客</option></select><span v-else>{{ memberRoleLabel(member.role) }}（我）</span></td>
                      <td class="date-cell">{{ formatDate(member.createTime) }}</td>
                      <td><button v-if="member.role !== 'owner' && !isCurrentUser(member)" class="action-btn danger" title="移除成员" @click="removeMember(member)"><svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polyline points="3 6 5 6 21 6"/><path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6"/></svg></button></td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </td>
          </tr>
          </template>
        </tbody>
      </table>
    </div>

    <!-- Create / Edit Dialog -->
    <Teleport to="body">
      <div v-if="showDialog" class="modal-overlay">
        <div class="modal">
          <div class="modal-header">
            <h3>{{ editingWs ? t('security.workspaces.editDialog.title') : t('security.workspaces.createDialog.title') }}</h3>
            <button class="modal-close" @click="showDialog = false">&times;</button>
          </div>
          <div class="modal-body">
            <div class="form-grid" style="grid-template-columns: 1fr;">
              <div class="form-group">
                <label>{{ t('security.workspaces.createDialog.name') }} <span class="required">*</span></label>
                <input v-model="form.name" class="form-input" :placeholder="t('security.workspaces.createDialog.namePlaceholder')" />
              </div>
              <div class="form-group">
                <label>{{ t('security.workspaces.createDialog.description') }}</label>
                <input v-model="form.description" class="form-input" :placeholder="t('security.workspaces.createDialog.descriptionPlaceholder')" />
              </div>
              <div class="form-group" v-if="false">
                <label>{{ t('security.workspaces.createDialog.basePath') }}</label>
                <input v-model="form.basePath" class="form-input mono" :placeholder="t('security.workspaces.createDialog.basePathPlaceholder')" />
                <span class="form-hint">{{ t('security.workspaces.createDialog.basePathHint') }}</span>
              </div>
            </div>
          </div>
          <div class="modal-footer">
            <button class="btn-secondary" @click="showDialog = false">{{ t('security.workspaces.actions.cancel') }}</button>
            <button class="btn-primary" @click="saveWorkspace" :disabled="!form.name">
              {{ editingWs ? t('security.workspaces.actions.save') : t('security.workspaces.actions.create') }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <!-- Delete Confirmation -->
    <Teleport to="body">
      <div v-if="showDeleteConfirm" class="modal-overlay">
        <div class="modal">
          <div class="modal-header">
            <h3>{{ t('security.workspaces.deleteDialog.title') }}</h3>
            <button class="modal-close" @click="showDeleteConfirm = false">&times;</button>
          </div>
          <div class="modal-body">
            <p class="delete-warning">
              {{ t('security.workspaces.deleteDialog.confirm', { name: deletingWs?.name }) }}
            </p>
          </div>
          <div class="modal-footer">
            <button class="btn-secondary" @click="showDeleteConfirm = false">{{ t('security.workspaces.actions.cancel') }}</button>
            <button class="btn-primary btn-danger-fill" @click="deleteWorkspace">{{ t('security.workspaces.actions.delete') }}</button>
          </div>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="showMemberDialog" class="modal-overlay">
        <div class="modal">
          <div class="modal-header"><h3>添加工作区成员</h3><button class="modal-close" @click="showMemberDialog = false">&times;</button></div>
          <div class="modal-body"><div class="form-grid" style="grid-template-columns: 1fr;">
            <div class="form-group"><label>已有用户名 <span class="required">*</span></label><input v-model.trim="memberForm.username" class="form-input" placeholder="输入已创建的平台用户名" /><span class="form-hint">如需创建账号，请由超级管理员前往“用户管理”。</span></div>
            <div class="form-group"><label>工作区角色</label><select v-model="memberForm.role" class="form-input"><option value="admin">管理员</option><option value="member">成员</option><option value="viewer">访客</option></select></div>
          </div></div>
          <div class="modal-footer"><button class="btn-secondary" @click="showMemberDialog = false">取消</button><button class="btn-primary" :disabled="!memberForm.username" @click="addMember">添加成员</button></div>
        </div>
      </div>
    </Teleport>
    </template>

    <WorkspaceSharedMemoryBrowser
      v-else-if="selectedAgentId && currentWorkspaceId"
      :agent-id="selectedAgentId"
      :workspace-id="currentWorkspaceId"
      :workspace-name="currentWorkspaceName"
      :editable="canEditSharedMemory"
    />
    <div v-else class="empty-state">{{ t('memory.shared.noAssistant') }}</div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { mcToast } from '@/composables/useMcToast'
import { workspaceTeamApi } from '@/api/index'
import { useWorkspaceStore, type Workspace } from '@/stores/useWorkspaceStore'
import { useAgentStore } from '@/stores/useAgentStore'
import WorkspaceSharedMemoryBrowser from '@/views/Memory/components/WorkspaceSharedMemoryBrowser.vue'

const { t } = useI18n()
const wsStore = useWorkspaceStore()
const agentStore = useAgentStore()
const currentWorkspaceId = computed(() => wsStore.currentWorkspaceId)
const currentWorkspaceName = computed(() => wsStore.currentWorkspace?.name || '-')
const canEditSharedMemory = computed(() => wsStore.isAtLeast('member'))
const visibleWorkspaces = computed(() => workspaces.value)
const hasEditableWorkspace = computed(() => workspaces.value.some(canEditWorkspace))
const activeTab = ref<'overview' | 'memory'>('overview')
const expandedMembersWorkspaceId = ref('')
const selectedAgentId = ref<string | number>('')

const workspaces = ref<Workspace[]>([])
const loading = ref(false)
const showDialog = ref(false)
const showDeleteConfirm = ref(false)
const editingWs = ref<Workspace | null>(null)
const deletingWs = ref<Workspace | null>(null)
const members = ref<WorkspaceMember[]>([])
const membersLoading = ref(false)
const showMemberDialog = ref(false)
const memberForm = ref({ username: '', role: 'member' })
const currentUserId = computed(() => localStorage.getItem('userId'))

interface WorkspaceMember {
  id: string | number
  userId: string | number
  username?: string
  nickname?: string
  role: string
  createTime?: string
}

const canManageExpandedMembers = computed(() => {
  const workspace = workspaces.value.find(item => String(item.id) === expandedMembersWorkspaceId.value)
  return Boolean(workspace?.isGlobalAdmin) || workspace?.memberRole === 'owner' || workspace?.memberRole === 'admin'
})


const form = ref({
  name: '',
  description: '',
  basePath: '',
})

function canEditWorkspace(workspace: Workspace) {
  return Boolean(workspace.isGlobalAdmin)
    || workspace.memberRole === 'owner'
    || workspace.memberRole === 'admin'
}

function canDeleteWorkspace(workspace: Workspace) {
  return Boolean(workspace.isGlobalAdmin) || workspace.memberRole === 'owner'
}

onMounted(async () => {
  await Promise.all([fetchWorkspaces(), agentStore.fetchAgents()])
  selectedAgentId.value = agentStore.agents[0]?.id || ''
})

async function fetchWorkspaces() {
  loading.value = true
  try {
    const res: any = await workspaceTeamApi.list()
    workspaces.value = res.data || []
  } catch (e: any) {
    mcToast.error(e.message || 'Failed to fetch workspaces')
  } finally {
    loading.value = false
  }
}

async function fetchMembers() {
  if (!expandedMembersWorkspaceId.value) {
    members.value = []
    return
  }
  membersLoading.value = true
  try {
    const response: any = await workspaceTeamApi.listMembers(expandedMembersWorkspaceId.value)
    members.value = response.data || []
  } catch (error: any) {
    mcToast.error(error?.msg || error?.message || '成员列表加载失败')
  } finally {
    membersLoading.value = false
  }
}

async function toggleMemberPanel(workspace: Workspace) {
  const id = String(workspace.id)
  if (expandedMembersWorkspaceId.value === id) {
    expandedMembersWorkspaceId.value = ''
    members.value = []
    return
  }
  expandedMembersWorkspaceId.value = id
  await fetchMembers()
}

function openMemberDialog() {
  if (!canManageExpandedMembers.value) return
  showMemberDialog.value = true
}

async function addMember() {
  if (!canManageExpandedMembers.value || !expandedMembersWorkspaceId.value || !memberForm.value.username) return
  try {
    await workspaceTeamApi.addMember(expandedMembersWorkspaceId.value, memberForm.value)
    mcToast.success('成员已加入工作区')
    showMemberDialog.value = false
    memberForm.value = { username: '', role: 'member' }
    await fetchMembers()
  } catch (error: any) {
    mcToast.error(error?.msg || error?.message || '添加成员失败')
  }
}

async function updateMemberRole(member: WorkspaceMember, role: string) {
  if (!expandedMembersWorkspaceId.value) return
  try {
    await workspaceTeamApi.updateMemberRole(expandedMembersWorkspaceId.value, member.userId, role)
    member.role = role
    mcToast.success('成员角色已更新')
  } catch (error: any) {
    mcToast.error(error?.msg || error?.message || '更新成员角色失败')
  }
}

async function removeMember(member: WorkspaceMember) {
  if (!expandedMembersWorkspaceId.value || !window.confirm(`确定要将 ${member.nickname || member.username || '该用户'} 移出工作区吗？`)) return
  try {
    await workspaceTeamApi.removeMember(expandedMembersWorkspaceId.value, member.userId)
    mcToast.success('成员已移除')
    await fetchMembers()
  } catch (error: any) {
    mcToast.error(error?.msg || error?.message || '移除成员失败')
  }
}

function memberRoleLabel(role: string) {
  return ({ owner: '所有者', admin: '管理员', member: '成员', viewer: '访客' } as Record<string, string>)[role] || role
}

function isCurrentUser(member: WorkspaceMember) {
  return String(member.userId) === currentUserId.value
}


function openCreateDialog() {
  editingWs.value = null
  form.value = { name: '', description: '', basePath: '' }
  showDialog.value = true
}

function openEditDialog(ws: Workspace) {
  editingWs.value = ws
  form.value = {
    name: ws.name,
    description: ws.description || '',
    basePath: ws.basePath || '',
  }
  showDialog.value = true
}

async function saveWorkspace() {
  try {
    let createdId: string | undefined
    if (editingWs.value) {
      await workspaceTeamApi.update(editingWs.value.id, {
        name: form.value.name,
        description: form.value.description,
        basePath: form.value.basePath || null,
      })
    } else {
      const res: any = await workspaceTeamApi.create({
        name: form.value.name,
        description: form.value.description,
        basePath: form.value.basePath || null,
      })
      createdId = res?.data?.id != null ? String(res.data.id) : undefined
    }
    showDialog.value = false
    mcToast.success(t('security.workspaces.messages.saveSuccess'))
    await fetchWorkspaces()
    await wsStore.fetchWorkspaces()
    if (createdId) await wsStore.switchWorkspace(createdId)
  } catch (e: any) {
    mcToast.error(t('security.workspaces.messages.saveFailed'))
  }
}

function confirmDelete(ws: Workspace) {
  deletingWs.value = ws
  showDeleteConfirm.value = true
}

async function deleteWorkspace() {
  if (!deletingWs.value) return
  try {
    await workspaceTeamApi.delete(deletingWs.value.id)
    showDeleteConfirm.value = false
    deletingWs.value = null
    mcToast.success(t('security.workspaces.messages.deleteSuccess'))
    await fetchWorkspaces()
    wsStore.fetchWorkspaces()
  } catch (e: any) {
    mcToast.error(t('security.workspaces.messages.deleteFailed'))
  }
}

function formatDate(dateStr?: string) {
  if (!dateStr) return '-'
  return new Date(dateStr).toLocaleDateString()
}
</script>

<style>
@import '../shared.css';
</style>

<style scoped>
.workspace-tabs {
  display: flex;
  gap: 2px;
  width: fit-content;
  margin-bottom: 20px;
  padding: 3px;
  border-radius: 10px;
  background: var(--mc-bg-sunken);
}

.workspace-tab {
  padding: 7px 15px;
  border: 0;
  border-radius: 8px;
  background: transparent;
  color: var(--mc-text-tertiary);
  font-size: 13px;
  cursor: pointer;
}

.workspace-tab.active {
  background: var(--mc-bg-elevated);
  color: var(--mc-text-primary);
  font-weight: 600;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.06);
}

.current-ws {
  background: rgba(217, 119, 87, 0.06);
}

.ws-name-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ws-name { font-weight: 500; }

.ws-badge {
  font-size: 11px;
  padding: 2px 8px;
  background: var(--mc-primary, #D97757);
  color: #fff;
  border-radius: 10px;
  font-weight: 500;
}

.slug-cell {
  font-family: 'SF Mono', 'Fira Code', monospace;
  font-size: 12px;
  color: var(--mc-text-secondary);
}

.desc-cell {
  color: var(--mc-text-secondary);
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.date-cell {
  color: var(--mc-text-tertiary);
  font-size: 13px;
}

.required { color: var(--mc-danger, #ef4444); }

.form-hint {
  font-size: 12px;
  color: var(--mc-text-tertiary);
  margin-top: 4px;
}

.delete-warning {
  font-size: 14px;
  color: var(--mc-text-primary);
  line-height: 1.6;
}

.btn-primary {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.btn-danger-fill {
  background: var(--mc-danger, #ef4444) !important;
}
.btn-danger-fill:hover { opacity: 0.9; }

.member-info { display: flex; align-items: center; gap: 10px; }
.member-avatar { width: 32px; height: 32px; display: grid; place-items: center; border-radius: 50%; background: rgba(217, 119, 87, .12); color: var(--mc-primary); font-weight: 600; }
.member-name { color: var(--mc-text-primary); font-weight: 500; }
.member-username { color: var(--mc-text-tertiary); font-size: 12px; }
.member-manage-btn { color: var(--mc-primary); }
.member-panel-row > td { padding: 0 !important; background: var(--mc-bg-sunken); }
.member-panel { padding: 14px 18px 18px; border-top: 1px solid var(--mc-border-light); }
.member-panel-header { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin-bottom: 12px; }
.member-panel-header strong { display: block; font-size: 13px; color: var(--mc-text-primary); }
.member-panel-header span { display: block; margin-top: 3px; color: var(--mc-text-tertiary); font-size: 12px; }
.member-table { width: 100%; border-collapse: collapse; background: var(--mc-bg-elevated); border: 1px solid var(--mc-border-light); border-radius: 8px; overflow: hidden; font-size: 13px; }
.member-table th, .member-table td { padding: 9px 12px; text-align: left; border-bottom: 1px solid var(--mc-border-light); }
.member-table th { color: var(--mc-text-tertiary); font-size: 11px; background: var(--mc-bg-sunken); }
.member-table tr:last-child td { border-bottom: 0; }
</style>
