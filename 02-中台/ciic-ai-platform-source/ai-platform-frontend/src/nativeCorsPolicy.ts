export type CorsFields={enabled:boolean,origins:string,originPatterns:string,methods:string,headers:string,exposeHeaders:string,allowCredentials:'default'|'yes'|'no',maxAge:string};
const nativeLists=['allow_origins','allow_origin_patterns','allow_methods','allow_headers','expose_headers'] as const;
export function readCorsPolicy(configuration:any):CorsFields{
 const cfg=configuration?.settings||{};
 for(const key of nativeLists)if(cfg[key]!==undefined&&(!Array.isArray(cfg[key])||cfg[key].some((x:any)=>typeof x!=='string'||/[\r\n]/.test(x))))throw new Error('现有跨域规则无法通过此表单安全编辑，请使用高级策略配置。');
 if(cfg.allow_credentials!=null&&typeof cfg.allow_credentials!=='boolean'||cfg.max_age!=null&&(!Number.isInteger(cfg.max_age)||cfg.max_age<0||cfg.max_age>2147483647))throw new Error('现有跨域规则无法通过此表单安全编辑，请使用高级策略配置。');
 const lines=(key:typeof nativeLists[number])=>(cfg[key]||[]).join('\n');
 return {enabled:Boolean(configuration?.enabled),origins:lines('allow_origins'),originPatterns:lines('allow_origin_patterns'),methods:lines('allow_methods'),headers:lines('allow_headers'),exposeHeaders:lines('expose_headers'),allowCredentials:cfg.allow_credentials==null?'default':cfg.allow_credentials?'yes':'no',maxAge:cfg.max_age==null?'':String(cfg.max_age)};
}
export function corsPolicyFields(fields:CorsFields){
 const rows=(value:string)=>value.split(/\r?\n/).map(x=>x.trim()).filter(Boolean);
 const origins=rows(fields.origins),allowCredentials=fields.allowCredentials==='default'?null:fields.allowCredentials==='yes';
 if(allowCredentials&&origins.includes('*'))throw new Error('允许携带凭据时，请在来源模式中填写 *，不能在来源列表中填写 *。');
 let maxAge:number|null=null;if(fields.maxAge!==''){maxAge=Number(fields.maxAge);if(!Number.isInteger(maxAge)||maxAge<0||maxAge>2147483647)throw new Error('缓存时间须为非负整数秒。');}
 return {enabled:fields.enabled,origins,originPatterns:rows(fields.originPatterns),methods:rows(fields.methods),headers:rows(fields.headers),exposeHeaders:rows(fields.exposeHeaders),allowCredentials,maxAge};
}
