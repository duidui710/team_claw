export type IpRestrictionFields={enabled:boolean,sourceType:'default'|'origin-source'|'header',headerName:string,allow:string,deny:string,status:string,message:string};

export function readIpRestriction(configuration:any):IpRestrictionFields{
 const cfg=configuration?.settings||{};
 for(const key of ['allow','deny'])if(cfg[key]!==undefined&&(!Array.isArray(cfg[key])||cfg[key].some((x:any)=>typeof x!=='string'||/[\r\n]/.test(x))))throw new Error('现有地址列表无法通过此表单安全编辑，请使用高级策略配置。');
 if(cfg.ip_source_type!==undefined&&!['origin-source','header'].includes(cfg.ip_source_type))throw new Error('现有IP来源无法通过此表单安全编辑，请使用高级策略配置。');
 if(cfg.ip_header_name!==undefined&&typeof cfg.ip_header_name!=='string'||cfg.message!==undefined&&typeof cfg.message!=='string'||cfg.status!==undefined&&(!Number.isInteger(cfg.status)||cfg.status<100||cfg.status>599))throw new Error('现有IP访问规则无法通过此表单安全编辑，请使用高级策略配置。');
 return {enabled:Boolean(configuration?.enabled),sourceType:cfg.ip_source_type||'default',headerName:cfg.ip_header_name||'',allow:(cfg.allow||[]).join('\n'),deny:(cfg.deny||[]).join('\n'),status:cfg.status===undefined?'':String(cfg.status),message:cfg.message||''};
}
export function ipRestrictionFields(fields:IpRestrictionFields){
 let code:number|null=null;if(fields.status){code=Number(fields.status);if(!Number.isInteger(code)||code<100||code>599)throw new Error('拒绝状态码必须为100至599的整数。');}
 const rows=(value:string)=>value.split(/\r?\n/).map(x=>x.trim()).filter(Boolean),allow=rows(fields.allow),deny=rows(fields.deny);
 if(fields.enabled&&Boolean(allow.length)===Boolean(deny.length))throw new Error('启用时请填写允许名单或拒绝名单，不能同时为空或同时填写。');
 return {enabled:fields.enabled,sourceType:fields.sourceType==='default'?null:fields.sourceType,headerName:fields.headerName.trim()||null,allow,deny,statusCode:code,message:fields.message||null};
}
