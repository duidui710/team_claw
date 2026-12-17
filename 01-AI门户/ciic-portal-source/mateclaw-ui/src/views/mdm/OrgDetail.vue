<script setup lang="ts">
import { watch, ref } from 'vue'
import { endpoint, useRead, status, category, type Page, type Person, type Organization } from './audit'
const props = defineProps<{ org: Organization }>()
defineEmits<{ select: [person: Person, checked: string] }>()
const page = ref(1)
const { data, error, checked, loading, load } = useRead<Page<Person>>()
function refresh() { load(endpoint + 'persons', { org: props.org.code, page: page.value }) }
watch([page, () => props.org.code],refresh,{immediate:true})
</script>
<template>
  <h2>{{ org.name }}</h2>
  <dl>
    <dt>组织编码</dt><dd>{{ org.code }} · {{ category(org.org_category) }}</dd>
    <dt>自身状态</dt><dd>{{ status(org) }}</dd>
    <dt>上级组织</dt><dd>{{ org.parent_name || (org.parent_code ? '上级缺失' : '无上级') }} {{ org.parent_code }}
      <span v-if="org.parent_name && (org.parent_deleted || !org.parent_active)" class="pill warn">上级未启用</span></dd>
    <dt>维度</dt><dd>{{ org.dimension }}</dd>
    <dt>主数据版本</dt><dd>{{ org.source_version }}</dd>
    <dt>门户目录</dt><dd>{{ org.cached ? '已收录 · 版本 ' + org.cached_version : '未收录' }}</dd>
    <dt>工作区</dt><dd>{{ org.workspace || '未关联' }} {{ org.workspace_id }} {{ org.workspace_deleted ? '（已删除）' : '' }}</dd>
  </dl>
  <h3>直属人员</h3>
  <p>按所属公司或所属部门编码匹配，包含停用记录。</p>
  <p v-if="loading">正在查询…</p>
  <p v-else-if="error" role="alert">{{ error }} <button @click="refresh">重试</button></p>
  <template v-else-if="data">
    <button class="member" v-for="p in data.rows" :key="p.id" @click="$emit('select',p,checked)">
      <strong>{{ p.display_name }}</strong> {{ p.login_name || p.person_code }} · {{ status(p) }} ›
    </button>
    <footer>共 {{ data.total }} 人 <button :disabled="page === 1" @click="page--">上一页</button>{{ page }}<button :disabled="page*20 >= data.total" @click="page++">下一页</button></footer>
  </template>
</template>
