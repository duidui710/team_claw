<template>
  <div class="settings-section">
    <div class="section-header">
      <div>
        <h2 class="section-title">{{ t('security.members.title') }}</h2>
        <p class="section-desc">{{ t('security.members.desc') }}</p>
      </div>
      <div class="header-actions">
        <label class="workspace-picker">
          <span>{{ t('security.members.workspacePicker') }}</span>
          <select
            class="config-select workspace-select"
            :value="store.currentWorkspaceId || ''"
            :disabled="store.loading || switchingWorkspace"
            @change="changeWorkspace(($event.target as HTMLSelectElement).value)"
          >
            <option v-for="workspace in store.workspaces" :key="workspace.id" :value="workspace.id">
              {{ workspace.name }}
            </option>
          </select>
        </label>
        <button v-if="canManageMembers" class="btn-primary" @click="showAddDialog = true">
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
          </svg>
          {{ t('security.members.addMember') }}
        </button>
      </div>
    </div>

    <div class="workspace-members-heading">
      <div>
        <h3>{{ t('security.members.workspaceMembers.title') }}</h3>
        <p>{{ t('security.members.workspaceMembers.desc', { name: currentWorkspaceName }) }}</p>
      </div>
    </div>

    <!-- Members Table -->
    <div class="rules-table-wrapper">
      <div v-if="loading" class="empty-state">{{ t('security.members.loading') }}</div>
      <div v-else-if="members.length === 0" class="empty-state">{{ t('security.members.noMembers') }}</div>
      <table v-else class="rules-table">
        <thead>
          <tr>
            <th>{{ t('security.members.columns.user') }}</th>
            <th>{{ t('security.members.columns.role') }}</th>
            <th>{{ t('security.members.columns.joined') }}</th>
            <th v-if="canManageMembers" style="width: 80px;">{{ t('security.members.columns.actions') }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="member in members" :key="member.id">
            <td>
              <div class="member-info">
                <div class="member-avatar">{{ (member.username || member.userId + '').charAt(0).toUpperCase() }}</div>
                <div class="member-detail">
                  <span class="member-name">{{ member.nickname || member.username || ('User #' + member.userId) }}</span>
                  <span v-if="member.username && member.nickname" class="member-username">@{{ member.username }}</span>
                </div>
              </div>
            </td>
            <td>
              <select
                v-if="canManageMembers"
                :value="member.role"
                @change="updateRole(member, ($event.target as HTMLSelectElement).value)"
                :disabled="member.role === 'owner'"
                class="config-select"
              >
                <option value="owner" disabled>{{ t('security.members.roles.owner') }}</option>
                <option value="admin">{{ t('security.members.roles.admin') }}</option>
                <option value="member">{{ t('security.members.roles.member') }}</option>
                <option value="viewer">{{ t('security.members.roles.viewer') }}</option>
              </select>
              <span v-else>{{ t(`security.members.roles.${member.role}`) }}</span>
            </td>
            <td class="date-cell">{{ formatDate(member.createTime) }}</td>
            <td v-if="canManageMembers">
              <div class="action-btns">
                <button
                  v-if="member.role !== 'owner'"
                  class="action-btn danger"
                  @click="removeMember(member)"
                  :title="t('security.members.actions.remove')"
                >
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <polyline points="3 6 5 6 21 6"/>
                    <path d="M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6"/>
                    <path d="M10 11v6"/><path d="M14 11v6"/>
                  </svg>
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <!-- Add Member Dialog -->
    <Teleport to="body">
      <div v-if="showAddDialog" class="modal-overlay">
        <div class="modal">
          <div class="modal-header">
            <h3>{{ t('security.members.addDialog.title') }}</h3>
            <button class="modal-close" @click="showAddDialog = false">&times;</button>
          </div>
          <div class="modal-body">
            <div class="form-grid" style="grid-template-columns: 1fr;">
              <div class="form-group">
                <label>{{ t('security.members.addDialog.username') }} <span class="required">*</span></label>
                <input v-model.trim="newMemberForm.username" type="text" class="form-input" :placeholder="t('security.members.addDialog.usernamePlaceholder')" />
                <span class="form-hint">{{ t('security.members.addDialog.usernameHint') }}</span>
              </div>
              <div class="form-group">
                <label>{{ t('security.members.addDialog.role') }}</label>
                <select v-model="newMemberForm.role" class="form-input">
                  <option value="admin">{{ t('security.members.roles.admin') }}</option>
                  <option value="member">{{ t('security.members.roles.member') }}</option>
                  <option value="viewer">{{ t('security.members.roles.viewer') }}</option>
                </select>
                <span class="form-hint">{{ t('security.members.addDialog.workspaceRoleHint', { name: currentWorkspaceName }) }}</span>
              </div>
            </div>
          </div>
          <div class="modal-footer">
            <button class="btn-secondary" @click="showAddDialog = false">{{ t('security.members.actions.cancel') }}</button>
            <button
              class="btn-primary"
              @click="addMember"
              :disabled="!newMemberForm.username"
            >
              {{ t('security.members.actions.confirm') }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { mcToast } from '@/composables/useMcToast'
import { workspaceTeamApi } from '@/api/index'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'

const { t } = useI18n()

interface Member {
  id: number
  workspaceId: number
  userId: number
  username?: string
  nickname?: string
  role: string
  createTime: string
}

const store = useWorkspaceStore()
const members = ref<Member[]>([])
const loading = ref(false)
const switchingWorkspace = ref(false)
const showAddDialog = ref(false)

const defaultForm = () => ({ username: '', role: 'member' })
const newMemberForm = reactive(defaultForm())
const canManageMembers = computed(() => store.isAtLeast('admin'))
const currentWorkspaceName = computed(
  () => store.currentWorkspace?.name || t('security.members.workspaceMembers.unknown'),
)

onMounted(async () => {
  if (store.workspaces.length === 0) {
    await store.fetchWorkspaces()
  }
  await fetchMembers()
})

async function fetchMembers() {
  const wsId = store.currentWorkspaceId
  if (!wsId) return
  loading.value = true
  try {
    const res: any = await workspaceTeamApi.listMembers(wsId)
    members.value = res.data || []
  } catch (e: any) {
    mcToast.error(e.message)
  } finally {
    loading.value = false
  }
}

async function changeWorkspace(workspaceId: string) {
  if (!workspaceId || workspaceId === store.currentWorkspaceId) return
  switchingWorkspace.value = true
  try {
    await store.switchWorkspace(workspaceId)
    await fetchMembers()
  } catch (e: any) {
    mcToast.error(e?.message || t('security.members.messages.workspaceSwitchFailed'))
  } finally {
    switchingWorkspace.value = false
  }
}

async function addMember() {
  if (!newMemberForm.username) return
  try {
    const wsId = store.currentWorkspaceId
    if (!wsId) return
    await workspaceTeamApi.addMember(wsId, {
      username: newMemberForm.username,
      role: newMemberForm.role,
    })
    mcToast.success(t('security.members.messages.addSuccess'))
    showAddDialog.value = false
    Object.assign(newMemberForm, defaultForm())
    fetchMembers()
  } catch (e: any) {
    mcToast.error(e?.msg || e?.message || t('security.members.messages.addFailed'))
  }
}

async function updateRole(member: Member, role: string) {
  const wsId = store.currentWorkspaceId
  if (!wsId) return
  try {
    await workspaceTeamApi.updateMemberRole(wsId, member.userId, role)
    member.role = role
    mcToast.success(t('security.members.messages.updateSuccess'))
  } catch {
    mcToast.error(t('security.members.messages.updateFailed'))
  }
}

async function removeMember(member: Member) {
  const wsId = store.currentWorkspaceId
  if (!wsId) return
  if (!confirm(t('security.members.messages.removeConfirm'))) return
  try {
    await workspaceTeamApi.removeMember(wsId, member.userId)
    mcToast.success(t('security.members.messages.removeSuccess'))
    fetchMembers()
  } catch {
    mcToast.error(t('security.members.messages.removeFailed'))
  }
}

function formatDate(dateStr: string) {
  if (!dateStr) return '-'
  return new Date(dateStr).toLocaleDateString()
}
</script>

<style>
@import '../shared.css';
</style>

<style scoped>
.member-info {
  display: flex;
  align-items: center;
  gap: 10px;
}

.member-avatar {
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: rgba(217, 119, 87, 0.12);
  color: var(--mc-primary, #D97757);
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 600;
  font-size: 14px;
  flex-shrink: 0;
}

.member-detail {
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.member-name {
  font-weight: 500;
  color: var(--mc-text-primary);
  font-size: 14px;
}

.member-username {
  font-size: 12px;
  color: var(--mc-text-tertiary);
}

.date-cell {
  color: var(--mc-text-tertiary);
  font-size: 13px;
}

.btn-primary {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.header-actions {
  display: flex;
  align-items: flex-end;
  gap: 12px;
  flex-wrap: wrap;
}

.workspace-picker {
  display: flex;
  flex-direction: column;
  gap: 5px;
  color: var(--mc-text-secondary);
  font-size: 12px;
}

.workspace-select {
  width: 220px;
  min-height: 36px;
}

.workspace-members-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
}

.workspace-members-heading h3 {
  margin: 0;
  color: var(--mc-text-primary);
  font-size: 15px;
}

.workspace-members-heading p {
  margin: 4px 0 0;
  color: var(--mc-text-tertiary);
  font-size: 12px;
}

.workspace-members-heading {
  margin-top: 4px;
}

.required {
  color: var(--mc-danger, #e74c3c);
}

.form-hint {
  display: block;
  margin-top: 4px;
  font-size: 12px;
  color: var(--mc-text-tertiary);
}

@media (max-width: 720px) {
  .section-header {
    align-items: stretch;
  }

  .header-actions,
  .workspace-picker,
  .workspace-select {
    width: 100%;
  }

  .header-actions .btn-primary {
    justify-content: center;
  }
}
</style>
