<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import { lineValues } from './configurationFields';

const props = defineProps<{ label: string; placeholder?: string; required?: boolean; secret?: boolean }>();
const model = defineModel<string[]>({ required: true });
const group = ref<HTMLFieldSetElement>();
let nextId = 0;

function newRow(text = '') {
  return { id: ++nextId, text };
}

const rows = ref([newRow()]);
function entries(text: string) {
  return props.secret ? text.split(/\r\n?|\n/).map(value => value.trim()).filter(Boolean) : lineValues(text);
}

const values = computed(() => rows.value.flatMap(row => entries(row.text)));

watch(model, saved => {
  if (saved.length === values.value.length && saved.every((value, index) => value === values.value[index])) return;
  rows.value = (saved.length ? saved : ['']).map(newRow);
}, { immediate: true });

async function focusRow(id: number) {
  await nextTick();
  group.value?.querySelector<HTMLInputElement>(`input[data-address-row="${id}"]`)?.focus();
}

function add() {
  const row = newRow();
  rows.value.push(row);
  void focusRow(row.id);
}

function remove(index: number) {
  if (rows.value.length === 1) return;
  rows.value.splice(index, 1);
  model.value = values.value;
  void focusRow(rows.value[Math.min(index, rows.value.length - 1)].id);
}

function edit(index: number, text: string) {
  const parsed = entries(text);
  rows.value[index].text = parsed.length > 1 ? parsed[0] : text;
  if (parsed.length > 1) {
    const added = parsed.slice(1).map(newRow);
    rows.value.splice(index + 1, 0, ...added);
    void focusRow(added[added.length - 1].id);
  }
  model.value = values.value;
}

function paste(index: number, event: ClipboardEvent) {
  const text = event.clipboardData?.getData('text/plain');
  const separator = props.secret ? /[\r\n]/ : /[,\r\n]/;
  if (!text || !separator.test(text)) return;
  event.preventDefault();
  const input = event.target as HTMLInputElement;
  const start = input.selectionStart ?? input.value.length;
  const end = input.selectionEnd ?? start;
  const pasted = entries(input.value.slice(0, start) + text + input.value.slice(end));
  edit(index, pasted.join(props.secret ? '\n' : ','));
}
</script>

<template>
  <fieldset ref="group" class="address-list field">
    <legend>{{ label }}</legend>
    <div class="address-rows">
      <div v-for="(row, index) in rows" :key="row.id" class="address-row">
        <input :type="secret ? 'password' : 'text'" :inputmode="secret ? undefined : 'url'"
          :autocomplete="secret ? 'new-password' : undefined" autocapitalize="off" spellcheck="false"
          :aria-label="rows.length === 1 ? label : `${label} ${index + 1}`" :data-address-row="row.id"
          :value="row.text" :placeholder="placeholder" :required="required && index === 0 && !values.length"
          :pattern="required && index === 0 && !values.length ? '.*\\S.*' : undefined"
          @input="edit(index, ($event.target as HTMLInputElement).value)" @paste="paste(index, $event)">
        <button v-if="rows.length > 1" type="button" class="remove-address" :aria-label="`移除${label} ${index + 1}`"
          :title="`移除${label}`" @click="remove(index)"><span aria-hidden="true">×</span></button>
      </div>
    </div>
    <button class="add-address" type="button" @click="add"><span aria-hidden="true">+</span> 添加{{ label }}</button>
  </fieldset>
</template>

<style scoped>
.address-list { display: block; margin-bottom: 16px; }
.address-list legend { padding: 0; margin-bottom: 6px; }
.address-rows { display: grid; gap: 8px; }
.address-row { display: flex; gap: 8px; }
.address-row input { flex: 1; min-width: 0; }
.remove-address { width: 36px; flex: none; padding: 0; color: var(--muted); font-size: 19px; }
.remove-address:not(:disabled):hover { color: var(--danger); }
.add-address { display: inline-flex; align-items: center; gap: 6px; margin-top: 8px; color: var(--primary); }
.add-address span { font-size: 17px; line-height: 1; }
</style>
