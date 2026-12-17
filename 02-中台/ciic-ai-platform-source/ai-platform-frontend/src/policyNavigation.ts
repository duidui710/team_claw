export const policyGroups = [
  { key: 'access', title: '访问控制', description: '应用授权、IP、请求屏蔽、网页跨域' },
  { key: 'limits', title: '调用限额', description: '默认限额、按使用方、突发流量、Token 额度' },
  { key: 'messages', title: '请求与响应', description: '校验、脱敏、字段和应答' },
  { key: 'traffic', title: '流量与缓存', description: '模型调度、响应缓存、流量标签' },
  { key: 'tools', title: 'MCP 工具', description: '转接 HTTP、记录工具操作' },
  { key: 'diagnostics', title: '统计与诊断', description: '模型用量和访问日志' },
  { key: 'other', title: '其他规则', description: '' },
] as const;

export type PolicyGroup = typeof policyGroups[number]['key'];
type Presentation = { group: PolicyGroup; task: string; aliases: string };
export type PolicyMenuItem = Presentation & {
  key: string;
  title: string;
  scope?: string;
  current?: boolean;
  state?: string;
};

export const policyShortcuts: Record<'applications' | 'base', PolicyMenuItem> = {
  applications: {
    key: 'applications', group: 'limits', title: '按使用方单独限额',
    task: '为某个获准调用的应用单独设置请求数或 Token 上限。', aliases: '按应用 应用限额 单独限流 单个使用方',
  },
  base: {
    key: 'base', group: 'traffic', title: '模型调度与主备',
    task: '选择模型实例，设置权重、主备、会话粘连或空闲优先。', aliases: '模型负载 均衡 会话亲和 KV 路由 备用模型 故障切换',
  },
};

export const policyPresentation: Record<string, Presentation> = {
  ipAccess: { group: 'access', task: '只允许指定 IP 调用，或拒绝指定 IP。', aliases: '白名单 黑名单 网段 CIDR 访问限制' },
  requestBlocking: { group: 'access', task: '按 URL 或请求头的特征拒绝调用。', aliases: '拦截 请求屏蔽 封禁 阻断 拒绝 URL 请求头' },
  cors: { group: 'access', task: '指定哪些网页可以在浏览器里调用此接口。', aliases: 'CORS 跨域 Origin 网页前端 来源 域名' },
  trafficLimits: { group: 'limits', task: '给每个应用设置每分钟或每天的调用上限。', aliases: '限流 限速 调用频率 QPM RPM TPM RPD 429 Token 请求数' },
  localRateLimit: { group: 'limits', task: '限制单个副本接收的短时请求量。', aliases: '突发 QPS 每秒 限流 本地限流 流量保护 峰值 429' },
  tokenQuota: { group: 'limits', task: '给授权应用设置累计可消费的 Token 余额。', aliases: 'Token配额 额度 余额 用完 用量 阈值 quota' },
  requestValidation: { group: 'messages', task: '检查必填字段、类型、请求头和数据大小。', aliases: '请求校验 参数 校验 格式 JSON Schema 必填 422' },
  dataMasking: { group: 'messages', task: '转发前替换或拒绝命中的请求文本。', aliases: '脱敏 敏感词 敏感信息 替换 正则 隐私' },
  messageTransform: { group: 'messages', task: '添加、删除或改写请求与响应中的字段。', aliases: '请求转换 响应转换 转换 改请求头 改响应头 响应头改写 改正文 Header Body Transformer' },
  pathRewrite: { group: 'messages', task: '把调用路径或查询参数改成上游接受的格式。', aliases: '路径改写 转发 URL Query 重写 占位符 Rewrite' },
  errorResponse: { group: 'messages', task: '给指定状态码配置统一的错误正文。', aliases: '错误响应 错误格式 错误信息 自定义错误 4xx 5xx' },
  staticResponse: { group: 'messages', task: '直接返回预设正文。', aliases: '固定返回 模拟响应 静态响应 Mock 自定义应答' },
  responseCache: { group: 'traffic', task: '对可缓存的重复请求复用完整响应。', aliases: '缓存命中 结果缓存 精确缓存 TTL Redis cache' },
  trafficTag: { group: 'traffic', task: '按请求条件或权重为流量打标签。', aliases: '分流 灰度 路由 匹配 权重 标签 Header Query' },
  restMcp: { group: 'tools', task: '把一个 HTTP 接口开放为 MCP 工具。', aliases: 'REST转MCP REST 转 MCP HTTP转MCP 工具参数' },
  mcpMetadata: { group: 'tools', task: '记录工具列表和工具调用信息。', aliases: '工具观测 MCP 日志 记录 tools/list tools/call' },
};

const pluginPolicies: Record<string, string> = {
  'request-block': 'requestBlocking', 'ip-restriction': 'ipAccess', cors: 'cors',
  block: 'requestBlocking', ip: 'ipAccess', validation: 'requestValidation',
  'limit-requests': 'trafficLimits', 'limit-tokens': 'trafficLimits', localrate: 'localRateLimit', quota: 'tokenQuota',
  transform: 'messageTransform', pathrewrite: 'pathRewrite', static: 'staticResponse', error: 'errorResponse',
  masking: 'dataMasking', tag: 'trafficTag', cache: 'responseCache', mcpmeta: 'mcpMetadata', mcprest: 'restMcp',
};

const pluginPresentation: Record<string, Presentation> = {
  'ai-statistics': { group: 'diagnostics', task: '从模型响应提取用量。', aliases: 'Token 用量 AI统计 指标' },
  'geo-ip': { group: 'access', task: '指定如何识别客户端 IP。', aliases: '地理位置 IP来源 代理 IPv4' },
  'log-request-response': { group: 'diagnostics', task: '选择用于排障的访问日志片段。', aliases: '调试 日志 记录 请求响应 日志正文' },
  'key-auth.internal': { group: 'access', task: '选择允许调用的应用凭据。', aliases: '鉴权 应用 授权 Bearer Authorization Key' },
  'key-auth': { group: 'access', task: '选择允许调用的应用凭据。', aliases: '鉴权 应用 授权 Bearer Authorization Key' },
  'model-pool': { group: 'traffic', task: '设置同一模型接口的部署目标。', aliases: '实例 权重 模型 AI部署 路由' },
  'ai-session': { group: 'traffic', task: '优先将同一会话交给同一个模型部署。', aliases: '会话粘连 KV 缓存' },
  'ai-load': { group: 'traffic', task: '设置模型多部署的调度策略。', aliases: '空闲优先 负载均衡 主备' },
};

export function installedPolicyPresentation(name: string): Presentation {
  const policyName = name.replace(/^platform-/, '').replace(/-[a-f0-9]{32}$/, '');
  return pluginPresentation[name] || policyPresentation[pluginPolicies[policyName] || ''] || pluginPresentation[policyName] ||
    { group: 'other', task: '', aliases: '' };
}

export function matchesPolicy(search: string, item: PolicyMenuItem) {
  const normalize = (text: string) => text.normalize('NFKC').toLowerCase();
  const group = policyGroups.find(group => group.key === item.group);
  const text = normalize([item.title, item.task, item.aliases, item.scope, group?.title].join(' ')).replace(/\s+/g, '');
  return normalize(search).trim().split(/\s+/).every(term => text.includes(term));
}
