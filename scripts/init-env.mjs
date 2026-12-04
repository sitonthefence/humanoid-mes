import { randomBytes } from 'node:crypto';
import { readFile, writeFile, appendFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const path = fileURLToPath(new URL('../.env', import.meta.url));
const database = {
  MYSQL_HOST: 'host.docker.internal',
  MYSQL_PORT: '3306',
  MYSQL_DATABASE: 'mes',
  MYSQL_USER: 'mes',
  MYSQL_PASSWORD: randomBytes(24).toString('hex'),
  MYSQL_URL: 'jdbc:mysql://localhost:3306/mes?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true'
};
const feishu = {
  FEISHU_BASE_URL: 'https://open.feishu.cn',
  FEISHU_APP_ID: '',
  FEISHU_APP_SECRET: '',
  FEISHU_BITABLE_APP_TOKEN: '',
  FEISHU_WIKI_NODE_TOKEN: '',
  FEISHU_TABLE_ID: '',
  FEISHU_VIEW_ID: '',
  FEISHU_SYNC_ENABLED: 'false',
  FEISHU_SYNC_INTERVAL_MS: '900000'
};
const settings = { ...database, ...feishu };
const content = `JWT_SECRET=${randomBytes(48).toString('hex')}\nADMIN_INITIAL_PASSWORD=${randomBytes(18).toString('base64url')}\nDEMO_DATA=false\nBIND_ADDRESS=127.0.0.1\nWEB_PORT=8088\n${Object.entries(settings).map(([key, value]) => `${key}=${value}`).join('\n')}\n`;

try {
  await writeFile(path, content, { flag: 'wx', mode: 0o600 });
  console.log('已创建 .env，已生成 MySQL 和管理员初始密码。请配置数据库及可选飞书物料同步后启动。');
} catch (error) {
  if (error.code !== 'EEXIST') throw error;
  const existing = await readFile(path, 'utf8');
  const keys = new Set(existing.split(/\r?\n/).filter(line => !line.trim().startsWith('#')).map(line => line.split('=', 1)[0].trim()));
  const missing = Object.entries(settings).filter(([key]) => !keys.has(key));
  if (missing.length) await appendFile(path, `\n# MySQL and Feishu\n${missing.map(([key, value]) => `${key}=${value}`).join('\n')}\n`);
  console.log(missing.length ? '已补充 MySQL 和飞书配置，保留现有密码。' : '.env 配置已存在，未修改。');
}
