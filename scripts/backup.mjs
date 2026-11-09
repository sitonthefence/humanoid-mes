import { createHash } from 'node:crypto';
import { mkdir, writeFile, rename, rm } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { createFeishu, tableNames, writableFields } from './feishu.mjs';
async function main() {
  const api=createFeishu();
  const dir=fileURLToPath(new URL('../backups/',import.meta.url));
  await mkdir(dir,{recursive:true});
  const file=`${dir}mes-${new Date().toISOString().replaceAll(':','-')}.json`;
  const tables=await api.pages(api.app+'/tables');
  const backup={format:'mes-feishu-v1',created_at:new Date().toISOString(),tables:[],files:{}};
  // Stop the MES API while backing up, so table versions and the commit marker agree.
  for(const name of tableNames) {
    const table=tables.find(table=>table.name===api.prefix+name);
    if(!table) throw new Error(`缺少表 ${api.prefix+name}，请先启动 MES 完成建表`);
    const path=api.app+'/tables/'+encodeURIComponent(table.table_id);
    const definitions=(await api.pages(path+'/fields')).filter(field=>!field.is_primary || field.field_name==='_mes_key')
      .map(({field_name,type})=>({field_name,type}));
    const records=(await api.pages(path+'/records')).map(row=>({fields:writableFields(row.fields,definitions)}));
    backup.tables.push({name,fields:definitions,records});
    if(name==='attachment') for(const {fields} of records) {
      const token=fields.file_token; if(!token || backup.files[token]) continue;
      const bytes=await api.request('/drive/v1/medias/'+encodeURIComponent(token)+'/download',{raw:true});
      if(bytes.length!==fields.byte_size || createHash('sha256').update(bytes).digest('hex')!==fields.sha256) throw new Error(`附件校验失败：${fields.filename}`);
      backup.files[token]={filename:fields.filename,base64:bytes.toString('base64'),sha256:fields.sha256};
    }
  }
  try {
    await writeFile(`${file}.partial`,JSON.stringify(backup),{mode:0o600,flag:'wx'});
    await rename(`${file}.partial`,file);console.log(`备份完成（含附件）：${file}`);
  } catch(error) { await rm(`${file}.partial`,{force:true});throw error; }

}
try { await main(); } catch(error) { console.error(error.message); process.exitCode=1; }
