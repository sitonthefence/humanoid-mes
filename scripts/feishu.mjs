import { readFile } from 'node:fs/promises';

// Do not print values: this file loads the app secret and the MES signing secret.
let file='';
try { file=await readFile(new URL('../.env',import.meta.url),'utf8'); } catch(error) { if(error.code!=='ENOENT') throw error; }
const local=Object.fromEntries(file.split(/\r?\n/).filter(line=>/^\s*[A-Z_]+\s*=/.test(line)).map(line=>{
  const at=line.indexOf('='); return [line.slice(0,at).trim(),line.slice(at+1).trim().replace(/^(['"])(.*)\1$/,'$2')];
}));
export const config={...local,...process.env};
export const tableNames=['app_user','bom_version','bom_slot','test_spec','software_spec','inspection_spec','work_order','work_order_sn','repair_order','robot','component_material','component','assembly','repair_part','config_record','test_run','inspection_run','defect','release_record','attachment','audit_log','erp_outbox','commit'];
export function createFeishu(settings=config) {
  for(const name of ['FEISHU_APP_ID','FEISHU_APP_SECRET','FEISHU_BITABLE_APP_TOKEN']) if(!settings[name]?.trim()) throw new Error(`缺少 ${name}，请填写 .env，详见 docs/FEISHU.md`);
  const prefix=settings.FEISHU_TABLE_PREFIX??'mes_';
  if(!/^[A-Za-z0-9_-]{0,40}$/.test(prefix)) throw new Error('FEISHU_TABLE_PREFIX 格式不正确');
  const base=(settings.FEISHU_BASE_URL||'https://open.feishu.cn').replace(/\/+$/,'');
  const app='/bitable/v1/apps/'+encodeURIComponent(settings.FEISHU_BITABLE_APP_TOKEN);
  let token='', expires=0;
  async function request(path,{method='GET',body,raw=false}={},retry=true) {
    if(!token || Date.now()>=expires) {
      const response=await fetch(base+'/open-apis/auth/v3/tenant_access_token/internal',{
        method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({app_id:settings.FEISHU_APP_ID,app_secret:settings.FEISHU_APP_SECRET}),signal:AbortSignal.timeout(30000)
      });
      const value=await response.json();
      if(!response.ok || value.code!==0 || !value.tenant_access_token) throw new Error(`飞书鉴权失败（${value.code??response.status}）`);
      token=value.tenant_access_token; expires=Date.now()+Math.max(1,value.expire-60)*1000;
    }
    const headers={Authorization:`Bearer ${token}`};
    if(body && !(body instanceof FormData)) headers['Content-Type']='application/json';
    const response=await fetch(base+'/open-apis'+path,{method,headers,body:body instanceof FormData?body:body?JSON.stringify(body):undefined,signal:AbortSignal.timeout(60000)});
    if(raw) { if(!response.ok) throw new Error(`飞书附件下载失败（${response.status}）`); return Buffer.from(await response.arrayBuffer()); }
    const value=await response.json();
    if(retry && [99991661,99991663,99991668].includes(value.code)) { token=''; return request(path,{method,body,raw},false); }
    if(!response.ok || value.code!==0) throw new Error(`飞书接口失败（${value.code??response.status}）`);
    return value.data;
  }
  async function pages(path) {
    const items=[], seen=new Set(); let next='';
    do {
      const data=await request(path+'?page_size=100'+(next?'&page_token='+encodeURIComponent(next):''));
      items.push(...(data.items||[])); if(!data.has_more) return items;
      next=data.page_token; if(!next || seen.has(next)) throw new Error('飞书分页标记无效'); seen.add(next);
    } while(true);
  }
  async function upload(filename,bytes) {
    const body=new FormData(); body.set('file_name',filename); body.set('parent_type','bitable_file');
    body.set('parent_node',settings.FEISHU_BITABLE_APP_TOKEN); body.set('size',String(bytes.length)); body.set('file',new Blob([bytes]),filename);
    return (await request('/drive/v1/medias/upload_all',{method:'POST',body})).file_token;
  }
  return {request,pages,upload,app,prefix};
}
export function writableFields(fields,definitions) {
  const result={};
  for(const definition of definitions) {
    const key=definition.field_name, value=fields[key]; if(value==null) continue;
    result[key]=definition.type===1 && Array.isArray(value)?value.map(part=>part.text||'').join(''):value;
  }
  return result;
}
