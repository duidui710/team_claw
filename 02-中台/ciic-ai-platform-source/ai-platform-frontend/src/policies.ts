export type Field={key:string,label:string,type:'number'|'text'|'list'|'json'|'bool'|'choices'|'select',min?:number,max?:number,choices?:{value:string,label:string}[],help?:string,defaultValue?:boolean};
export type Policy={key:string,label:string,protocols:string[],scope:string,note:string,fields:Field[]};
const n=(key:string,label:string,min=1,max?:number):Field=>({key,label,type:'number',min,max}),j=(key:string,label:string):Field=>({key,label,type:'json'}),l=(key:string,label:string):Field=>({key,label,type:'list'});
export const policies:Policy[]=[
 {key:'trafficLimits',label:'调用频率与Token限额',protocols:['ALL'],scope:'应用＋接口分别计数',note:'默认阈值作用于当前接口的各授权应用，Redis故障临时放行；Token完成后扣减为软阈值。',fields:[n('requestsPerMinute','每分钟请求数',1,1000000000),n('requestsPerDay','每天请求数',1,1000000000),n('tokensPerMinute','每分钟Token数（仅模型）',1,1000000000),n('tokensPerDay','每天Token数（仅模型）',1,1000000000)]},
 {key:'localRateLimit',label:'瞬时流量保护',protocols:['ALL'],scope:'应用＋接口＋网关副本',note:'每秒/每分钟只选一个，不是全副本合计，重启可能重置本地桶。',fields:[n('requestsPerSecond','每秒请求数',1,1000000000),n('requestsPerMinute','每分钟请求数',1,1000000000)]},
 {key:'tokenQuota',label:'累计Token额度',protocols:['MODEL'],scope:'应用＋模型接口',note:'启用后在应用授权范围独立调整余额，不随发布重置；Redis故障临时放行。',fields:[{key:'enabled',label:'启用配额',type:'bool'}]},
 {key:'responseCache',label:'完整响应缓存',protocols:['MODEL','HTTP'],scope:'当前接口，按授权应用隔离',note:'适用于可复用的非流式模型响应和只读 HTTP GET。模型响应命中后不计本次模型 Token 费。',fields:[n('ttlSeconds','缓存有效期（秒）',1,86400)]},
 {key:'dataMasking',label:'请求文本脱敏',protocols:['MODEL'],scope:'当前模型接口的上游输入',note:'处理 OpenAI 格式的请求文本。调用记录保留原文。',fields:[j('replacements','文本替换规则'),l('denyWords','拒绝关键词'),n('maxBodyBytes','最大正文（字节）',1024,16777216)]},
 {key:'requestValidation',label:'请求格式校验',protocols:['HTTP','OCR','MODEL'],scope:'当前接口',note:'校验JSON结构、请求头与正文大小；失败拒绝。',fields:[j('bodySchema','请求正文字段'),j('headerSchema','请求头字段'),n('maxRequestBytes','最大请求字节数',1024,16777216)]},
 {key:'ipAccess',label:'IP 访问控制',protocols:['ALL'],scope:'当前接口的调用方',note:'允许名单和拒绝名单选一项，支持 IPv4、IPv6 和网段。',fields:[
  {key:'sourceType',label:'来源 IP',type:'select',choices:[{value:'',label:'连接对端 IP（默认）'},{value:'origin-source',label:'连接对端 IP'},{value:'header',label:'可信代理写入的请求头'}]},
  {key:'headerName',label:'来源请求头',type:'text',help:'请选择接入代理会覆盖的请求头。留空使用 X-Forwarded-For。'},
  l('allowCidrs','允许的地址或网段'),l('denyCidrs','拒绝的地址或网段'),n('statusCode','拒绝状态码',100,599),
  {key:'message',label:'拒绝时返回的信息',type:'text'},
 ]},
 {key:'requestBlocking',label:'请求屏蔽',protocols:['ALL'],scope:'当前接口的匹配请求',note:'命中任一已填写条件时拒绝调用。',fields:[
  l('urlContains','URL 包含'),l('urlEquals','URL 精确匹配'),l('headerContains','请求头包含'),l('bodyContains','请求正文包含'),
  n('statusCode','拒绝状态码',100,599),{key:'caseSensitive',label:'区分大小写',type:'bool',defaultValue:true},
 ]},
 {key:'cors',label:'浏览器跨域访问',protocols:['ALL'],scope:'当前接口，匹配来源的浏览器',note:'填写允许调用此接口的网页来源，例如 https://tools.example.com。',fields:[
  l('allowedOrigins','允许的网页来源'),l('allowedOriginPatterns','允许的网页来源模式'),l('allowedMethods','允许的方法'),
  l('allowedHeaders','允许的请求头'),l('exposedHeaders','浏览器可读响应头'),
  {key:'allowCredentials',label:'允许携带 Cookie',type:'bool'},n('maxAgeSeconds','预检缓存（秒）',0,2147483647),
 ]},
 {key:'messageTransform',label:'请求与响应转换',protocols:['ALL'],scope:'当前接口',note:'逐条选择操作和字段。请求正文转换与脱敏、响应缓存互斥。',fields:[j('requestRules','请求转换规则'),j('responseRules','响应转换规则'),n('maxBodyBytes','正文上限（字节）',1024,16777216)]},
 {key:'trafficTag',label:'业务流量标签',protocols:['ALL'],scope:'当前接口',note:'只声明业务标签及已支持匹配条件，不提供任意内部身份头。',fields:[{key:'defaultTag',label:'默认标签',type:'text'},j('rules','标签匹配规则'),j('weights','标签权重')]},
 {key:'pathRewrite',label:'路径与查询改写',protocols:['HTTP','OCR'],scope:'当前接口的固定上游',note:'改写发给上游的路径或查询参数。',fields:[j('rules','顺序改写规则')]},
 {key:'errorResponse',label:'错误应答格式',protocols:['HTTP','OCR','MODEL'],scope:'当前接口',note:'按错误来源和状态码更换对外正文，保留原状态码。网关错误最多 4 组。',fields:[l('statuses','上游错误状态码'),j('body','对外错误正文'),j('gatewayErrors','网关错误匹配'),n('maxResponseBytes','响应上限（字节）',1024,16777216)]},
 {key:'staticResponse',label:'静态应答',protocols:['HTTP'],scope:'当前 HTTP 接口',note:'直接返回这里设置的状态码和正文。发布预检使用相同的期望状态。',fields:[n('status','响应状态码',200,299),j('body','响应正文'),n('maxRequestBytes','请求读取上限（字节）',1024,16777216)]},
 {key:'mcpMetadata',label:'MCP调用观测',protocols:['MCP_STREAMABLE_HTTP'],scope:'当前 MCP 接口',note:'选择要在调用记录中观测的操作。',fields:[{key:'methods',label:'观测操作',type:'choices',choices:[{value:'tools/list',label:'列出工具'},{value:'tools/call',label:'调用工具'}]},n('maxHeaderBytes','观测字段上限（字节）',64,1024)]},
 {key:'restMcp',label:'HTTP开放为MCP工具',protocols:['MCP_STREAMABLE_HTTP'],scope:'当前 MCP 接口的 HTTP 上游',note:'把已选 HTTP 上游封装成一个 MCP 工具，平台自动使用 MCP 初始化请求做发布预检。',fields:[{key:'toolName',label:'工具名称',type:'text'},{key:'description',label:'工具说明',type:'text'},j('arguments','工具参数')]}
];
export function applicable(policy:Policy,protocol:string){
 return policy.protocols.includes('ALL')||policy.protocols.includes(protocol==='OCR'?'HTTP':protocol);
}
