export type ConsumerChoice = {consumerName: string, applicationName?: string};

// Keep the gateway identity as the value; the application name is only a display label.
export function consumerLabel(row: ConsumerChoice, rows: ConsumerChoice[]): string {
  if (!row.applicationName) return row.consumerName;
  const peers = rows.filter(other => other.consumerName !== row.consumerName && other.applicationName === row.applicationName);
  if (!peers.length) return `应用：${row.applicationName}`;
  let length=6;
  while (length < row.consumerName.length && peers.some(other => other.consumerName.slice(-length) === row.consumerName.slice(-length))) length++;
  return `应用：${row.applicationName}（${row.consumerName.slice(-length)}）`;
}

export function consumerMatches(row: ConsumerChoice, search: string): boolean {
  const needle = search.trim().toLocaleLowerCase();
  return !needle || [row.applicationName || '', row.consumerName].some(value => value.toLocaleLowerCase().includes(needle));
}
