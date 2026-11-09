// Runs against a running MES. Creates clearly identified smoke-test records.
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
const base=(process.env.MES_BASE_URL||'http://127.0.0.1:8088').replace(/\/$/,'');
let password=process.env.MES_ADMIN_PASSWORD;
if(!password) {
  const env=await readFile(new URL('../.env',import.meta.url),'utf8');
  password=env.match(/^ADMIN_INITIAL_PASSWORD=(.+)$/m)?.[1]?.trim();
}
if(!password)throw new Error('Set MES_ADMIN_PASSWORD or initialize .env');
let token='';
async function call(path,body,expected=200) {
  const response=await fetch(base+'/api'+path,{method:body?'POST':'GET',headers:{...(token?{Authorization:`Bearer ${token}`} : {}),...(body?{'Content-Type':'application/json'}:{})},body:body?JSON.stringify(body):undefined});
  const result=await response.json().catch(()=>({}));
  assert.equal(response.status,expected,`${path}: ${JSON.stringify(result)}`);
  return result;
}
token=(await call('/auth/login',{username:process.env.MES_USERNAME||'admin',password})).token;
const suffix=Date.now().toString(36);
const bom=await call('/boms',{code:`SMOKE-${suffix}`,productModel:'自动验收样机',revision:'TEST',slots:[{position:'左膝',materialCode:'SMOKE-JOINT',required:true}],tests:[{code:'CURRENT',name:'电流',unit:'A',lowerLimit:0,upperLimit:2,required:true}]});
await call(`/boms/${bom.id}/publish`,{});
const order=await call('/orders',{orderNo:`SMOKE-WO-${suffix}`,bomId:bom.id,quantity:1});
const robot=await call('/robots',{sn:`SMOKE-R-${suffix}`,orderId:order.id});
const root=`/robots/${robot.id}`;
await call(root+'/release',{note:'应该被拦截'},409);
await call('/components',{sn:`SMOKE-J-${suffix}`,materialCode:'SMOKE-JOINT',hardwareRevision:'TEST'});
await call(root+'/assemblies',{position:'左膝',componentSn:`SMOKE-J-${suffix}`});
await call(root+'/configurations',{kind:'SOFTWARE',name:'控制软件',value:'smoke-v1'});
await call(root+'/configurations',{kind:'CALIBRATION',name:'零位',value:'smoke-zero'});
const detail=await call(root);
const measurement={eventId:`smoke-event-${suffix}`,specId:detail.specs[0].id,measuredValue:1.2};
const first=await call(root+'/tests',measurement);
assert.equal((await call(root+'/tests',measurement)).id,first.id,'Duplicate test must reuse record');
const form=new FormData();form.append('file',new Blob(['time,current\n0,1.2'],{type:'text/csv'}),'smoke-curve.csv');
const uploaded=await fetch(base+'/api'+root+'/attachments',{method:'POST',headers:{Authorization:`Bearer ${token}`},body:form});
assert.equal(uploaded.status,200);
const attachment=await uploaded.json();
const downloaded=await fetch(base+`/api/attachments/${attachment.id}`,{headers:{Authorization:`Bearer ${token}`}});
assert.equal(await downloaded.text(),'time,current\n0,1.2');
await call(root+'/release',{note:'自动验收通过'});
assert.equal((await call(root)).status,'RELEASED');
const defect=await call(root+'/defects',{description:'自动验收：模拟返修'});
await call(root+`/defects/${defect.id}/close`,{resolution:'自动验收：返修已完成'});
await call(root+'/release',{note:'旧测试不得用于放行'},409);
await call(root+'/configurations',{kind:'CALIBRATION',name:'零位复标',value:'smoke-zero-v2'});
await call(root+'/tests',{...measurement,eventId:`smoke-retest-${suffix}`});
await call(root+'/release',{note:'复测通过'});
const final=await call(root);
assert.equal(final.releases.length,2);
assert.equal(final.tests.length,2);
assert.equal(final.status,'RELEASED');
console.log(`PASS: ${final.sn} — 装配、配置、测试去重、飞书附件、返修复测、放行及履历已验证`);
