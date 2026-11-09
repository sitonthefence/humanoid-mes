import { randomBytes } from 'node:crypto';
import { readFile, writeFile, appendFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
const path=fileURLToPath(new URL('../.env',import.meta.url));
const feishu={FEISHU_APP_ID:'',FEISHU_APP_SECRET:'',FEISHU_BITABLE_APP_TOKEN:'',FEISHU_TABLE_PREFIX:'mes_',FEISHU_AUTO_CREATE_TABLES:'true',FEISHU_BASE_URL:'https://open.feishu.cn',FEISHU_TIMEOUT_SECONDS:'30'};
const content=`JWT_SECRET=${randomBytes(48).toString('hex')}\nADMIN_INITIAL_PASSWORD=${randomBytes(18).toString('base64url')}\nDEMO_DATA=false\nBIND_ADDRESS=127.0.0.1\nWEB_PORT=8088\n${Object.entries(feishu).map(([key,value])=>`${key}=${value}`).join('\n')}\n`;
try {
  await writeFile(path,content,{flag:'wx',mode:0o600});
  console.log('已创建 .env，随机密码保存在该文件。请填写三项飞书凭据后启动，详见 docs/FEISHU.md。管理员账号：admin。');
} catch(error) {
  if(error.code==='EEXIST') {
    const existing=await readFile(path,'utf8');
    const keys=new Set(existing.split(/\r?\n/).filter(line=>!line.trim().startsWith('#')).map(line=>line.split('=',1)[0].trim()));
    const missing=Object.entries(feishu).filter(([key])=>!keys.has(key));
    if(missing.length) await appendFile(path,`\n# 飞书多维表格（详见 docs/FEISHU.md）\n${missing.map(([key,value])=>`${key}=${value}`).join('\n')}\n`);
    console.log(missing.length?'已补充飞书配置项，保留现有密码。请填写飞书凭据后启动。':'.env 配置已存在，已保留。');
  } else throw error;
}
