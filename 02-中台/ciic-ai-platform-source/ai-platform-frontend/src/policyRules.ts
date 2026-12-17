/** Form definitions for the platform's business rules, independent of gateway plugin formats. */
export type RuleField={key:string,label:string,type?:'text'|'number'|'bool'|'select'|'list'|'json'|'rows'|'value',options?:string[],fields?:RuleField[],default?:any,min?:number,max?:number,omitWhenBlank?:boolean,when?:{key:string,values:string[]},help?:string};
const text=(key:string,label:string):RuleField=>({key,label,type:'text'});
const select=(key:string,label:string,options:string[],value=options[0]):RuleField=>({key,label,type:'select',options,default:value});
const condition:RuleField[]=[select('source','匹配位置',['HEADER','QUERY']),text('key','字段名称'),select('operator','匹配方式',['EQUAL','NOT_EQUAL','PREFIX','IN','NOT_IN']),{key:'values',label:'匹配值（每行一个）',type:'list',default:[]}];
const transform:RuleField[]=[select('operation','处理方式',['ADD','REPLACE','REMOVE','RENAME']),select('target','处理位置',['HEADER','QUERY','BODY']),text('key','字段名称'),{...text('newKey','新的字段名称'),when:{key:'operation',values:['RENAME']}},{key:'value',label:'字段内容',type:'value',when:{key:'operation',values:['ADD','REPLACE']},help:'请求头和查询参数填写文本。正文请先选择字段类型。'}];
export const ruleFields:Record<string,RuleField[]>={
 'dataMasking.replacements':[text('pattern','匹配表达式'),text('replacement','替换文本')],
 'messageTransform.requestRules':transform,'messageTransform.responseRules':transform.map(f=>f.key==='target'?{...f,options:['HEADER','BODY']}:f),
 'trafficTag.rules':[text('tag','流量标签'),select('logic','条件关系',['AND','OR']),{key:'conditions',label:'匹配条件',type:'rows',fields:condition,default:[]}],
 'trafficTag.weights':[text('tag','流量标签'),{key:'weight',label:'权重',type:'number',min:1,max:100}],
 'pathRewrite.rules':[{...text('pattern','路径匹配表达式'),help:'从 ^ 开始，以 $ 结尾。'},text('replacement','改写后路径'),{...text('queryAppend','追加查询参数'),omitWhenBlank:true,help:'与替换查询参数二选一。'}, {...text('queryTemplate','替换查询参数'),omitWhenBlank:true,help:'与追加查询参数二选一。'},{key:'variables',label:'提取匹配内容',type:'rows',default:[],fields:[select('target','写入位置',['HEADER','QUERY']),text('name','字段名称'),{key:'captureGroup',label:'正则捕获组序号',type:'number',min:0,help:'0 表示整段匹配。'}]},{key:'continueMatching',label:'继续执行后续规则',type:'bool',default:false}],
 'errorResponse.gatewayErrors':[{key:'status',label:'错误状态码',type:'number',min:400,max:599},text('matchBody','网关原始错误正文'),{key:'body',label:'对外错误正文',type:'json',default:{}}],
 'restMcp.arguments':[text('name','参数名称'),select('type','参数类型',['string','integer','number','boolean','object','array']),{...text('description','参数说明'),default:''},{key:'required',label:'必填参数',type:'bool',default:false}]
};
export const bodyValueTypes = ['string', 'number', 'boolean', 'object'] as const;
export function policyRuleFields(key:string,protocol:string){
 const fields=ruleFields[key];
 if(!fields||protocol!=='MCP_STREAMABLE_HTTP'||!key.startsWith('messageTransform.'))return fields;
 return fields.map(field=>field.key==='target'?{...field,options:field.options?.filter(option=>option!=='BODY')}:field);
}
export const optionLabels:Record<string,string>={ADD:'添加',REPLACE:'替换',REMOVE:'移除',RENAME:'重命名',HEADER:'请求头',QUERY:'查询参数',BODY:'请求或响应正文',EQUAL:'等于',NOT_EQUAL:'不等于',PREFIX:'以此开头',PRE:'前缀匹配',REGULAR:'正则匹配',IN:'属于这些值',NOT_IN:'不属于这些值',AND:'全部满足',OR:'任一满足',string:'文本',integer:'整数',number:'数值',boolean:'是 / 否',object:'对象',array:'数组'};
export function newRule(fields:RuleField[]){return Object.fromEntries(fields.filter(f=>f.default!==undefined).map(f=>[f.key,JSON.parse(JSON.stringify(f.default))]))}
export function changeRule(rows:any[],index:number,key:string,value:any){const next=rows.map((r,i)=>i===index?{...r}:r);if(value===undefined)delete next[index][key];else next[index][key]=value;if(key==='operation'){if(value!=='RENAME')delete next[index].newKey;if(!['ADD','REPLACE'].includes(value))delete next[index].value}if(key==='target'&&value!=='BODY'&&typeof next[index].value!=='string')delete next[index].value;return next}

export function requestTransformRuleIssue(
  rule: { target?: string; key?: string; newKey?: string },
  authorizationField?: string,
  canSetUpstreamModel = false,
): string | undefined {
  if (rule.target !== 'BODY' || !authorizationField ||
      (rule.key !== authorizationField && rule.newKey !== authorizationField)) return;
  if (authorizationField === 'model') {
    return canSetUpstreamModel
      ? '请求正文的 model 用于模型授权。请移除此规则，再到「接口与上游」填写上游模型名。'
      : '请求正文的 model 用于模型授权。请修改或移除此规则。';
  }
  return `请求正文的「${authorizationField}」用于授权。请修改或移除此规则。`;
}

export function validateRuleNumbers(rows: Record<string, unknown>[], fields: RuleField[], label: string) {
  for (const [index, row] of rows.entries()) {
    for (const field of fields) {
      if (field.when && !field.when.values.includes(String(row[field.when.key]))) continue;
      const value = row[field.key];
      const path = label + '第 ' + (index + 1) + ' 项的' + field.label;
      if (field.type === 'rows' && Array.isArray(value)) validateRuleNumbers(value, field.fields || [], path);
      if (field.type !== 'number') continue;
      const minimum = field.min ?? 0;
      if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < minimum ||
          (field.max !== undefined && value > field.max)) {
        const range = field.max === undefined ? '不小于 ' + minimum + ' 的' : ' ' + minimum + ' 至 ' + field.max + ' 的';
        throw Error(path + '须为' + range + '整数。');
      }
    }
  }
}
