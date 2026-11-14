import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { createFeishu, tableNames } from './feishu.mjs';
async function main() {
  const [input,confirm]=process.argv.slice(2);
  if(!input || confirm!=='--confirm') {console.error('先停止 API，并将 .env 指向新的空多维表格或未使用的表名前缀。运行：node scripts/restore.mjs <备份.json> --confirm');process.exit(1);}
  const backup=JSON.parse(await readFile(resolve(input),'utf8'));
  const optionalTables=['software_spec','inspection_spec','inspection_run'];
  const requiredTables=tableNames.filter(name=>!optionalTables.includes(name));
  if(backup.format!=='mes-feishu-v1' || !Array.isArray(backup.tables) ||
    requiredTables.some(name=>backup.tables.filter(table=>table.name===name).length!==1) ||
    backup.tables.some(table=>!tableNames.includes(table.name)) ||
    optionalTables.some(name=>backup.tables.filter(table=>table.name===name).length>1) ||
    new Set(backup.tables.map(table=>table.name)).size!==backup.tables.length) throw new Error('不支持或不完整的 MES 备份文件');
  const api=createFeishu(), existing=await api.pages(api.app+'/tables');
  if(existing.some(table=>tableNames.includes(table.name.slice(api.prefix.length)) && table.name.startsWith(api.prefix))) throw new Error('目标 MES 表已存在。恢复仅允许写入新的空表名前缀或新多维表格。');
  // Validate every attachment before making any remote changes.
  for(const file of Object.values(backup.files||{})) if(createHash('sha256').update(Buffer.from(file.base64,'base64')).digest('hex')!==file.sha256) throw new Error('备份附件 SHA-256 校验失败');
  for(const table of backup.tables) {
    if(!Array.isArray(table.fields) || !table.fields.some(field=>field.field_name==='_mes_key') || !Array.isArray(table.records)) throw new Error('备份表结构不完整');
    if(table.name==='attachment') for(const {fields} of table.records) if(fields.file_token && !backup.files?.[fields.file_token]) throw new Error('备份缺少附件内容');
  }
  const ids=new Map(), tokens=new Map();
  const restoreNames=tableNames.filter(name=>backup.tables.some(table=>table.name===name));
  for(const name of restoreNames) {
    const table=backup.tables.find(table=>table.name===name);
    const data=await api.request(api.app+'/tables',{method:'POST',body:{table:{name:api.prefix+name,default_view_name:'全部版本',fields:table.fields}}}); ids.set(name,data.table_id);
  }
  for(const [oldToken,file] of Object.entries(backup.files||{})) tokens.set(oldToken,await api.upload(file.filename,Buffer.from(file.base64,'base64')));
  // Publish commit markers last; interrupted restores never expose incomplete transactions.
  for(const name of restoreNames) {
    const table=backup.tables.find(table=>table.name===name);
    const records=table.records.map(({fields})=>{
      fields={...fields}; if(name==='attachment' && fields.file_token) { fields.file_token=tokens.get(fields.file_token); fields.file=[{file_token:fields.file_token}]; }
      return {fields};
    });
    for(let start=0;start<records.length;start+=500) await api.request(api.app+'/tables/'+encodeURIComponent(ids.get(name))+'/records/batch_create',{method:'POST',body:{records:records.slice(start,start+500)}});
  }
  console.log('恢复完成；请启动 API 并检查整机履历、附件和账号。初始密码配置不会覆盖恢复的账号密码。');

}
try { await main(); } catch(error) { console.error(error.message); process.exitCode=1; }
