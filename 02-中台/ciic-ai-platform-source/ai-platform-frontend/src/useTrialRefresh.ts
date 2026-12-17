import { watch } from 'vue';

export function useTrialRefresh(preparing: () => boolean, refresh: () => Promise<unknown>) {
  watch(preparing, (active, _, cleanup) => {
    if (!active) return;
    let refreshing = false;
    const timer = setInterval(async () => {
      if (refreshing || document.visibilityState !== 'visible') return;
      refreshing = true;
      try {
        await refresh();
      } finally {
        refreshing = false;
      }
    }, 3000);
    cleanup(() => clearInterval(timer));
  }, { immediate: true });
}
