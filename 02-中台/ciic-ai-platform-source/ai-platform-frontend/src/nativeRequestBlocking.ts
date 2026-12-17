export type RequestBlockingFields={enabled:boolean,urls:string,exactUrls:string,headers:string,bodies:string,message:string|null,status:string,caseSensitive:'default'|'yes'|'no'};

export const exactUrlUnavailableMessage = '当前网关无法单独执行「URL 精确匹配」。请求头或正文条件也不能让它生效。';

/** The current official request-block implementation enters its URL branch only with a substring rule. */
export function exactUrlsNeedSubstring(exact: string, contains: string) {
 return exact.trim().length>0 && contains.trim().length===0;
}

/** Keep the native route's remaining fields when changing the visible controls. */
export function readRequestBlocking(configuration:any):RequestBlockingFields{
 const cfg=configuration?.settings||{};
 for(const key of ['block_urls','block_exact_urls','block_headers','block_bodies'])if(cfg[key]!==undefined&&(!Array.isArray(cfg[key])||cfg[key].some((x:any)=>typeof x!=='string'||/[\r\n]/.test(x))))
  throw new Error('现有屏蔽内容格式无法通过此表单安全编辑，请使用高级策略配置。');
 if(cfg.case_sensitive!==undefined&&typeof cfg.case_sensitive!=='boolean')throw new Error('现有大小写规则无法通过此表单安全编辑，请使用高级策略配置。');
 if(cfg.blocked_code!==undefined&&(!Number.isInteger(cfg.blocked_code)||cfg.blocked_code<100||cfg.blocked_code>599))throw new Error('现有拦截状态码无法通过此表单安全编辑，请使用高级策略配置。');
 if(cfg.blocked_message!==undefined&&typeof cfg.blocked_message!=='string')throw new Error('现有拦截提示无法通过此表单安全编辑，请使用高级策略配置。');
 return {enabled:Boolean(configuration?.enabled),urls:(cfg.block_urls||[]).join('\n'),exactUrls:(cfg.block_exact_urls||[]).join('\n'),message:cfg.blocked_message??null,headers:(cfg.block_headers||[]).join('\n'),bodies:(cfg.block_bodies||[]).join('\n'),status:cfg.blocked_code===undefined?'':String(cfg.blocked_code),caseSensitive:cfg.case_sensitive===undefined?'default':cfg.case_sensitive?'yes':'no'};
}
export function updateRequestBlocking(original:any,fields:RequestBlockingFields){
 const configuration=JSON.parse(JSON.stringify(original));const settings=configuration.settings||{};
 for(const [key,value] of [['block_urls',fields.urls],['block_exact_urls',fields.exactUrls],['block_headers',fields.headers],['block_bodies',fields.bodies]]){
  const rows=value.split(/\r?\n/).filter(x=>x.trim());if(rows.length)settings[key]=rows;else delete settings[key];
 }
 if(fields.status){const code=Number(fields.status);if(!Number.isInteger(code)||code<100||code>599)throw new Error('拦截状态码必须为 100 至 599 的整数。');settings.blocked_code=code}else delete settings.blocked_code;
 if(fields.caseSensitive==='default')delete settings.case_sensitive;else settings.case_sensitive=fields.caseSensitive==='yes';
 if(fields.message!==null&&fields.message.length>4096&&fields.message!==original.settings?.blocked_message)throw new Error('拦截提示不得超过 4096 个字符。');
 if(fields.message===null)delete settings.blocked_message;else settings.blocked_message=fields.message;
 configuration.settings=settings;configuration.enabled=fields.enabled;return configuration;
}

/** Keep the server-side native guard authoritative, including for writes outside this form. */
export function requestBlockingUpdateInput(original:any,fields:RequestBlockingFields){
 const before=readRequestBlocking(original);
 const {settings,enabled}=updateRequestBlocking(original,fields);
 const urls:string[]=settings.block_urls??[],exactUrls:string[]=settings.block_exact_urls??[];
 if(enabled&&exactUrlsNeedSubstring(fields.exactUrls,fields.urls))
  throw new Error('当前网关不能独立执行 URL 精确屏蔽。请移除精确规则或先停用；不要用无关的包含规则绕过限制。');
 return {enabled,urls,headers:settings.block_headers??[],bodies:settings.block_bodies??[],
  statusCode:settings.blocked_code??null,caseSensitive:settings.case_sensitive??null,
  ...(fields.exactUrls!==before.exactUrls?{exactUrls}:{}),
  ...(fields.message!==before.message?{message:fields.message}:{})};
}
