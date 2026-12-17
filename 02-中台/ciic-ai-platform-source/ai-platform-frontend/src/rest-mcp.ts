export type RestToolArgument = { name: string; type: string; description: string; required?: boolean };
export type RestTool = { name: string; description: string; path: string; upstreamId?: string; arguments: RestToolArgument[] };
export type RestTools = {tools: RestTool[]} | {toolName: string; description: string; arguments: RestToolArgument[]};
export const maxRestTools = 32;
export const emptyRestTool = (): RestTool => ({name: '', description: '', path: '', arguments: []});

export function restToolRows(config: RestTools | null | undefined, legacyPath?: string | null): RestTool[] {
  if (!config) return [];
  return 'tools' in config ? config.tools : [{name: config.toolName, description: config.description,
    path: legacyPath ?? '', arguments: config.arguments}];
}

export function restToolWithSource(tool: RestTool, upstreamId?: string): RestTool {
  const {upstreamId: previous, ...fields} = tool;
  return upstreamId ? {...fields, upstreamId} : fields;
}

// The default is still a dependency of the entry even when every tool has an explicit selection.
export function restMcpHasDifferentSource(config: RestTools | undefined, defaultUpstreamId?: string): boolean {
  return !!config && 'tools' in config && config.tools.some(tool => !!tool.upstreamId && tool.upstreamId !== defaultUpstreamId);
}

export function restToolsIssue(config: RestTools, legacyPath?: string | null): string | undefined {
  const rows = restToolRows(config, legacyPath);
  if (!rows.length || rows.length > maxRestTools) return `请配置 1 至 ${maxRestTools} 个工具。`;
  const names = new Set<string>();
  for (const [index, tool] of rows.entries()) {
    const label = `工具 ${index + 1}`;
    if (!/^[A-Za-z][A-Za-z0-9_.-]{0,63}$/.test(tool.name)) return `${label}：请填写以英文字母开头的名称，最多 64 个字符。`;
    if (names.has(tool.name)) return `${label}：工具名称「${tool.name}」重复。`;
    names.add(tool.name);
    if (!tool.description.trim() || new TextEncoder().encode(tool.description).length > 2048) return `${label}：请填写简短的工具说明。`;
    if (!/^\/[A-Za-z0-9/._~-]*$/.test(tool.path) || tool.path.length > 256 || tool.path.includes('//') || tool.path.split('/').some(segment => segment === '.' || segment === '..'))
      return `${label}：请填写以 / 开头的 HTTP 路径，不含域名、查询参数或通配符。`;
    if (tool.upstreamId != null && !/^[A-Za-z0-9_-]{1,64}$/.test(tool.upstreamId)) return `${label}：请重新选择上游服务。`;
    if (tool.arguments.length > 64) return `${label}：最多可添加 64 个参数。`;
    const parameters = new Set<string>();
    for (const [p, param] of tool.arguments.entries()) {
      if (!/^[A-Za-z][A-Za-z0-9_]{0,63}$/.test(param.name ?? '')) return `${label}的参数 ${p + 1}：请填写以英文字母开头的名称，只用英文字母、数字或下划线。`;
      if (parameters.has(param.name)) return `${label}：参数名称「${param.name}」重复。`;
      parameters.add(param.name);
      if (param.description?.length > 1024) return `${label}的参数 ${p + 1}：说明最多 1024 个字符。`;
    }
  }
}
