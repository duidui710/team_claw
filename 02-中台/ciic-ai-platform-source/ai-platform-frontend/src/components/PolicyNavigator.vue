<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import Icon from './Icon.vue';
import { matchesPolicy, policyGroups, type PolicyMenuItem } from '../policyNavigation';

const props = defineProps<{
  items: PolicyMenuItem[];
  currentLabel: string;
  inactiveLabel: string;
  emptyLabel?: string;
  showAppliedFirst?: boolean;
  readonlyActions?: boolean;
  plugins?: boolean;
}>();

const search = ref('');
const searchField = ref<HTMLInputElement>();
const category = ref('');
const configuredOnly = ref(Boolean(props.showAppliedFirst && !props.plugins));
const searching = computed(() => search.value.trim().length > 0);
const overview = computed(() => !props.showAppliedFirst && !category.value && !searching.value && !configuredOnly.value);
const browseMode = computed(() => props.showAppliedFirst && (props.plugins || !configuredOnly.value || searching.value));
const currentCount = computed(() => props.items.filter(item => item.current === true).length);
const trackStatus = computed(() => props.items.some(item => item.current !== undefined));
const groups = computed(() => policyGroups.map(group => ({
  ...group, items: props.items.filter(item => item.group === group.key),
})).filter(group => group.items.length));

watch(groups, choices => {
  if (!choices.some(option => option.key === category.value)) category.value = '';
});

const visible = computed(() => props.items.filter(item => {
  if (searching.value && !matchesPolicy(search.value, item)) return false;
  if (searching.value && !props.plugins) return !category.value || item.group === category.value;
  if (configuredOnly.value && !item.current && !['已停用', '继承', '待发布'].includes(item.state ?? '')) return false;
  return !category.value || item.group === category.value;
}));
const results = computed(() => groups.value.map(group => ({
  ...group, items: visible.value.filter(item => item.group === group.key),
})).filter(group => group.items.length));
const noun = computed(() => props.plugins ? '插件' : '规则');
const title = computed(() => searching.value ? '搜索结果' : category.value
  ? groups.value.find(group => group.key === category.value)?.title
  : (browseMode.value ? '全部' : props.currentLabel + '的') + noun.value);

function choose(key: string) {
  category.value = key;
  if (!props.showAppliedFirst) search.value = '';
  if (!props.plugins) configuredOnly.value = false;
}
function showCurrent() {
  configuredOnly.value = true;
  category.value = '';
  search.value = '';
}
function clearSearch() {
  search.value = '';
  searchField.value?.focus();
}
</script>

<template>
  <div class="policy-directory">
    <div v-if="showAppliedFirst && items.length" class="directory-heading">
      <div>
        <h3>{{ browseMode ? noun + '目录' : (plugins ? '已配置插件' : '当前规则') }}</h3>
        <span v-if="currentCount && !browseMode" class="directory-count">{{ currentCount }} 项{{ currentLabel }}</span>
      </div>
      <button v-if="plugins" type="button" :aria-pressed="configuredOnly" @click="configuredOnly=!configuredOnly">只看已配置</button>
      <button v-else-if="browseMode" type="button" @click="showCurrent">返回当前规则</button>
      <button v-else type="button" :class="{ primary: !readonlyActions }" @click="choose('')">
        {{ plugins ? '查看全部插件' : readonlyActions ? '浏览适用规则' : '添加规则' }}
      </button>
    </div>
    <div v-if="items.length" class="policy-toolbar">
      <label class="policy-search-field">
        <Icon name="search" />
        <input ref="searchField" v-model="search" type="search" :aria-label="'查找' + noun" :placeholder="'查找' + noun + '，如跨域、限流、请求头'">
      </label>
      <button v-if="searching" type="button" @click="clearSearch">清除搜索</button>
      <button v-if="trackStatus && !showAppliedFirst" type="button" class="configured-toggle" :aria-pressed="configuredOnly"
        @click="configuredOnly = !configuredOnly; category = ''; search = ''">
        {{ currentLabel }} <span>{{ currentCount }}</span>
      </button>
    </div>
    <div :class="['policy-body', { 'catalog-layout': browseMode }]">
    <nav v-if="items.length && !overview && (!showAppliedFirst || browseMode)" class="policy-navigation" :aria-label="noun + '分类'">
      <button type="button" :aria-current="browseMode && !category ? 'true' : undefined" @click="choose('')">
        {{ showAppliedFirst ? '全部' + noun : noun + '总览' }}
      </button>
      <button v-for="group in groups" :key="group.key" type="button"
        :aria-current="group.key === category ? 'true' : undefined" @click="choose(group.key)">
        {{ plugins && group.key === 'other' ? '其他插件' : group.title }}
      </button>
    </nav>

    <div v-if="overview && groups.length" class="policy-overview" aria-label="规则总览">
      <button v-for="group in groups" :key="group.key" type="button"
        class="policy-category" :aria-label="'查看' + group.title" @click="choose(group.key)">
        <div class="policy-category-title">
          <strong>{{ group.title }}</strong>
          <small v-if="group.items.some(item => item.current)">{{ group.items.filter(item => item.current).length }} 项{{ currentLabel }}</small>
        </div>
        <span class="policy-category-options">{{ group.items.map(item => item.title).join('、') }}</span>
      </button>
    </div>
    <section v-else class="policy-results" :aria-label="plugins ? '插件列表' : '规则列表'">
      <div v-if="items.length && (!showAppliedFirst || searching)" class="policy-results-head">
        <h3>{{ title }}</h3>
        <small v-if="searching" role="status">{{ visible.length }} 项</small>
      </div>
      <p v-if="!visible.length" class="policy-empty">
        {{ !items.length ? (emptyLabel || '此范围暂无适用' + noun + '。') : searching ? '没有匹配的' + noun + '。' : showAppliedFirst ? '没有符合当前筛选条件的' + noun + '。' : '没有' + currentLabel + '的' + noun + '。' }}
      </p>
      <section v-for="group in results" :key="group.key" class="policy-section">
        <h4 v-if="searching || !category">{{ plugins && group.key === 'other' ? '其他插件' : group.title }}</h4>
        <ul>
          <li v-for="item in group.items" :key="item.key" class="policy-row">
            <div class="policy-description">
              <strong>{{ item.title }}</strong>
              <p v-if="item.task">{{ item.task }}</p>
              <small v-if="item.scope && (!showAppliedFirst || item.scope !== '当前接口')">{{ item.scope }}</small>
            </div>
            <span v-if="item.current !== undefined || item.state" :class="['policy-state', { current: item.current }]">
              {{ item.state || (item.current ? currentLabel : inactiveLabel) }}
            </span>
            <slot name="action" :item="item" />
          </li>
        </ul>
      </section>
    </section>
    </div>
  </div>
</template>

<style scoped>
.policy-directory { min-width:0; }
.directory-heading, .directory-heading > div { display:flex; align-items:center; gap:12px; flex-wrap:wrap; }
.directory-heading { justify-content:space-between; margin:20px 0 12px; }
.directory-heading h3 { margin:0; font-size:17px; }
.directory-count { font-size:12px; color:var(--muted); }
.policy-toolbar { display:flex; align-items:center; gap:8px; flex-wrap:wrap; margin-bottom:16px; }
.policy-search-field { display:flex; align-items:center; gap:8px; min-width:180px; max-width:480px; flex:1; padding:0 11px; border:1px solid var(--line); border-radius:6px; background:var(--surface); color:var(--muted); }
.policy-search-field:focus-within { outline:2px solid var(--primary); outline-offset:1px; }
.policy-search-field :deep(svg) { width:17px; height:17px; flex:none; }
.policy-search-field input { min-width:0; width:100%; padding:9px 0; border:0; background:transparent; box-shadow:none; outline:none; font-size:14px; }
.policy-search-field input::-webkit-search-cancel-button { -webkit-appearance:none; }
.configured-toggle span { margin-left:4px; font-variant-numeric:tabular-nums; }
.configured-toggle[aria-pressed=true], .policy-navigation button[aria-current=true] { color:var(--primary); border-color:var(--primary); background:var(--primary-wash); }
.policy-navigation { display:flex; flex-wrap:wrap; gap:6px; margin-bottom:20px; }
.policy-navigation button { padding:5px 10px; font-size:13px; }
.catalog-layout { display:grid; grid-template-columns:152px minmax(0,1fr); gap:24px; align-items:start; }
.catalog-layout .policy-navigation { flex-direction:column; gap:3px; padding-right:12px; border-right:1px solid var(--line); }
.catalog-layout .policy-navigation button { min-height:36px; text-align:left; border-color:transparent; }
.catalog-layout .policy-navigation button[aria-current=true] { background:var(--primary-wash); color:var(--primary); }
.policy-overview { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:1px; border:1px solid var(--line); background:var(--line); border-radius:7px; overflow:hidden; }
.policy-category { min-width:0; min-height:92px; display:grid; align-content:start; gap:7px; padding:14px 16px; text-align:left; border:0; border-radius:0; background:var(--surface); }
.policy-category:last-child:nth-child(odd) { grid-column:1 / -1; }
.policy-category:hover { background:var(--surface-hover); }
.policy-category:focus-visible { outline:2px solid var(--primary); outline-offset:-3px; }
.policy-category-title { display:flex; align-items:baseline; justify-content:space-between; gap:8px; }
.policy-category-title strong { font-size:14px; }
.policy-category-title small { color:#216148; font-size:12px; }
.policy-category-options { color:var(--muted); font-size:13px; font-weight:400; line-height:1.55; }
.policy-results { min-width:0; }
.policy-results-head { display:flex; align-items:baseline; justify-content:space-between; gap:10px; margin:5px 0 8px; }
.policy-results-head h3 { margin:0; font-size:16px; }
.policy-results-head small, .policy-empty { color:var(--muted); }
.policy-empty { padding:14px 0; margin:0; border-top:1px solid var(--line); font-size:14px; }
.policy-section + .policy-section { margin-top:17px; }
.policy-section h4 { margin:12px 0 6px; color:var(--muted); font-size:13px; font-weight:640; }
.policy-section ul { list-style:none; margin:0; padding:0; border-top:1px solid var(--line); }
.policy-row { display:grid; grid-template-columns:minmax(0,1fr) max-content max-content; align-items:center; gap:10px 14px; padding:12px 0; border-bottom:1px solid var(--line); }
.policy-row > :deep(button) { grid-column:3; justify-self:end; }
.policy-description { min-width:0; overflow-wrap:anywhere; }
.policy-description strong { display:block; font-size:14px; }
.policy-description p { margin:3px 0 0; font-size:13px; color:var(--muted); }
.policy-description small { display:block; margin-top:3px; color:var(--muted); font-size:12px; }
.policy-state { justify-self:start; padding:2px 7px; border-radius:4px; white-space:nowrap; color:var(--muted); background:#f1f3f7; font-size:12px; }
.policy-state.current { color:#216148; background:#e8f3ee; }
@media(max-width:760px) {
  .catalog-layout { grid-template-columns:minmax(0,1fr); gap:10px; }
  .catalog-layout .policy-navigation { flex-direction:row; gap:4px; margin:0 0 6px; padding:0 0 6px; border-right:0; border-bottom:1px solid var(--line); }
  .catalog-layout .policy-navigation button { padding:5px 8px; }
  .policy-overview { grid-template-columns:minmax(0,1fr); }
  .policy-category { min-height:0; }
  .policy-row { grid-template-columns:minmax(0,1fr) max-content; gap:5px 10px; }
  .policy-state { grid-column:1; grid-row:2; }
  .policy-row > :deep(button) { grid-column:2; grid-row:1 / span 2; }
}
</style>
