/** Refresh a live directory when its tab becomes active, without duplicate requests. */
export function refreshOnReturn(
  page: Pick<Document, 'visibilityState' | 'addEventListener' | 'removeEventListener'>,
  windowTarget: Pick<Window, 'addEventListener' | 'removeEventListener'>,
  refresh: () => Promise<unknown>,
  permitted: () => boolean,
) {
  let disposed = false;
  let pending = false;
  const activate = () => {
    if (disposed || pending || page.visibilityState !== 'visible' || !permitted()) return;
    pending = true;
    void Promise.resolve().then(() => {
      if (!disposed && page.visibilityState === 'visible' && permitted()) return refresh();
    }).catch(() => {}).finally(() => { pending = false; });
  };
  windowTarget.addEventListener('focus', activate);
  page.addEventListener('visibilitychange', activate);
  return () => {
    disposed = true;
    windowTarget.removeEventListener('focus', activate);
    page.removeEventListener('visibilitychange', activate);
  };
}
