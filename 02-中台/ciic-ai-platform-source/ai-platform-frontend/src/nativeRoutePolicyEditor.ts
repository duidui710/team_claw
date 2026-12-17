import { ref } from 'vue';
import { api, command, errorMessage, query } from './api';

export type NativePolicyLocation = { kind: string; name: string; namespace: string; scope: string; installed?: false };
type EditablePolicy = { enabled: boolean; settings: Record<string, unknown> };
type PolicyView = {
  editable: boolean;
  editableConfiguration: EditablePolicy;
  configurationVersion: string;
  nativeResource?: NativePolicyLocation;
};

export function useNativeRoutePolicyEditor(
  plugin: 'cors' | 'ip-restriction' | 'request-block',
  target: () => string,
  populate: (configuration: EditablePolicy) => void,
  savedEvent: () => void,
) {
  const show = ref(false), loading = ref(false), saving = ref(false), saved = ref(false), error = ref('');
  const view = ref<PolicyView>();
  const path = () => `/platform/gateway/configurations/business/${plugin}?` + query({ target: target() });
  let readPath: string | undefined;

  async function read(requestPath: string) {
    const value = await api<PolicyView>(requestPath);
    if (requestPath !== path()) throw new Error('当前路由已切换，请重新读取规则。');
    populate(value.editableConfiguration);
    view.value = value;
    readPath = requestPath;
  }

  async function open() {
    if (loading.value || saving.value) return;
    show.value = loading.value = true;
    saved.value = false;
    error.value = '';
    view.value = undefined;
    try { await read(path()); }
    catch (e) { error.value = errorMessage(e); }
    finally { loading.value = false; }
  }

  async function save(fields: (current: EditablePolicy) => unknown) {
    const current = view.value, requestPath = path();
    if (loading.value || saving.value || saved.value || !current?.editable) return;
    if (readPath !== requestPath) { await open(); return; }
    saving.value = true;
    error.value = '';
    try {
      const result = await command<{ state: string }>(requestPath,
        { configuration: fields(current.editableConfiguration) }, current.configurationVersion, 'PUT');
      if (result.state !== 'SUCCEEDED') throw new Error('尚未确认保存结果，请重新读取规则。');
      saved.value = true;
      view.value = undefined; // Never show the pre-save resource state as the gateway's current state.
      try { await read(requestPath); }
      catch { error.value = '规则已保存，但未能读取网关当前配置。请重新读取，不要重复提交。'; }
      savedEvent();
    } catch (e) { error.value = errorMessage(e); }
    finally { saving.value = false; }
  }

  function close() { if (!saving.value) show.value = false; }
  return { show, loading, saving, saved, error, view, open, save, close };
}
