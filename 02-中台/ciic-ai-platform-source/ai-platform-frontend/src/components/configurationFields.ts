/** Edits are copies of the actual configuration; unknown fields and masked secrets stay intact. */
export function setConfigurationField(document:any,path:string,value:any){
 const next=JSON.parse(JSON.stringify(document||{}));const parts=path.split('.');let cursor=next;
 for(const key of parts.slice(0,-1)){if(!cursor[key]||typeof cursor[key]!=='object'||Array.isArray(cursor[key]))cursor[key]={};cursor=cursor[key]}
 cursor[parts.at(-1)!]=value;return next;
}
export function configurationField(document:any,path:string,fallback:any=''){return path.split('.').reduce((value,key)=>value?.[key],document)??fallback}
export function lineValues(value:string){return value.split(/[\n,]/).map(s=>s.trim()).filter(Boolean)}
export function validateTargets(rows:any[],label='目标服务'){
 if(!rows.length)throw new Error('请至少添加一个'+label+'。');
 const seen=new Set<string>();for(const row of rows){const id=row.provider||JSON.stringify([row.name,row.port,row.version||'']);if(!row.provider&&(!row.name||!Number.isInteger(Number(row.port))||row.port<1||row.port>65535))throw new Error('请选择有效的'+label+'及端口。');if(seen.has(id))throw new Error(label+'不能重复，请合并其权重。');seen.add(id);if(!Number.isInteger(Number(row.weight))||row.weight<0||row.weight>100)throw new Error('权重须为0至100的整数。')}
 if(rows.reduce((n,row)=>n+Number(row.weight),0)!==100)throw new Error(label+'权重合计须为100%。');
}
export function normalizeTargetWeights(rows:any[]){if(!rows.length)return [];const base=Math.floor(100/rows.length);return rows.map((r,i)=>({...r,weight:base+(i<100%rows.length?1:0)}))}
export function renameModelMappings(upstreams:any[],oldName:string,newName:string){return upstreams.map(upstream=>{const mapping={...(upstream.modelMapping||{})};if(oldName!==newName&&Object.hasOwn(mapping,oldName)){if(Object.hasOwn(mapping,newName))throw new Error('新的调用模型名称已存在映射，请先核对模型名称，避免覆盖其他映射。');mapping[newName]=mapping[oldName];delete mapping[oldName]}return {...upstream,modelMapping:mapping}})}
