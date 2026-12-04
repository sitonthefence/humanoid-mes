<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { request, download, hasToken, setToken, type Row } from './api';
import SearchableSelect from './components/SearchableSelect.vue';
import MaterialSearchSelect from './components/MaterialSearchSelect.vue';

const user=ref<Row|null>(null), loading=ref(false), busy=ref(false), error=ref(''), success=ref('');
const page=ref('dashboard'), search=ref(''), detail=ref<Row|null>(null), detailLoading=ref(false), modal=ref<Row|null>(null);
const dashboard=ref<Row>({}), boms=ref<Row[]>([]), orders=ref<Row[]>([]), repairOrders=ref<Row[]>([]), defects=ref<Row[]>([]), robots=ref<Row[]>([]), components=ref<Row[]>([]);
const audit=ref<Row>({items:[],total:0}), auditPage=ref(1), events=ref<Row[]>([]), users=ref<Row[]>([]);
const repairSlots=ref<Row[]>([]);
const repairRobotOptions=computed(()=>robots.value.map(robot=>({value:robot.id as number,label:`${robot.sn} / ${robot.product_model}`})));
const login=reactive({username:'admin',password:''});
const materialLookupRequests=new WeakMap<object,number>();
const labels: Record<string,string>={OPEN:'进行中',PAUSED:'已暂停',CLOSED:'已关闭',BUILDING:'试制中',RELEASED:'已放行',AVAILABLE:'可用',RESERVED:'返修预留',INSTALLED:'已安装',QUARANTINE:'待检',DRAFT:'草稿',PENDING:'待同步',ACKNOWLEDGED:'已回执',SOFTWARE:'软件版本',CALIBRATION:'标定',ADMIN:'管理员',ENGINEER:'工程师',OPERATOR:'操作员',VIEWER:'只读'};
const nav=[['dashboard','总览','◫'],['robots','整机履历','▣'],['orders','生产工单','☷'],['repairs','返修工单','↻'],['boms','产品与工艺','◇'],['components','组件库存','▦'],['erp','ERP 集成','⇄'],['audit','操作审计','≡'],['users','账号权限','♙']];
const title=computed(()=>nav.find(x=>x[0]===page.value)?.[1] || '工作台');
const can=(...roles:string[])=>user.value?.role==='ADMIN'||roles.includes(user.value?.role);
const visibleNav=computed(()=>nav.filter(x=>x[0]!=='users'||can('ADMIN')).filter(x=>!['erp','audit'].includes(x[0])||(x[0]==='erp'?can('ENGINEER'):can('ENGINEER','OPERATOR'))));
const filtered=(rows:Row[])=>rows.filter(r=>JSON.stringify(r).toLowerCase().includes(search.value.toLowerCase()));
const activeAssemblies=computed(()=>detail.value?.assemblies.filter((a:Row)=>!a.removed_at)||[]);
const format=(value:any)=>value==null?'—':String(value).replace('T',' ').replace(/\.\d+Z?$/,'').replace(/Z$/,' UTC');
const display=(value:string)=>labels[value]||value;
const pretty=(value:any)=>typeof value==='string'?value:JSON.stringify(value,null,2);
function logout() {
  setToken(''); user.value=null; detail.value=null; modal.value=null; login.password='';
  detailLoading.value=false;
  page.value='dashboard';search.value='';dashboard.value={};boms.value=[];orders.value=[];
  robots.value=[];repairSlots.value=[];repairOrders.value=[];defects.value=[];components.value=[];events.value=[];users.value=[];
  audit.value={items:[],total:0};auditPage.value=1;error.value='';success.value='';
}
window.addEventListener('mes-expired',()=>{logout();error.value='登录已过期，请重新登录';});
async function load() {
  const result=await Promise.all([request('/dashboard'),request('/boms'),request('/orders'),request('/robots'),request('/components'),request('/repair-orders'),request('/defects')]);
  [dashboard.value,boms.value,orders.value,robots.value,components.value,repairOrders.value,defects.value]=result;
  if(detail.value) detail.value=await request(`/robots/${detail.value.id}`);
  if(page.value==='audit') audit.value=await request(`/audit?page=${auditPage.value}`);
  if(page.value==='erp') events.value=await request('/erp-events');
  if(page.value==='users') users.value=await request('/users');
}
async function attempt(action:()=>Promise<void>) {
  if(busy.value) return;
  busy.value=true; error.value=''; success.value='';
  try { await action(); } catch(e:any) { error.value=e.message||'操作失败'; } finally { busy.value=false; }
}
async function signIn() {
  await attempt(async()=>{ const result=await request('/auth/login','POST',login);setToken(result.token);user.value=result;login.password='';await load(); });
}
async function navigate(target:string) {
  page.value=target;detail.value=null;detailLoading.value=false;search.value='';
  await attempt(load);
}
async function openRobot(id:number) {
  page.value='robots'; search.value=''; detail.value=null; detailLoading.value=true;
  await attempt(async()=>{ detail.value=await request(`/robots/${Number(id)}`); });
  detailLoading.value=false;
}
function open(kind:string,title:string,data:Row={}) { error.value=''; modal.value={kind,title,data}; }
function closeModalOnEscape(event:KeyboardEvent) {
  if(busy.value||event.target instanceof HTMLSelectElement) return;
  modal.value=null;
}
function openProductionOrder() {
  open('order','创建生产工单',{bomId:boms.value.find(b=>b.status==='RELEASED')?.id,quantity:1,snMode:'SEQUENCE',snStart:'',serialNumbers:''});
}
function orderSerialPreview() {
  const data=modal.value?.data;
  if(!data) return '';
  if(data.snMode==='MANUAL') return parseSerialNumbers(data.serialNumbers).length?`已填写 ${parseSerialNumbers(data.serialNumbers).length} 个 SN`:'';
  const match=String(data.snStart||'').trim().match(/^(.*?)(\d+)$/);
  const quantity=Number(data.quantity);
  if(!match||!Number.isInteger(quantity)||quantity<1) return '';
  const end=(BigInt(match[2])+BigInt(quantity-1)).toString().padStart(match[2].length,'0');
  return `${match[1]}${match[2]} ～ ${match[1]}${end}`;
}
function selectedRobotOrder() { return orders.value.find(order=>order.id===modal.value?.data.orderId); }
function remainingRobotQuantity(order=selectedRobotOrder()) {
  return order?Math.max(0,Number(order.quantity)-Number(order.built_quantity)):0;
}
function openRobotCreation() {
  const order=orders.value.find(item=>item.status==='OPEN'&&Number(item.built_quantity)<Number(item.quantity));
  open('robotsBatch','按生产工单批量建立整机档案',{orderId:order?.id,quantity:1,serialNumbers:''});
}
async function showOrderSerials(id:number) {
  await attempt(async()=>{ const serials=await request(`/orders/${id}/serial-numbers`);open('orderSerials','工单 SN 计划清单',{serials}); });
}
function clearMaterialDetails(slot:Row) {
  slot.materialName=''; slot.materialSpec=''; slot.lookupCode=''; slot.materialLookupError='';
}
function selectMaterial(slot:Row, material:Row) {
  slot.materialCode=material.materialCode;
  slot.materialName=material.materialName;
  slot.materialSpec=material.specification||'';
  slot.lookupCode=material.materialCode;
  slot.materialLookupError='';
}
async function lookupMaterial(slot:Row):Promise<boolean> {
  const code=String(slot.materialCode||'').trim();
  if(!code) { clearMaterialDetails(slot); return false; }
  if(slot.lookupCode===code&&slot.materialName) return true;
  const requestId=(materialLookupRequests.get(slot)||0)+1;
  materialLookupRequests.set(slot,requestId);
  slot.materialLookupError='';
  try {
    const material=await request(`/materials/${encodeURIComponent(code)}`);
    if(materialLookupRequests.get(slot)!==requestId||String(slot.materialCode||'').trim()!==code) return false;
    slot.materialCode=code; slot.materialName=material.materialName; slot.materialSpec=material.specification||'';
    slot.lookupCode=code;
    return true;
  } catch(e:any) {
    if(materialLookupRequests.get(slot)===requestId&&String(slot.materialCode||'').trim()===code)
      slot.materialLookupError=e.message||'未找到有效物料';
    return false;
  }
}
function openBom() { open('bom','创建产品与工艺版本',{code:'',productModel:'',revision:'',calibrationRequired:false,slots:[{position:'',materialName:'',materialSpec:'',materialCode:'',required:true}],tests:[],softwares:[],inspections:[]}); }
function nextRevision(bom:Row) {
  const revisions=new Set(boms.value.filter(item=>item.code===bom.code).map(item=>item.revision));
  const match=String(bom.revision).match(/^(.*?)(\d+)$/), prefix=match?.[1]??`${bom.revision}.`, width=match?.[2].length??1;
  let version=match?Number(match[2])+1:1, candidate='';
  do { candidate=`${prefix}${String(version++).padStart(width,'0')}`; } while(revisions.has(candidate));
  return candidate;
}
function editBom(bom:Row) {
  open('bom','编辑草稿版本',{id:bom.id,code:bom.code,productModel:bom.product_model,revision:bom.revision,calibrationRequired:Boolean(bom.calibration_required),
    slots:bom.slots.map((slot:Row)=>({position:slot.position,materialName:slot.material_name||'',materialSpec:slot.material_spec||'',materialCode:slot.material_code,required:slot.required,lookupCode:'',materialLookupError:''})),
    tests:bom.tests.map((spec:Row)=>({code:spec.code,name:spec.name,unit:spec.unit,lowerLimit:Number(spec.lower_limit),upperLimit:Number(spec.upper_limit),required:spec.required})),
    softwares:bom.softwares.map((spec:Row)=>({position:spec.position,name:spec.name})),
    inspections:bom.inspections.map((spec:Row)=>({code:spec.code,name:spec.name,standard:spec.standard}))});
}
function copyBom(bom:Row) { open('bomCopy','复制为新产品版本',{id:bom.id,productModel:bom.product_model,sourceRevision:bom.revision,revision:nextRevision(bom)}); }
function openConfiguration() {
  const first=detail.value?.software_specs?.[0];
  open('config','记录软件版本或标定',{kind:first?'SOFTWARE':'CALIBRATION',softwareSpecId:first?.id,value:'',name:'',recalibrateOnChange:false});
}
function shouldShowConfigurationButton() {
  const robot=detail.value;
  return Boolean(robot&&(robot.software_specs.length>0||robot.calibration_required||robot.configurations.some((record:Row)=>
    record.kind==='CALIBRATION'&&record.requires_recalibration&&record.configuration_version!==robot.configuration_version)));
}
function openInspection() {
  open('inspection','记录产品放行点检',{specId:detail.value?.inspection_specs?.[0]?.id,passed:true,note:''});
}
async function loadRepairSlots(robotId:number) {
  const cached=robots.value.find(item=>item.id===robotId);
  repairSlots.value=cached?.slots||[];
  if(repairSlots.value.length) return;
  await attempt(async()=>{ repairSlots.value=(await request(`/robots/${robotId}`)).slots||[]; });
}
async function openRepairOrder() {
  const robotId=robots.value[0]?.id;
  repairSlots.value=robots.value[0]?.slots||[];
  open('repairOrder','创建返修工单',{robotId,defectId:null,description:'',parts:[]});
  if(robotId&&!repairSlots.value.length) await loadRepairSlots(robotId);
}
async function changeRepairRobot() {
  const data=modal.value?.data, robotId=data?.robotId;
  if(!data||!robotId) return;
  data.defectId=null;
  data.parts=[];
  await loadRepairSlots(robotId);
}
function repairDefectOptions() {
  const robotId=modal.value?.data.robotId;
  return defects.value.filter(defect=>defect.status==='OPEN'&&defect.robot_id===robotId);
}
function repairPartOptions(position:string) {
  const slot=repairSlots.value.find((item:Row)=>item.position===position);
  return components.value.filter(component=>component.state==='AVAILABLE'&&component.material_code===slot?.material_code);
}
function repairRobotSlots() {
  return repairSlots.value;
}
function componentLabel(component:Row) {
  return `SN：${component.sn||'无'}；批次：${component.batch_no||'未登记'}；库存ID：${component.id}`;
}
function repairPartComponent(part:Row) {
  return components.value.find(component=>component.id===part.componentId);
}
function assemblyAt(position:string) {
  return activeAssemblies.value.find((assembly:Row)=>assembly.position===position);
}
function openRemoveAssembly(position:string) {
  const assembly=assemblyAt(position);
  if(assembly) open('remove','拆除组件并送检',{assemblyId:assembly.id,reason:''});
}
function parseSerialNumbers(value:string) {
  return String(value||'').split(/[\s,，;；]+/).filter(Boolean);
}
function addRepairPart() {
  modal.value?.data.parts.push({position:repairSlots.value[0]?.position||'',componentId:null});
}
function availableComponents(position:string) {
  const slot=detail.value?.slots.find((item:Row)=>item.position===position);
  return components.value.filter(component=>component.state==='AVAILABLE'&&component.material_code===slot?.material_code);
}
async function setOrderState(id:number,action:'pause'|'resume') {
  await attempt(async()=>{ await request(`/orders/${id}/${action}`,'POST',{}); await load(); success.value=action==='pause'?'工单已暂停':'工单已恢复'; });
}
async function setRepairState(id:number,action:'pause'|'resume') {
  await attempt(async()=>{ await request(`/repair-orders/${id}/${action}`,'POST',{}); await load(); success.value=action==='pause'?'返修工单已暂停':'返修工单已恢复'; });
}
function testModal() { open('test','记录测试结果',{specId:detail.value?.specs[0]?.id,measuredValue:0,eventId:`evt-${Date.now()}-${Array.from(crypto.getRandomValues(new Uint32Array(3)),x=>x.toString(16)).join('')}`}); }
async function save() {
  const m=modal.value;if(!m||m.kind==='orderSerials')return;
  await attempt(async()=>{
    const d=m.data, id=detail.value?.id;
    if(m.kind==='bom') {
      const lookups=await Promise.all(d.slots.map((slot:Row)=>lookupMaterial(slot)));
      if(lookups.some((found:boolean)=>!found)) throw new Error('请填写有效物料编码，并等待物料名称和规格型号匹配');
    }
    if(m.kind==='component'&&!await lookupMaterial(d)) throw new Error('请填写有效物料编码，并等待物料名称和规格型号匹配');
    if(m.kind==='robotsBatch') {
      const order=selectedRobotOrder(), quantity=Number(d.quantity);
      if(!order) throw new Error('请选择进行中的生产工单');
      if(!Number.isInteger(quantity)||quantity<1||quantity>remainingRobotQuantity(order))
        throw new Error(`本次建档数量必须在 1 到 ${remainingRobotQuantity(order)} 之间`);
      const serialNumbers=parseSerialNumbers(d.serialNumbers);
      if(serialNumbers.length&&serialNumbers.length!==quantity)
        throw new Error('手动指定的 SN 数量必须与本次建档数量一致');
      if(!order.serial_count&&!serialNumbers.length)
        throw new Error('该历史工单没有预留 SN，请手动指定本次整机 SN');
    }
    const operations:Record<string,()=>Promise<any>>={
      bom:()=>request(d.id?`/boms/${d.id}`:'/boms',d.id?'PUT':'POST',{code:d.code,productModel:d.productModel,revision:d.revision,calibrationRequired:d.calibrationRequired,
        slots:d.slots.map((slot:Row)=>({position:slot.position,materialCode:slot.materialCode,materialName:slot.materialName,materialSpec:slot.materialSpec,required:slot.required})),
        tests:d.tests,softwares:d.softwares,inspections:d.inspections}),
      bomCopy:()=>request(`/boms/${d.id}/revisions`,'POST',{revision:d.revision}),
      publish:()=>request(`/boms/${d.id}/publish`,'POST',{}),
      order:()=>request('/orders','POST',d.snMode==='SEQUENCE'?{bomId:d.bomId,quantity:d.quantity,snMode:d.snMode,snStart:d.snStart,serialNumbers:[]}:{bomId:d.bomId,quantity:d.quantity,snMode:d.snMode,serialNumbers:parseSerialNumbers(d.serialNumbers)}),repairOrder:()=>request('/repair-orders','POST',d),robot:()=>request('/robots','POST',d),
      component:()=>request('/component-receipts','POST',{...d,serialNumbers:parseSerialNumbers(d.serialNumbers)}),
      robotsBatch:()=>request('/robots/batch','POST',{orderId:d.orderId,quantity:d.quantity,serialNumbers:parseSerialNumbers(d.serialNumbers)}),
      bind:()=>request(`/robots/${id}/assemblies`,'POST',d),remove:()=>request(`/robots/${id}/assemblies/${d.assemblyId}/remove`,'POST',{reason:d.reason}),
      config:()=>request(`/robots/${id}/configurations`,'POST',d),test:()=>request(`/robots/${id}/tests`,'POST',d),
      inspection:()=>request(`/robots/${id}/inspections`,'POST',d),
      defect:()=>request(`/robots/${id}/defects`,'POST',d),close:()=>request(`/robots/${id}/defects/${d.defectId}/close`,'POST',{resolution:d.resolution}),
      release:()=>request(`/robots/${id}/release`,'POST',d),forceRelease:()=>request(`/robots/${id}/force-release`,'POST',{reason:d.reason}),clear:()=>request(`/components/${d.id}/clear`,'POST',{reason:d.reason}),
      user:()=>request('/users','POST',d),ack:()=>request(`/erp-events/${d.id}/ack`,'POST',{documentNo:d.documentNo}),
      password:()=>request('/auth/password','POST',d),
      repairClose:()=>request(`/repair-orders/${d.id}/close`,'POST',{resolution:d.resolution}),
    };
    const result=await operations[m.kind]!();
    modal.value=null;
    if(m.kind==='password') {logout();success.value='密码已修改，请重新登录';return;}
    await load();
    success.value=m.kind==='robot'?`整机已建立，分配 SN：${result.sn}`:m.kind==='robotsBatch'?`${result.orderNo} 已批量建档 ${result.created} 台`:m.kind==='order'?`${result.orderNo} 已创建，${result.snStart?`SN 范围 ${result.snStart} ～ ${result.snEnd}`:`已登记 ${result.serialCount} 个手动 SN`}`:m.kind==='forceRelease'?"已强制放行，整机已标记为强制放行":'已保存';
  });
}
async function upload(event:Event) {
  const input=event.target as HTMLInputElement, file=input.files?.[0];if(!file)return;
  await attempt(async()=>{
    if(file.size>10*1024*1024)throw new Error('单个附件不能超过10MB');
    const data=new FormData();data.append('file',file);
    await request(`/robots/${detail.value?.id}/attachments`,'POST',data);await load();success.value='附件已保存至 MySQL';
  });input.value='';
}
async function getFile(path:string,name:string) { await attempt(()=>download(path,name)); }
onMounted(async()=>{
  if(!hasToken())return;loading.value=true;
  try { user.value=await request('/auth/me');await load(); } catch(e:any) { logout();error.value=e.message; } finally { loading.value=false; }
});
</script>

<template>
  <div v-if="!user" class="login-shell">
    <section class="login-story"><div class="brand"><span class="brand-mark">R</span> ROBOT / MES</div><div><p class="eyebrow">HUMANOID PILOT FACTORY</p><h1>每一台机器人的<br>制造履历。</h1><p>连接装配、配置、标定与测试，<br>让试制过程有据可查。</p></div><span class="story-foot">装配追溯 · 配置管理 · 测试闭环</span></section>
    <main class="login-main"><form class="login-form" @submit.prevent="signIn"><p class="eyebrow">制造执行系统</p><h2>登录工作台</h2><p class="muted">使用管理员分配的账号登录</p><label for="username">账号</label><input id="username" v-model="login.username" autocomplete="username" required maxlength="60"><label for="password">密码</label><input id="password" v-model="login.password" type="password" autocomplete="current-password" required maxlength="72"><p v-if="error" role="alert" class="error">{{error}}</p><p v-if="success" role="status" class="success">{{success}}</p><button class="primary full" :disabled="busy||loading">{{busy?'正在登录…':'登录 MES'}}</button><p class="muted small">首次管理员账号：admin<br>初始密码见项目根目录 .env 文件。</p></form></main>
  </div>
  <div v-else class="app-shell">
    <aside class="sidebar"><div class="brand"><span class="brand-mark">R</span> ROBOT / MES</div><p class="sidebar-label">试制工厂</p><nav aria-label="主导航"><button v-for="item in visibleNav" :key="item[0]" :class="{active:page===item[0]}" @click="navigate(item[0]!)"><span>{{item[2]}}</span>{{item[1]}}</button></nav><div class="sidebar-bottom"><span class="online-dot"></span> 单工厂工作空间<br><small>人形机器人试制 · v1.0</small></div></aside>
    <div class="workspace"><header class="topbar"><span>制造管理 <span class="muted">/ {{title}}</span></span><div class="top-actions"><span>{{user.display_name}} · {{display(user.role)}}</span><button class="text-btn" @click="open('password','修改密码',{oldPassword:'',newPassword:''})">改密</button><button class="text-btn" @click="logout">退出</button></div></header>
      <main class="main"><div class="page-heading"><div><p class="eyebrow">{{detail?'ROBOT GENEALOGY':'MANUFACTURING EXECUTION'}}</p><h1>{{detail?detail.sn:title}}</h1><p class="muted">{{detail?`${detail.product_model} · ${detail.revision} · 装配/返修版本 ${detail.configuration_version}`:'从装配到放行，管理每一次试制。'}}</p></div><div class="actions"><button v-if="page==='boms'&&can('ENGINEER')" class="primary" @click="openBom">＋ 创建产品版本</button><button v-if="detail" @click="detail=null">返回列表</button><button v-if="detail" @click="getFile(`/robots/${detail.id}/report`,`${detail.sn}-履历.json`)">导出履历</button><button @click="attempt(load)" :disabled="busy">刷新</button></div></div>
      <div v-if="error" class="notice error" role="alert">{{error}}<button class="text-btn" @click="error=''">关闭</button></div><div v-if="success" class="notice success" role="status">{{success}}<button class="text-btn" @click="success=''">关闭</button></div><div v-if="busy" class="busy-bar" role="status">正在处理…</div>

      <template v-if="page==='dashboard'">
        <section class="hero"><div><p class="eyebrow">PRODUCTION OVERVIEW</p><h2>试制进度，一目了然</h2><p>以整机 SN 串联关键件、软件版本和测试记录。</p><button @click="navigate('robots')">查看整机履历 →</button><button v-if="can('ENGINEER')" @click="openBom">＋ 创建产品版本</button></div><div class="hero-number"><strong>{{dashboard.released||0}}<span> / {{dashboard.robots||0}}</span></strong><span>已放行 / 整机总数</span></div></section>
        <section class="metrics"><article v-for="metric in [['在制整机',(dashboard.robots||0)-(dashboard.released||0),'台'],['进行中工单',dashboard.orders||0,'单'],['待处理缺陷',dashboard.open_defects||0,'项'],['待同步事件',dashboard.pending_events||0,'条']]" :key="metric[0]"><p>{{metric[0]}}</p><strong>{{metric[1]}}</strong><span>{{metric[2]}}</span></article></section>
        <section class="panel"><div class="panel-heading"><h2>近期活动</h2><span class="muted small">业务操作自动留痕 · 时间以 UTC 存储</span></div><div class="table-wrap"><table><thead><tr><th>操作</th><th>对象</th><th>执行人</th><th>时间</th></tr></thead><tbody><tr v-for="r in dashboard.recent" :key="r.id"><td>{{r.action}}</td><td class="mono">{{r.entity}}</td><td>{{r.actor}}</td><td>{{format(r.created_at)}}</td></tr><tr v-if="!dashboard.recent?.length"><td colspan="4" class="empty">暂无操作记录</td></tr></tbody></table></div></section>
      </template>

      <section v-if="page==='robots'&&detailLoading" class="panel detail-loading" role="status"><p>正在加载整机履历…</p></section>
      <template v-if="page==='robots'&&!detail&&!detailLoading">
        <div class="toolbar"><input v-model="search" aria-label="搜索整机" placeholder="搜索 SN、工单、型号…"><button v-if="can('ENGINEER','OPERATOR')" class="primary" @click="openRobotCreation">＋ 按工单批量建档</button></div>
        <section class="panel"><div class="table-wrap"><table><thead><tr><th>整机 SN</th><th>产品 / 版本</th><th>工单</th><th>装配/返修版本</th><th>状态</th><th>未闭环缺陷</th><th></th></tr></thead><tbody><tr v-for="r in filtered(robots)" :key="r.id"><td class="mono strong">{{r.sn}}</td><td>{{r.product_model}}<small>{{r.revision}}</small></td><td class="mono">{{r.order_no}}</td><td>V{{r.configuration_version}}</td><td><span class="badge" :class="r.status">{{display(r.status)}}</span><span v-if="r.force_released" class="badge FORCE_RELEASED">强制放行</span></td><td>{{r.open_defects}}</td><td><button type="button" @click.stop.prevent="openRobot(Number(r.id))">打开履历 →</button></td></tr><tr v-if="!filtered(robots).length"><td colspan="7" class="empty">暂无整机，请先创建工单并建立整机档案。</td></tr></tbody></table></div></section>
      </template>

      <template v-if="page==='robots'&&detail">
        <section class="release-panel"><div><span class="badge" :class="detail.status">{{display(detail.status)}}</span><span v-if="detail.force_released" class="badge FORCE_RELEASED">强制放行</span><p v-if="detail.status==='RELEASED'">{{detail.force_released?'管理员强制放行，已跳过常规放行校验。':'当前产品已通过常规放行，操作记录已归档。'}}</p><template v-else><strong>放行检查</strong><ul v-if="detail.blockers.length"><li v-for="b in detail.blockers" :key="b">{{b}}</li></ul><p v-else class="success">已配置的软件版本、标定、测试和点检要求均已满足。</p></template></div><button v-if="can('OPERATOR')&&detail.status!=='RELEASED'" class="primary" :disabled="busy||detail.blockers.length>0" @click="open('release','放行确认',{note:''})">批准放行</button><button v-if="can('ADMIN')&&detail.status!=='RELEASED'" class="force-release-button" :disabled="busy" @click="open('forceRelease','管理员强制放行',{reason:''})">管员强制放行</button></section>
        <section class="panel"><div class="panel-heading"><h2>关键件装配</h2><button v-if="can('ENGINEER','OPERATOR')&&detail.status!=='RELEASED'" @click="open('bind','扫码绑定组件',{position:detail.slots[0]?.position,componentId:availableComponents(detail.slots[0]?.position||'')[0]?.id})">＋ 扫码装配</button></div><div class="table-wrap"><table><thead><tr><th>安装位置</th><th>要求物料</th><th>当前组件 SN</th><th>当前组件批次</th><th>硬件版本</th><th></th></tr></thead><tbody><tr v-for="slot in detail.slots" :key="slot.id"><td>{{slot.position}} <span v-if="slot.required" class="muted small">必装</span></td><td><span>{{slot.material_name||slot.material_code}}</span><small class="mono">{{slot.material_code}}</small></td><td class="mono">{{assemblyAt(slot.position)?.component_sn|| (assemblyAt(slot.position)?'非序列件':'—')}}</td><td class="mono">{{assemblyAt(slot.position)?.batch_no|| (assemblyAt(slot.position)?'历史批次未登记':'—')}}</td><td>{{assemblyAt(slot.position)?.hardware_revision||'—'}}</td><td><button v-if="can('ENGINEER','OPERATOR')&&detail.status!=='RELEASED'&&assemblyAt(slot.position)" @click="openRemoveAssembly(slot.position)">拆除</button></td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>软件与标定记录</h2><button v-if="can('ENGINEER')&&detail.status!=='RELEASED'&&shouldShowConfigurationButton()" @click="openConfiguration">＋ 添加记录</button></div><p class="panel-note">已预设的软件部位和勾选的标定要求须完成记录；未要求标定时无需记录。记录本身不改变配置版本。</p><div class="table-wrap"><table><thead><tr><th>类别</th><th>名称 / 部位</th><th>版本 / 参数</th><th>变更后需重标</th><th>执行人</th><th>时间</th></tr></thead><tbody><tr v-for="r in detail.configurations" :key="r.id"><td>{{display(r.kind)}}</td><td>{{r.name}}</td><td class="wrap mono">{{r.config_value}}</td><td>{{r.kind==='CALIBRATION'?(r.requires_recalibration?'是':'否'):'—'}}</td><td>{{r.actor}}</td><td>{{format(r.created_at)}}</td></tr><tr v-if="!detail.configurations.length"><td colspan="6" class="empty">{{detail.software_specs.length||detail.calibration_required?'尚未记录软件版本或标定':'未配置软件版本或标定要求；无需添加记录'}}</td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>测试记录</h2><button v-if="can('ENGINEER','OPERATOR')&&detail.status!=='RELEASED'&&detail.specs.length" @click="testModal">＋ 录入测量值</button></div><div class="table-wrap"><table><thead><tr><th>测试项</th><th>测量值</th><th>判定范围</th><th>结果</th><th>装配/返修版本</th><th>时间</th></tr></thead><tbody><tr v-for="r in detail.tests" :key="r.id"><td>{{r.name}}</td><td>{{r.measured_value}} {{r.unit}}</td><td>{{r.lower_limit}} ～ {{r.upper_limit}} {{r.unit}}</td><td><span class="badge" :class="r.passed?'RELEASED':'QUARANTINE'">{{r.passed?'通过':'不通过'}}</span><small v-if="r.configuration_version!==detail.configuration_version">历史版本，不能用于当前放行</small></td><td>V{{r.configuration_version}}</td><td>{{format(r.created_at)}}</td></tr><tr v-if="!detail.specs.length"><td colspan="6" class="empty">当前产品版本未配置测试标准（选填）。</td></tr><tr v-else-if="!detail.tests.length"><td colspan="6" class="empty">尚无测试记录。</td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>产品放行点检</h2><button v-if="can('ENGINEER','OPERATOR')&&detail.status!=='RELEASED'&&detail.inspection_specs.length" @click="openInspection">＋ 记录点检结果</button></div><p class="panel-note">点检标准可在产品版本中选填；已配置的点检项须在当前装配/返修版本下记录并合格。</p><div class="table-wrap"><table><thead><tr><th>点检项</th><th>标准</th><th>结果</th><th>备注</th><th>检验人</th><th>时间</th></tr></thead><tbody><tr v-for="r in detail.inspections" :key="r.id"><td>{{r.name}}</td><td class="wrap">{{r.standard}}</td><td><span class="badge" :class="r.passed?'RELEASED':'QUARANTINE'">{{r.passed?'合格':'不合格'}}</span><small v-if="r.configuration_version!==detail.configuration_version">历史版本，需重新点检</small></td><td>{{r.note||'—'}}</td><td>{{r.actor}}</td><td>{{format(r.created_at)}}</td></tr><tr v-if="!detail.inspection_specs.length"><td colspan="6" class="empty">当前产品版本未配置点检标准（选填）。</td></tr><tr v-else-if="!detail.inspections.length"><td colspan="6" class="empty">尚无点检记录</td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>缺陷</h2><button v-if="can('ENGINEER','OPERATOR')" @click="open('defect',detail.status==='RELEASED'?'登记缺陷并撤销当前放行':'登记缺陷',{description:''})">＋ 登记缺陷</button></div><div class="table-wrap"><table><thead><tr><th>问题描述</th><th>状态</th><th>处理措施</th><th>登记人</th><th></th></tr></thead><tbody><tr v-for="r in detail.defects" :key="r.id"><td class="wrap">{{r.description}}</td><td><span class="badge" :class="r.status">{{display(r.status)}}</span></td><td class="wrap">{{r.resolution||'待处理'}}</td><td>{{r.opened_by}}</td><td><button v-if="r.status==='OPEN'&&can('ENGINEER','OPERATOR')" @click="open('close','返修完成并要求重新标定、复测',{defectId:r.id,resolution:''})">关闭缺陷</button></td></tr><tr v-if="!detail.defects.length"><td colspan="5" class="empty">暂无缺陷记录</td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>返修履历</h2><span class="muted small">保留所有返修工单及换件记录</span></div><p v-if="!detail.repair_orders.length" class="empty">暂无返修记录</p><article v-for="r in detail.repair_orders" :key="r.id" class="repair-history-entry"><div class="panel-heading"><div><h3>{{r.order_no}} · {{r.description}}</h3><span class="muted small">登记：{{r.created_by||'—'}} · {{format(r.created_at)}}；完工：{{r.closed_by||'—'}} · {{r.closed_at?format(r.closed_at):'未完工'}}</span></div><span class="badge" :class="r.status">{{display(r.status)}}</span></div><p v-if="r.resolution" class="panel-note">处理结论：{{r.resolution}}</p><div v-if="r.parts?.length" class="table-wrap"><table><thead><tr><th>更换位置</th><th>换出件批次号</th><th>换入件批次号</th><th>更换时间</th><th>执行人</th></tr></thead><tbody><tr v-for="part in r.parts" :key="part.id"><td>{{part.position}}</td><td class="mono">{{part.replaced_component_id?(part.replaced_batch_no||'未登记'):'无旧件'}}</td><td class="mono">{{part.batch_no||'未登记'}}</td><td>{{part.replaced_at?format(part.replaced_at):'—'}}</td><td>{{part.replaced_by||'—'}}</td></tr></tbody></table></div><p v-else class="muted small">本次返修未更换零件。</p></article></section>
        <section class="panel"><div class="panel-heading"><h2>附件档案</h2><label v-if="can('ENGINEER','OPERATOR')&&detail.status!=='RELEASED'" class="button file-button">上传附件<input type="file" :disabled="busy" @change="upload" aria-label="上传测试或标定附件"></label></div><p class="panel-note">测试日志、曲线、照片、标定文件；单文件最多10MB，保存文件校验值。</p><div class="table-wrap"><table><thead><tr><th>文件</th><th>大小</th><th>SHA-256</th><th>上传人</th><th></th></tr></thead><tbody><tr v-for="r in detail.attachments" :key="r.id"><td>{{r.filename}}</td><td>{{(r.byte_size/1024).toFixed(1)}} KB</td><td class="hash mono" :title="r.sha256">{{r.sha256}}</td><td>{{r.uploaded_by}}</td><td><button @click="getFile(`/attachments/${r.id}`,r.filename)">下载</button></td></tr><tr v-if="!detail.attachments.length"><td colspan="5" class="empty">暂无附件</td></tr></tbody></table></div></section>
        <details class="panel history"><summary>查看拆装历史与放行记录</summary><div v-for="r in detail.assemblies" :key="`a${r.id}`" class="history-row"><span>{{r.position}}</span><span>SN：{{r.component_sn||'非序列件'}}</span><span>批次：{{r.batch_no||'未登记'}}</span><span>{{format(r.installed_at)}} → {{r.removed_at?format(r.removed_at):'当前安装'}}</span><span>{{r.remove_reason||r.installed_by}}</span></div><div v-for="r in detail.releases" :key="`r${r.id}`" class="history-row"><span>放行 · V{{r.configuration_version}} <b v-if="r.forced" class="force-release-label">强制放行</b></span><span>{{r.approved_by}} · {{format(r.created_at)}}</span><span>{{r.note}}</span></div></details>
      </template>

      <template v-if="page==='orders'">
        <div class="toolbar"><input v-model="search" aria-label="搜索工单" placeholder="搜索工单、产品…"><button v-if="can('ENGINEER')" class="primary" @click="openProductionOrder">＋ 新建工单</button></div><section class="panel"><div class="table-wrap"><table><thead><tr><th>工单号</th><th>产品 / 版本</th><th>计划数量</th><th>已建档</th><th>已放行</th><th>SN 计划</th><th>状态</th><th>操作</th></tr></thead><tbody><tr v-for="r in filtered(orders)" :key="r.id"><td class="mono strong">{{r.order_no}}</td><td>{{r.product_model}} · {{r.revision}}</td><td>{{r.quantity}}</td><td>{{r.built_quantity}}</td><td>{{r.released_quantity}}</td><td><span v-if="r.sn_mode==='SEQUENCE'" class="mono">{{r.sn_start}} ～ {{r.sn_end}}</span><span v-else-if="r.serial_count" class="mono">手动录入 {{r.serial_count}} 个</span><span v-else>历史工单未规划</span><small v-if="r.serial_count">已分配 {{r.serials_used}} / {{r.serial_count}}</small><button v-if="r.serial_count" @click="showOrderSerials(r.id)">查看清单</button></td><td><span class="badge" :class="r.status">{{display(r.status)}}</span></td><td><button v-if="r.status==='OPEN'&&can('ENGINEER')" :disabled="busy" @click="setOrderState(r.id,'pause')">暂停</button><button v-if="r.status==='PAUSED'&&can('ENGINEER')" :disabled="busy" @click="setOrderState(r.id,'resume')">恢复</button></td></tr><tr v-if="!filtered(orders).length"><td colspan="8" class="empty">暂无工单，请先发布一个产品与工艺版本。</td></tr></tbody></table></div></section>
      </template>

      <template v-if="page==='repairs'">
        <div class="toolbar"><input v-model="search" aria-label="搜索返修工单" placeholder="搜索返修单、整机 SN、问题…"><button v-if="can('ENGINEER','OPERATOR')" class="primary" @click="openRepairOrder">＋ 新建返修工单</button></div>
        <section class="panel"><div class="table-wrap"><table><thead><tr><th>返修单号</th><th>整机 SN / 生产工单</th><th>关联缺陷</th><th>故障现象</th><th>换件位置 / 物料</th><th>换下 SN</th><th>换下批次</th><th>换入 SN</th><th>换入批次</th><th>状态</th><th>处理结论</th><th>登记人</th><th>操作</th></tr></thead><tbody><tr v-for="r in filtered(repairOrders)" :key="r.id"><td class="mono strong">{{r.order_no}}</td><td class="mono">{{r.robot_sn}}<small>{{r.production_order_no}}</small></td><td>{{r.defect_description||'—'}}</td><td class="wrap">{{r.description}}</td><td class="wrap"><span v-if="!r.parts?.length">—</span><span v-for="p in r.parts" :key="p.id">{{p.position}} · {{p.material_code}}<small>{{display(p.state||'RESERVED')}}</small></span></td><td class="mono"><span v-if="!r.parts?.length">—</span><span v-for="p in r.parts" :key="p.id">{{p.replaced_component_id?(p.replaced_sn||'非序列件'):'—'}}</span></td><td class="mono"><span v-if="!r.parts?.length">—</span><span v-for="p in r.parts" :key="p.id">{{p.replaced_component_id?(p.replaced_batch_no||'未登记'):'—'}}</span></td><td class="mono"><span v-if="!r.parts?.length">—</span><span v-for="p in r.parts" :key="p.id">{{p.sn||'非序列件'}}</span></td><td class="mono"><span v-if="!r.parts?.length">—</span><span v-for="p in r.parts" :key="p.id">{{p.batch_no||'未登记'}}</span></td><td><span class="badge" :class="r.status">{{display(r.status)}}</span></td><td class="wrap">{{r.resolution||'待处理'}}</td><td>{{r.created_by}}</td><td><button v-if="r.status==='OPEN'&&can('ENGINEER','OPERATOR')" :disabled="busy" @click="setRepairState(r.id,'pause')">暂停</button><button v-if="r.status==='PAUSED'&&can('ENGINEER','OPERATOR')" :disabled="busy" @click="setRepairState(r.id,'resume')">恢复</button><button v-if="r.status==='OPEN'&&can('ENGINEER','OPERATOR')" @click="open('repairClose','关闭返修工单',{id:r.id,resolution:''})">返修完成</button></td></tr><tr v-if="!filtered(repairOrders).length"><td colspan="13" class="empty">暂无返修工单</td></tr></tbody></table></div></section>
      </template>

      <template v-if="page==='boms'">
        <div class="toolbar"><input v-model="search" aria-label="搜索产品" placeholder="搜索产品、BOM、版本…"></div><div class="bom-grid"><section v-for="b in filtered(boms)" :key="b.id" class="panel bom-card"><div class="panel-heading"><div><h2>{{b.product_model}}</h2><span class="muted mono small">{{b.code}} / {{b.revision}}</span></div><span class="badge" :class="b.status">{{display(b.status)}}</span></div><h3>装配位置</h3><div v-for="slot in b.slots" :key="slot.id" class="bom-row"><span>{{slot.position}} <small>{{slot.required?'必装':'可选'}}</small></span><span>{{slot.material_name||slot.material_code}} <small>{{slot.material_spec}}</small><code>{{slot.material_code}}</code></span></div><h3>软件版本部位（{{b.softwares.length||0}}）</h3><div v-for="spec in b.softwares" :key="spec.id" class="bom-row"><span>{{spec.position}}</span><span>{{spec.name}}</span></div><div v-if="!b.softwares.length" class="muted small">未配置软件版本项</div><h3>标定要求</h3><div class="muted small">{{b.calibration_required?'放行前必须完成标定':'无需标定'}}</div><h3>测试标准</h3><div v-for="spec in b.tests" :key="spec.id" class="bom-row"><span>{{spec.name}} <small>{{spec.required?'必测':'可选'}}</small></span><span>{{spec.lower_limit}} ～ {{spec.upper_limit}} {{spec.unit}}</span></div><h3>放行点检标准</h3><div v-for="spec in b.inspections" :key="spec.id" class="bom-row"><span>{{spec.name}}</span><span>{{spec.standard}}</span></div><button v-if="b.status==='DRAFT'&&can('ENGINEER')" @click="editBom(b)">编辑草稿</button><button v-if="b.status==='DRAFT'&&can('ENGINEER')" class="primary" @click="open('publish','发布并冻结工艺版本',{id:b.id})">发布版本</button><button v-if="b.status==='RELEASED'&&can('ENGINEER')" @click="copyBom(b)">复制为新版本</button></section><div v-if="!filtered(boms).length" class="empty">暂无产品版本</div></div>
      </template>

      <template v-if="page==='components'">
        <div class="toolbar"><input v-model="search" aria-label="搜索组件" placeholder="搜索 SN、批次、物料编码…"><button v-if="can('ENGINEER','OPERATOR')" class="primary" @click="open('component','组件批次入库',{materialCode:'',materialName:'',materialSpec:'',lookupCode:'',materialLookupError:'',batchNo:'',hardwareRevision:'',quantity:1,requiresSerial:false,serialNumbers:''})">＋ 组件批次入库</button></div><section class="panel"><div class="table-wrap"><table><thead><tr><th>物料 / 核心件</th><th>批次</th><th>组件 SN</th><th>硬件版本（选填）</th><th>库存状态</th><th></th></tr></thead><tbody><tr v-for="r in filtered(components)" :key="r.id"><td class="mono">{{r.material_code}}<small>{{r.requires_serial?'核心件（SN必填）':'非核心件'}}</small></td><td class="mono">{{r.batch_no||'历史批次未登记'}}</td><td class="mono strong">{{r.sn||'批次件，无SN'}}</td><td>{{r.hardware_revision||'未登记'}}</td><td><span class="badge" :class="r.state">{{display(r.state)}}</span></td><td><button v-if="r.state==='QUARANTINE'&&can('OPERATOR')" @click="open('clear','组件检验合格后恢复可用',{id:r.id,reason:''})">检验放行</button></td></tr><tr v-if="!filtered(components).length"><td colspan="6" class="empty">暂无组件批次，请先入库。</td></tr></tbody></table></div></section>
      </template>

      <template v-if="page==='erp'">
        <div class="notice info">这里保存放行及撤销放行产生的待同步事件。当前提供事件查询和人工单据回执，尚未连接实际 ERP。</div><section class="panel"><div class="table-wrap"><table><thead><tr><th>事件类型</th><th>业务内容</th><th>状态</th><th>ERP单据号</th><th></th></tr></thead><tbody><tr v-for="r in events" :key="r.id"><td>{{r.event_type}}<small class="mono">{{r.event_id}}</small></td><td class="wrap mono">{{r.payload}}</td><td><span class="badge" :class="r.state">{{display(r.state)}}</span></td><td>{{r.external_document_no||'—'}}</td><td><button v-if="r.state==='PENDING'" @click="open('ack','人工登记 ERP 已处理单据',{id:r.id,documentNo:''})">登记回执</button></td></tr><tr v-if="!events.length"><td colspan="5" class="empty">整机放行后将生成待同步事件。</td></tr></tbody></table></div></section>
      </template>

      <template v-if="page==='audit'">
        <section class="panel"><div class="table-wrap"><table><thead><tr><th>ID</th><th>操作人</th><th>动作</th><th>对象</th><th>详情</th><th>时间</th></tr></thead><tbody><tr v-for="r in audit.items" :key="r.id"><td>{{r.id}}</td><td>{{r.actor}}</td><td>{{r.action}}</td><td>{{r.entity}}</td><td class="wrap mono">{{r.details}}</td><td>{{format(r.created_at)}}</td></tr><tr v-if="!audit.items.length"><td colspan="6" class="empty">暂无审计记录</td></tr></tbody></table></div></section><div class="pagination"><button :disabled="auditPage<=1||busy" @click="auditPage--;attempt(load)">上一页</button><span>第 {{auditPage}} 页 · 共 {{audit.total}} 条</span><button :disabled="auditPage*50>=audit.total||busy" @click="auditPage++;attempt(load)">下一页</button></div>
      </template>

      <template v-if="page==='users'">
        <div class="toolbar"><span class="muted">按岗位分配操作权限</span><button class="primary" @click="open('user','创建账号',{username:'',displayName:'',password:'',role:'OPERATOR'})">＋ 创建账号</button></div><section class="panel"><div class="table-wrap"><table><thead><tr><th>账号</th><th>姓名</th><th>角色</th><th>状态</th></tr></thead><tbody><tr v-for="r in users" :key="r.id"><td class="mono">{{r.username}}</td><td>{{r.display_name}}</td><td>{{display(r.role)}}</td><td>{{r.enabled?'启用':'停用'}}</td></tr></tbody></table></div></section>
      </template>
      <footer class="page-footer">ROBOT / MES · 试制过程管理 <span>所有测试判定与放行校验均由后端执行</span></footer>
      </main>
    </div>
  </div>

  <div v-if="modal" class="modal-backdrop" @click.self="!busy&&(modal=null)" @keydown.esc="closeModalOnEscape"><section class="modal" :class="{wide:['bom','repairOrder','orderSerials'].includes(modal.kind)}" role="dialog" aria-modal="true" aria-labelledby="modal-title"><div class="panel-heading"><h2 id="modal-title">{{modal.title}}</h2><button type="button" :disabled="busy" @click="modal=null" aria-label="关闭对话框">×</button></div><form @submit.prevent="save">
    <template v-if="modal.kind==='bom'"><div class="form-grid"><label>产品型号<input v-model="modal.data.productModel" required maxlength="80"></label><label>BOM编码<input v-model="modal.data.code" :readonly="!!modal.data.id" required maxlength="60"></label><label>版本<input v-model="modal.data.revision" :readonly="!!modal.data.id" required maxlength="40" placeholder="例如 A.1"></label></div><h3>装配位置</h3><div v-for="(slot,i) in modal.data.slots" :key="i" class="editor-row bom-slot-row"><input v-model="slot.position" aria-label="安装位置" placeholder="安装位置" required maxlength="80"><MaterialSearchSelect :id="`bom-material-${i}`" v-model="slot.materialCode" aria-label="物料编码" placeholder="输入物料编码、名称或规格型号搜索" :required="true" @input="clearMaterialDetails(slot)" @select="selectMaterial(slot,$event)" @blur="lookupMaterial(slot)"/><input v-model="slot.materialName" aria-label="物料名称" placeholder="输入有效物料编码后自动填充" maxlength="120" readonly><input v-model="slot.materialSpec" aria-label="规格型号" placeholder="规格型号自动填充" maxlength="1000" readonly><label class="check"><input v-model="slot.required" type="checkbox">必装</label><button type="button" :disabled="modal.data.slots.length<=1" @click="modal.data.slots.splice(i,1)">移除</button><p v-if="slot.materialLookupError" class="error small">{{slot.materialLookupError}}</p></div><button type="button" @click="modal.data.slots.push({position:'',materialName:'',materialSpec:'',materialCode:'',required:true})">＋ 添加位置</button><h3>软件版本部位（选填）</h3><p class="muted small">只需预设需要记录软件版本的部位和软件名称；整机履历中再记录实际版本。</p><div v-for="(spec,i) in modal.data.softwares" :key="i" class="editor-row"><input v-model="spec.position" aria-label="软件部位" placeholder="部位，例如主控制器" required maxlength="80"><input v-model="spec.name" aria-label="软件名称" placeholder="软件名称" required maxlength="100"><button type="button" @click="modal.data.softwares.splice(i,1)">移除</button></div><button type="button" @click="modal.data.softwares.push({position:'',name:''})">＋ 添加软件部位</button><h3>产品标定要求</h3><label class="check"><input v-model="modal.data.calibrationRequired" type="checkbox">放行前必须完成标定</label><p class="muted small">勾选后，每台整机放行前都必须有标定记录；未勾选则无需录入标定。</p><h3>测试标准（选填）</h3><div v-for="(spec,i) in modal.data.tests" :key="i" class="spec-editor"><div class="form-grid"><label>测试编码<input v-model="spec.code" required maxlength="60"></label><label>名称<input v-model="spec.name" required maxlength="100"></label><label>单位<input v-model="spec.unit" required maxlength="30"></label><label>下限<input v-model.number="spec.lowerLimit" type="number" step="0.000001" required></label><label>上限<input v-model.number="spec.upperLimit" type="number" step="0.000001" required></label><label class="check"><input v-model="spec.required" type="checkbox">必测</label></div><button type="button" @click="modal.data.tests.splice(i,1)">移除此测试项</button></div><button type="button" @click="modal.data.tests.push({code:'',name:'',unit:'',lowerLimit:0,upperLimit:1,required:true})">＋ 添加测试项</button><h3>产品放行点检标准（选填）</h3><div v-for="(spec,i) in modal.data.inspections" :key="i" class="spec-editor"><div class="form-grid"><label>点检编码<input v-model="spec.code" required maxlength="60"></label><label>点检项名称<input v-model="spec.name" required maxlength="100"></label><label>判定标准<input v-model="spec.standard" required maxlength="1000"></label></div><button type="button" @click="modal.data.inspections.splice(i,1)">移除此点检项</button></div><button type="button" @click="modal.data.inspections.push({code:'',name:'',standard:''})">＋ 添加点检项</button></template>
    <template v-if="modal.kind==='bomCopy'"><p>复制 {{modal.data.productModel}} / {{modal.data.sourceRevision}}。新版本继承当前装配位置、软件部位、标定要求和测试/点检标准，保存后为草稿；修改草稿不会影响已发布版本或现有工单。</p><label>新版本号<input v-model="modal.data.revision" required maxlength="40"></label></template>
    <template v-if="modal.kind==='publish'"><p>发布后，此版本的装配位置和测试标准固定。变更请创建新版本，并用于新工单。</p></template>
    <template v-if="modal.kind==='order'"><label>已发布产品版本<select v-model="modal.data.bomId" required><option v-for="b in boms.filter(b=>b.status==='RELEASED')" :key="b.id" :value="b.id">{{b.product_model}} / {{b.revision}}</option></select></label><label>计划数量<input v-model.number="modal.data.quantity" type="number" min="1" max="10000" required></label><label>SN 规划方式<select v-model="modal.data.snMode"><option value="SEQUENCE">半自动：起始 SN + 数量</option><option value="MANUAL">全手动：逐个录入</option></select></label><template v-if="modal.data.snMode==='SEQUENCE'"><label>起始 SN<input v-model.trim="modal.data.snStart" required maxlength="80" placeholder="例如 s001"></label><p class="muted small">起始 SN 必须以数字结尾；系统按计划数量连续递增并保留数字位数。预计范围：{{orderSerialPreview()||'请输入有效起始 SN 和数量'}}</p></template><template v-else><label>SN 清单（每行一个，也可用逗号分隔）<textarea v-model="modal.data.serialNumbers" required maxlength="820000" rows="8" placeholder="S001&#10;S002&#10;S003"></textarea></label><p class="muted small">手动录入数量必须与计划数量完全一致。两种方式都会检查重复 SN，并拒绝数据库中已有或其他工单已预留的 SN。</p></template><p class="muted small">生产工单号由系统自动生成，序号至少 5 位，格式为 WO-00001、WO-00002…，与返修工单分别编号。</p></template>
    <template v-if="modal.kind==='repairOrder'"><p class="muted small">返修工单号由系统自动生成，序号至少 5 位，格式为 RW-00001、RW-00002…，独立于生产工单递增。</p><label for="repair-robot">关联整机</label><SearchableSelect id="repair-robot" v-model="modal.data.robotId" :options="repairRobotOptions" :disabled="busy" placeholder="下拉选择或输入 SN / 产品名称搜索" required @change="changeRepairRobot"/><p class="muted small">可下拉选择，或输入整机 SN、产品名称搜索。</p><label>关联未关闭缺陷（选填）<select v-model="modal.data.defectId"><option :value="null">不关联现有缺陷</option><option v-for="d in repairDefectOptions()" :key="d.id" :value="d.id">{{d.description}}</option></select></label><label>故障现象 / 返修内容<textarea v-model="modal.data.description" required maxlength="1000" rows="4"></textarea></label><h3>返修换件（可选）</h3><div v-for="(part,i) in modal.data.parts" :key="i" class="repair-part-row"><label>换件位置<select v-model="part.position" required @change="part.componentId=null"><option value="" disabled>请选择安装位置</option><option v-for="slot in repairRobotSlots()" :key="slot.id" :value="slot.position">{{slot.position}} / {{slot.material_name||slot.material_code}}</option></select></label><label>可用库存（SN / 批次）<select v-model.number="part.componentId" required><option :value="null" disabled>{{repairPartOptions(part.position).length?'请选择库存组件':'该位置暂无可用库存'}}</option><option v-for="component in repairPartOptions(part.position)" :key="component.id" :value="component.id">{{componentLabel(component)}}</option></select></label><button type="button" @click="modal.data.parts.splice(i,1)">移除</button><p v-if="repairPartComponent(part)" class="muted small">已选换件：SN：{{repairPartComponent(part)?.sn||'无'}}；批次：{{repairPartComponent(part)?.batch_no||'未登记'}}。</p></div><button type="button" :disabled="!repairRobotSlots().length" @click="addRepairPart">＋ 添加换件</button><p v-if="!repairRobotSlots().length" class="error small">当前整机未加载可换件位置，请重新选择整机后重试。</p><p class="muted small">库存选项会明确显示组件 SN 和批次号；如无可用库存，请先完成组件批次入库。选中库存后会为本返修单预留，完工时自动写入该整机的装配履历，旧件进入待检。</p></template>
    <template v-if="modal.kind==='robotsBatch'"><label>生产工单<select v-model="modal.data.orderId" required @change="modal.data.quantity=1;modal.data.serialNumbers=''"><option v-for="o in orders.filter(o=>o.status==='OPEN'&&Number(o.built_quantity)<Number(o.quantity))" :key="o.id" :value="o.id">{{o.order_no}} / {{o.product_model}}</option></select></label><p v-if="selectedRobotOrder()" class="muted small">工单总数：{{selectedRobotOrder()?.quantity}} 台；已建档：{{selectedRobotOrder()?.built_quantity}} 台；剩余可建档：{{remainingRobotQuantity()}} 台{{selectedRobotOrder()?.serial_count?`；可分配 SN：${Number(selectedRobotOrder()?.serial_count)-Number(selectedRobotOrder()?.serials_used)}`:''}}。</p><label>本次建档数量<input v-model.number="modal.data.quantity" type="number" min="1" :max="remainingRobotQuantity()" required></label><label>手动指定 SN（选填，可按换行或逗号分隔）<textarea v-model="modal.data.serialNumbers" :required="!selectedRobotOrder()?.serial_count" maxlength="820000" rows="5" placeholder="留空则按工单顺序自动分配；如手动填写，数量须与本次建档数量一致"></textarea></label><p v-if="selectedRobotOrder()?.serial_count" class="muted small">留空时按工单顺序分配下一个可用 SN；手动指定时，SN 必须属于该工单预留清单且尚未分配。每个 SN 只能建档一次。</p><p v-else class="muted small">该历史工单没有预留 SN，需逐个手动填写本次建档的 SN；系统会校验重复和已占用号码。</p></template>
    <template v-if="modal.kind==='orderSerials'"><p class="muted small">SN 按工单预留；已建档的号码不可再次分配。</p><label>计划清单<textarea readonly rows="18" :value="modal.data.serials.map((serial:Row)=>`${serial.sn}${serial.assigned?'    已分配':''}`).join('\n')"></textarea></label></template>
    <template v-if="modal.kind==='component'"><label>物料编码<MaterialSearchSelect id="component-material-code" v-model="modal.data.materialCode" aria-label="物料编码" placeholder="输入物料编码、名称或规格型号搜索" :required="true" @input="clearMaterialDetails(modal.data)" @select="selectMaterial(modal.data,$event)" @blur="lookupMaterial(modal.data)"/></label><label>物料名称<input v-model="modal.data.materialName" aria-label="物料名称" placeholder="选择物料后自动填充" readonly></label><label>规格型号<input v-model="modal.data.materialSpec" aria-label="规格型号" placeholder="选择物料后自动填充" readonly></label><p v-if="modal.data.materialLookupError" class="error small">{{modal.data.materialLookupError}}</p><label>供应商批次号<input v-model="modal.data.batchNo" required maxlength="80"></label><p class="muted small">硬件版本为选填项，只记录组件自身的硬件修订号，不是整机 BOM 版本，也不会限制装配。</p><label>硬件版本（选填）<input v-model="modal.data.hardwareRevision" maxlength="40" placeholder="如 V1.0；没有可留空"></label><label>入库数量<input v-model.number="modal.data.quantity" type="number" min="1" max="1000" required></label><label class="check"><input v-model="modal.data.requiresSerial" type="checkbox">核心零部件（每件必须有 SN）</label><label>SN 清单（每行一个）<textarea v-model="modal.data.serialNumbers" :required="modal.data.requiresSerial" rows="4" placeholder="核心件按入库数量逐件填写；非核心件可留空"></textarea></label><p class="muted small">核心件属性按物料编码固定；非核心件 SN 可选，但填写时须与入库数量一致。每件库存记录保留批次号。</p></template>
    <template v-if="modal.kind==='bind'"><label>安装位置<select v-model="modal.data.position" required @change="modal.data.componentId=availableComponents(modal.data.position)[0]?.id"><option v-for="s in detail?.slots" :key="s.id" :value="s.position">{{s.position}} / {{s.material_name||s.material_code}}</option></select></label><label>选择可用组件<select v-model.number="modal.data.componentId" required><option v-for="c in availableComponents(modal.data.position)" :key="c.id" :value="c.id">{{componentLabel(c)}}</option></select></label><p class="muted small">后端会校验物料、安装位置和库存状态。非核心件可按批次装配，核心件必须有 SN。</p></template>
    <template v-if="['remove','clear'].includes(modal.kind)"><label>原因 / 检验结论<textarea v-model="modal.data.reason" required maxlength="500" rows="4"></textarea></label><p v-if="modal.kind==='remove'" class="muted small">拆下的组件进入待检状态，当前整机需要重新标定和测试。</p></template>
    <template v-if="modal.kind==='config'"><label>类别<select v-model="modal.data.kind"><option v-if="detail?.software_specs.length" value="SOFTWARE">软件版本</option><option value="CALIBRATION">标定</option></select></label><template v-if="modal.data.kind==='SOFTWARE'"><label>软件部位<select v-model="modal.data.softwareSpecId" required><option v-for="spec in detail?.software_specs" :key="spec.id" :value="spec.id">{{spec.position}} / {{spec.name}}</option></select></label><label>实际软件版本 / 参数<textarea v-model="modal.data.value" required maxlength="10000" rows="4" placeholder="例如 v1.2.3 / 构建号 / 文件校验值"></textarea></label><p class="muted small">名称来自产品版本预设；同一软件部位可保留多次版本变更记录。</p></template><template v-else><label>标定名称<input v-model="modal.data.name" required maxlength="100" placeholder="例如：关节零位标定"></label><label>标定参数或文件校验值<textarea v-model="modal.data.value" required maxlength="10000" rows="4"></textarea></label><label class="check"><input v-model="modal.data.recalibrateOnChange" type="checkbox">装配或返修后要求重新标定</label><p class="muted small">可在装配前提前标定；仅勾选此项时，之后发生装配或返修才会要求重新标定。</p></template></template>
    <template v-if="modal.kind==='inspection'"><label>点检项<select v-model="modal.data.specId" required><option v-for="spec in detail?.inspection_specs" :key="spec.id" :value="spec.id">{{spec.name}} / {{spec.standard}}</option></select></label><label>检验结果<select v-model="modal.data.passed"><option :value="true">合格</option><option :value="false">不合格</option></select></label><label>备注<textarea v-model="modal.data.note" maxlength="1000" rows="3" placeholder="选填"></textarea></label><p class="muted small">每项点检必须在当前装配/返修版本下记录且合格；再次点检以最新结果为准。</p></template>
    <template v-if="modal.kind==='test'"><label>测试项<select v-model="modal.data.specId" required><option v-for="s in detail?.specs" :key="s.id" :value="s.id">{{s.name}}（{{s.lower_limit}} ～ {{s.upper_limit}} {{s.unit}}）</option></select></label><label>测量值<input v-model.number="modal.data.measuredValue" type="number" step="0.000001" required></label><p class="muted small">系统按已发布上下限自动判定；同一配置下以该项最新一次结果参与放行。</p></template>
    <template v-if="modal.kind==='defect'"><label>故障现象<textarea v-model="modal.data.description" required maxlength="1000" rows="4"></textarea></label><p v-if="detail?.status==='RELEASED'" class="error">登记后整机恢复试制状态，原放行记录保留，并产生待同步的 HOLD 事件。</p></template>
    <template v-if="modal.kind==='close'"><label>根因、处理措施与换件说明<textarea v-model="modal.data.resolution" required maxlength="1000" rows="5"></textarea></label></template>
    <template v-if="modal.kind==='repairClose'"><label>根因、处理措施与返修结论<textarea v-model="modal.data.resolution" required maxlength="1000" rows="5"></textarea></label><p class="muted small">关闭后整机返修版本递增，旧版本测试和点检结果不再用于放行。</p></template>
    <template v-if="modal.kind==='forceRelease'"><p class="error">强制放行会跳过装配、测试、点检、缺陷和返修工单校验，请确认责任后填写理由。</p><label>强制放行理由<textarea v-model="modal.data.reason" required maxlength="1000" rows="5" placeholder="请填写明确的放行依据、责任人或临时措施"></textarea></label></template>
    <template v-if="modal.kind==='release'"><label>放行说明<textarea v-model="modal.data.note" required maxlength="1000" rows="4"></textarea></label><p class="muted small">后端会再次校验全部放行条件，并归档当前配置版本。</p></template>
    <template v-if="modal.kind==='ack'"><label>实际 ERP 单据号<input v-model="modal.data.documentNo" required maxlength="100"></label><p class="muted small">请先核实 ERP 中已成功处理该业务。此操作只登记回执，不会调用 ERP 记账。</p></template>
    <template v-if="modal.kind==='user'"><label>账号<input v-model="modal.data.username" pattern="[a-zA-Z0-9_.-]{3,60}" required autocomplete="off"></label><label>姓名<input v-model="modal.data.displayName" required maxlength="80"></label><label>初始密码<input v-model="modal.data.password" type="password" minlength="12" maxlength="72" required autocomplete="new-password"></label><label>岗位角色<select v-model="modal.data.role"><option v-for="role in ['OPERATOR','ENGINEER','VIEWER','ADMIN']" :key="role" :value="role">{{display(role)}}</option></select></label></template>
    <template v-if="modal.kind==='password'"><label>当前密码<input v-model="modal.data.oldPassword" type="password" required autocomplete="current-password"></label><label>新密码<input v-model="modal.data.newPassword" type="password" required minlength="12" maxlength="72" autocomplete="new-password"></label><p class="muted small">修改后需重新登录。密码至少12字符，最多72字节。</p></template>
    <p v-if="error" role="alert" class="error">{{error}}</p><div class="modal-actions"><button type="button" :disabled="busy" @click="modal=null">{{modal.kind==='orderSerials'?'关闭':'取消'}}</button><button v-if="modal.kind!=='orderSerials'" class="primary" :disabled="busy">{{busy?'正在保存…':'确认保存'}}</button></div>
  </form></section></div>
</template>

<style scoped>
.repair-part-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.3fr) auto;
  gap: 12px;
  align-items: end;
  margin: 12px 0;
}

.repair-part-row label {
  margin: 0;
}

.repair-part-row > button {
  margin-bottom: 6px;
}

.repair-part-row > p {
  grid-column: 1 / -1;
  margin: 0;
}

@media (max-width: 760px) {
  .repair-part-row {
    grid-template-columns: 1fr;
  }
}
.detail-loading { padding: 36px 22px; color: #087d81; }
</style>
