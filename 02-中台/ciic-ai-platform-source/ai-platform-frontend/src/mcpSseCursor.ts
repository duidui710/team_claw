export function mcpSseCursor(onEventId: (id: string) => void) {
  let partial = '';
  let trailingCR = false;
  let id: string | undefined;
  let hasData = false;
  return (chunk: string) => {
    if (!chunk) return;
    const input = trailingCR && chunk.startsWith('\n') ? chunk.slice(1) : chunk;
    trailingCR = input.endsWith('\r');
    const lines = (partial + input).split(/\r\n|\r|\n/);
    partial = (lines.pop() || '').slice(0, 1024);
    for (const line of lines) {
      if (!line) {
        if (hasData && id !== undefined) onEventId(id);
        id = undefined;
        hasData = false;
      } else if (line === 'id' || line.startsWith('id:')) {
        const raw = line.slice(3).replace(/^ /, '');
        if (!raw.includes('\0')) id = /^[\x21-\x7e]{0,128}$/.test(raw) ? raw : '';
      } else if (line === 'data' || line.startsWith('data:')) {
        hasData = true;
      }
    }
  };
}
