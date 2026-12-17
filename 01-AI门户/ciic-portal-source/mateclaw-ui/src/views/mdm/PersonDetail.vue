<script setup lang="ts">
import { computed, ref } from 'vue'
import { http } from '@/api'
import { date, status, issue, message, type Person } from './audit'
const props = defineProps<{ person: Person; checked: string }>()
const emit = defineEmits<{ changed: [] }>()
const busy = ref(false)
const error = ref('')
const ticket = ref(false)
const p = computed(() => props.person)
const valid = computed(() => status(p.value) === '已启用' && !!p.value.login_name)
async function change() {
  const before = p.value
  const action = before.admitted ? '撤销准入并使现有门户会话失效' : '允许该用户进入门户'
  if (!window.confirm(before.display_name + ' (' + before.login_name + ')\n中心 ID ' + before.id + '\n确定' + action + '？此操作不改变角色。')) return
  busy.value = true
  error.value = ''
  try {
    const result = await http.put('/identity/admissions/' + before.id, { admitted: !before.admitted })
    if (result.data?.admitted !== !before.admitted) throw new Error('结果未确认，请刷新后核对')
    emit('changed')
  } catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
</script>
<template>
  <h2>{{ p.display_name }} <span class="pill">{{ p.category === 'TEST' ? '测试身份' : '正式人员' }}</span></h2>
  <p>检查时间 {{ date(checked) }} · 北京时间</p>
  <h3>用户中心</h3>
  <dl>
    <dt>人员编码</dt><dd>{{ p.person_code || '未提供' }}</dd>
    <dt>登录账号</dt><dd>{{ p.login_name || '未提供' }} · {{ status(p) }}</dd>
    <dt>中心 ID</dt><dd>{{ p.id }}</dd>
    <dt>所属公司</dt><dd>{{ p.company_name || (p.company_code ? '未找到组织' : '未提供') }} {{ p.company_code }}</dd>
    <dt>所属部门</dt><dd>{{ p.department_name || (p.department_code ? '未找到组织' : '未提供') }} {{ p.department_code }}</dd>
    <dt>主数据版本</dt><dd>{{ p.source_version ?? '未提供' }}</dd>
    <dt>统一认证</dt><dd>{{ p.iam_bound ? '已有公司身份绑定' : '未绑定，首次登录时核验' }}</dd>
    <dt>门户目录</dt><dd>{{ !p.cached ? '已登记，目录未收录' : p.cached_version === p.state_version ? '已收录，状态版本一致' : '状态版本待核对' }}</dd>
  </dl>
  <h3>门户访问</h3>
  <dl>
    <dt>准入</dt><dd>{{ issue(p) }} · {{ p.initialized ? '已初始化' : '未初始化' }}</dd>
    <dt>门户账号</dt><dd>{{ p.username || '尚未关联' }}</dd>
    <dt>用户 ID</dt><dd>{{ p.user_id || '尚未生成' }}</dd>
    <dt>角色</dt><dd>{{ p.role === 'admin' ? '管理员' : p.role === 'user' ? '普通用户' : p.role || '未分配' }}</dd>
    <dt>门户状态</dt><dd>{{ !p.user_id ? '尚未关联' : p.portal_enabled ? '启用' : '不可用' }}</dd>
  </dl>
  <div class="tools">
    <button :disabled="busy || (!p.admitted && !valid)" @click="change">{{ p.admitted ? '撤销准入' : '允许准入' }}</button>
    <button v-if="p.user_id && p.initialized && p.portal_enabled && ['admin','user'].includes(p.role || '')" @click="ticket = !ticket">角色变更工单</button>
  </div>
  <p v-if="error" role="alert">{{ error }}</p>
  <section v-if="ticket" class="note">
    <b>工单草稿 · 需在生产 DMS 审批执行</b>
    <p>门户账号 {{ p.username }}，用户 ID {{ p.user_id }}，中心 ID {{ p.id }}。申请将角色由 {{ p.role }} 调整为 {{ p.role === 'user' ? 'admin' : 'user' }}。预期影响 1 行，执行前核对身份、现有角色和有效管理员数量，执行后重新登录核验。</p>
  </section>
</template>
