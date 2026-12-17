<template>
  <div class="settings-section">
    <div class="section-header">
      <div>
        <h2 class="section-title">用户管理</h2>
        <p class="section-desc">创建和管理平台账号。每位新用户都会自动获得一个由自己拥有的默认工作区。</p>
      </div>
      <button class="btn-primary" @click="showCreateDialog = true">
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
        </svg>
        创建用户
      </button>
    </div>

    <div class="notice-card">
      部门和职位目前为手工录入资料，不影响平台角色及个人数据隔离；后续接入主数据时再按公司人员唯一标识关联。
    </div>

    <div class="rules-table-wrapper">
      <div v-if="loading" class="empty-state">正在加载用户…</div>
      <div v-else-if="users.length === 0" class="empty-state">暂无用户</div>
      <table v-else class="rules-table">
        <thead>
          <tr><th>用户</th><th>部门</th><th>职位</th><th>平台角色</th><th>状态</th><th>创建时间</th></tr>
        </thead>
        <tbody>
          <tr v-for="user in users" :key="user.id">
            <td>
              <div class="user-info">
                <div class="user-avatar">{{ user.username.charAt(0).toUpperCase() }}</div>
                <div>
                  <div class="user-name">{{ user.nickname || user.username }}</div>
                  <div class="user-username">@{{ user.username }}</div>
                </div>
              </div>
            </td>
            <td>{{ user.department || '未填写' }}</td>
            <td>{{ user.jobTitle || '未填写' }}</td>
            <td><span class="role-badge">{{ user.role === 'admin' ? '超级管理员' : '普通用户' }}</span></td>
            <td>{{ user.enabled === false ? '已停用' : '已启用' }}</td>
            <td class="date-cell">{{ formatDate(user.createTime) }}</td>
          </tr>
        </tbody>
      </table>
    </div>

    <Teleport to="body">
      <div v-if="showCreateDialog" class="modal-overlay">
        <div class="modal">
          <div class="modal-header">
            <h3>创建用户</h3>
            <button class="modal-close" @click="showCreateDialog = false">&times;</button>
          </div>
          <div class="modal-body">
            <div class="form-grid" style="grid-template-columns: 1fr;">
              <div class="form-group">
                <label>用户名 <span class="required">*</span></label>
                <input v-model.trim="form.username" class="form-input" placeholder="用于登录，例如 zhangsan" />
              </div>
              <div class="form-group">
                <label>初始密码 <span class="required">*</span></label>
                <input v-model="form.password" type="password" class="form-input" placeholder="请输入初始密码" />
              </div>
              <div class="form-group">
                <label>显示名称</label>
                <input v-model.trim="form.nickname" class="form-input" placeholder="不填则使用用户名" />
              </div>
              <div class="form-group">
                <label>部门</label>
                <input v-model.trim="form.department" class="form-input" maxlength="100" placeholder="请输入所属部门（选填）" />
              </div>
              <div class="form-group">
                <label>职位</label>
                <input v-model.trim="form.jobTitle" class="form-input" maxlength="100" placeholder="请输入职位（选填）" />
              </div>
              <div class="form-group">
                <label>平台角色</label>
                <select v-model="form.role" class="form-input">
                  <option value="user">普通用户</option>
                  <option value="admin">超级管理员</option>
                </select>
                <span class="form-hint">创建后会自动建立“{{ form.nickname || form.username || '该用户' }} 的工作区”，并将该用户设为所有者。</span>
              </div>
            </div>
          </div>
          <div class="modal-footer">
            <button class="btn-secondary" @click="showCreateDialog = false">取消</button>
            <button class="btn-primary" :disabled="creating || !form.username || !form.password" @click="createUser">
              {{ creating ? '创建中…' : '创建用户' }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { authApi } from '@/api'
import { mcToast } from '@/composables/useMcToast'

interface PlatformUser {
  id: string | number
  username: string
  nickname?: string
  department?: string
  jobTitle?: string
  role: 'admin' | 'user'
  enabled?: boolean
  createTime?: string
}

const users = ref<PlatformUser[]>([])
const loading = ref(false)
const creating = ref(false)
const showCreateDialog = ref(false)
const emptyForm = () => ({ username: '', password: '', nickname: '', department: '', jobTitle: '', role: 'user' as 'admin' | 'user' })
const form = reactive(emptyForm())

async function fetchUsers() {
  loading.value = true
  try {
    const response: any = await authApi.listUsers()
    users.value = response.data || []
  } catch (error: any) {
    mcToast.error(error?.msg || error?.message || '用户列表加载失败')
  } finally {
    loading.value = false
  }
}

async function createUser() {
  if (!form.username || !form.password) return
  creating.value = true
  try {
    await authApi.createUser({ ...form, nickname: form.nickname || form.username })
    mcToast.success('用户已创建，并已初始化个人工作区')
    showCreateDialog.value = false
    Object.assign(form, emptyForm())
    await fetchUsers()
  } catch (error: any) {
    mcToast.error(error?.msg || error?.message || '创建用户失败')
  } finally {
    creating.value = false
  }
}

function formatDate(value?: string) {
  return value ? new Date(value).toLocaleDateString() : '-'
}

onMounted(fetchUsers)
</script>

<style>
@import '../shared.css';
</style>

<style scoped>
.btn-primary { display: inline-flex; align-items: center; gap: 6px; }
.notice-card { margin-bottom: 20px; padding: 12px 14px; border: 1px solid color-mix(in srgb, var(--mc-primary) 30%, transparent); border-radius: 10px; color: var(--mc-text-secondary); background: color-mix(in srgb, var(--mc-primary) 7%, transparent); font-size: 13px; line-height: 1.6; }
.user-info { display: flex; align-items: center; gap: 10px; }
.user-avatar { width: 32px; height: 32px; display: grid; place-items: center; border-radius: 50%; background: rgba(217, 119, 87, .12); color: var(--mc-primary); font-size: 14px; font-weight: 600; }
.user-name { color: var(--mc-text-primary); font-weight: 500; }
.user-username, .date-cell, .form-hint { color: var(--mc-text-tertiary); font-size: 12px; }
.role-badge { display: inline-block; padding: 3px 8px; border-radius: 99px; background: color-mix(in srgb, var(--mc-primary) 10%, transparent); color: var(--mc-primary); font-size: 12px; }
.required { color: var(--mc-danger, #e74c3c); }
.form-hint { display: block; margin-top: 5px; line-height: 1.5; }
</style>
