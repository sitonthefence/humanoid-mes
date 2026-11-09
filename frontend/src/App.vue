<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { request, download, hasToken, setToken, type Row } from './api';

const user=ref<Row|null>(null), loading=ref(false), busy=ref(false), error=ref(''), success=ref('');
const page=ref('dashboard'), search=ref(''), detail=ref<Row|null>(null), modal=ref<Row|null>(null);
const dashboard=ref<Row>({}), boms=ref<Row[]>([]), orders=ref<Row[]>([]), robots=ref<Row[]>([]), components=ref<Row[]>([]);
const audit=ref<Row>({items:[],total:0}), auditPage=ref(1), events=ref<Row[]>([]), users=ref<Row[]>([]);
const login=reactive({username:'admin',password:''});
const labels: Record<string,string>={OPEN:'进行中',CLOSED:'已关闭',BUILDING:'试制中',RELEASED:'已放行',AVAILABLE:'可用',INSTALLED:'已安装',QUARANTINE:'待检',DRAFT:'草稿',PENDING:'待同步',ACKNOWLEDGED:'已回执',SOFTWARE:'软件版本',CALIBRATION:'标定',ADMIN:'管理员',ENGINEER:'工程师',OPERATOR:'操作员',QUALITY:'质量',VIEWER:'只读'};
const nav=[['dashboard','总览','◫'],['robots','整机履历','▣'],['orders','生产工单','☷'],['boms','产品与工艺','◇'],['components','组件库存','▦'],['erp','ERP 集成','⇄'],['audit','操作审计','≡'],['users','账号权限','♙']];
const title=computed(()=>nav.find(x=>x[0]===page.value)?.[1] || '工作台');
const can=(...roles:string[])=>user.value?.role==='ADMIN'||roles.includes(user.value?.role);
const visibleNav=computed(()=>nav.filter(x=>x[0]!=='users'||can('ADMIN')).filter(x=>!['erp','audit'].includes(x[0])||(x[0]==='erp'?can('ENGINEER'):can('ENGINEER','QUALITY'))));
const filtered=(rows:Row[])=>rows.filter(r=>JSON.stringify(r).toLowerCase().includes(search.value.toLowerCase()));
const activeAssemblies=computed(()=>detail.value?.assemblies.filter((a:Row)=>!a.removed_at)||[]);
const format=(value:any)=>value==null?'—':String(value).replace('T',' ').replace(/\.\d+Z?$/,'').replace(/Z$/,' UTC');
const display=(value:string)=>labels[value]||value;
const pretty=(value:any)=>typeof value==='string'?value:JSON.stringify(value,null,2);
function logout() {
  setToken(''); user.value=null; detail.value=null; modal.value=null; login.password='';
  page.value='dashboard';search.value='';dashboard.value={};boms.value=[];orders.value=[];
  robots.value=[];components.value=[];events.value=[];users.value=[];
  audit.value={items:[],total:0};auditPage.value=1;error.value='';success.value='';
}
window.addEventListener('mes-expired',()=>{logout();error.value='登录已过期，请重新登录';});
async function load() {
  const result=await Promise.all([request('/dashboard'),request('/boms'),request('/orders'),request('/robots'),request('/components')]);
  [dashboard.value,boms.value,orders.value,robots.value,components.value]=result;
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
  page.value=target;detail.value=null;search.value='';
  await attempt(load);
}
async function openRobot(id:number) { await attempt(async()=>{detail.value=await request(`/robots/${id}`);page.value='robots';}); }
function open(kind:string,title:string,data:Row={}) { error.value=''; modal.value={kind,title,data}; }
function openBom() { open('bom','创建产品与工艺版本',{code:'',productModel:'',revision:'',slots:[{position:'',materialCode:'',required:true}],tests:[{code:'',name:'',unit:'',lowerLimit:0,upperLimit:1,required:true}]}); }
function testModal() { open('test','记录测试结果',{specId:detail.value?.specs[0]?.id,measuredValue:0,eventId:`evt-${Date.now()}-${Array.from(crypto.getRandomValues(new Uint32Array(3)),x=>x.toString(16)).join('')}`}); }
async function save() {
  const m=modal.value;if(!m)return;
  await attempt(async()=>{
    const d=m.data, id=detail.value?.id;
    const operations:Record<string,()=>Promise<any>>={
      bom:()=>request('/boms','POST',d), publish:()=>request(`/boms/${d.id}/publish`,'POST',{}),
      order:()=>request('/orders','POST',d),robot:()=>request('/robots','POST',d),component:()=>request('/components','POST',d),
      bind:()=>request(`/robots/${id}/assemblies`,'POST',d),remove:()=>request(`/robots/${id}/assemblies/${d.assemblyId}/remove`,'POST',{reason:d.reason}),
      config:()=>request(`/robots/${id}/configurations`,'POST',d),test:()=>request(`/robots/${id}/tests`,'POST',d),
      defect:()=>request(`/robots/${id}/defects`,'POST',d),close:()=>request(`/robots/${id}/defects/${d.defectId}/close`,'POST',{resolution:d.resolution}),
      release:()=>request(`/robots/${id}/release`,'POST',d),clear:()=>request(`/components/${d.id}/clear`,'POST',{reason:d.reason}),
      user:()=>request('/users','POST',d),ack:()=>request(`/erp-events/${d.id}/ack`,'POST',{documentNo:d.documentNo}),
      password:()=>request('/auth/password','POST',d),
    };
    await operations[m.kind]!();
    modal.value=null;
    if(m.kind==='password') {logout();success.value='密码已修改，请重新登录';return;}
    await load(); success.value='已保存';
  });
}
async function upload(event:Event) {
  const input=event.target as HTMLInputElement, file=input.files?.[0];if(!file)return;
  await attempt(async()=>{
    if(file.size>10*1024*1024)throw new Error('单个附件不能超过10MB');
    const data=new FormData();data.append('file',file);
    await request(`/robots/${detail.value?.id}/attachments`,'POST',data);await load();success.value='附件已保存至飞书多维表格';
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
      <main class="main"><div class="page-heading"><div><p class="eyebrow">{{detail?'ROBOT GENEALOGY':'MANUFACTURING EXECUTION'}}</p><h1>{{detail?detail.sn:title}}</h1><p class="muted">{{detail?`${detail.product_model} · ${detail.revision} · 配置版本 ${detail.configuration_version}`:'从装配到放行，管理每一次试制。'}}</p></div><div class="actions"><button v-if="detail" @click="detail=null">返回列表</button><button v-if="detail" @click="getFile(`/robots/${detail.id}/report`,`${detail.sn}-履历.json`)">导出履历</button><button @click="attempt(load)" :disabled="busy">刷新</button></div></div>
      <div v-if="error" class="notice error" role="alert">{{error}}<button class="text-btn" @click="error=''">关闭</button></div><div v-if="success" class="notice success" role="status">{{success}}<button class="text-btn" @click="success=''">关闭</button></div><div v-if="busy" class="busy-bar" role="status">正在处理…</div>

      <template v-if="page==='dashboard'">
        <section class="hero"><div><p class="eyebrow">PRODUCTION OVERVIEW</p><h2>试制进度，一目了然</h2><p>以整机 SN 串联关键件、软件版本和测试记录。</p><button @click="navigate('robots')">查看整机履历 →</button></div><div class="hero-number"><strong>{{dashboard.released||0}}<span> / {{dashboard.robots||0}}</span></strong><span>已放行 / 整机总数</span></div></section>
        <section class="metrics"><article v-for="metric in [['在制整机',(dashboard.robots||0)-(dashboard.released||0),'台'],['进行中工单',dashboard.orders||0,'单'],['待处理缺陷',dashboard.open_defects||0,'项'],['待同步事件',dashboard.pending_events||0,'条']]" :key="metric[0]"><p>{{metric[0]}}</p><strong>{{metric[1]}}</strong><span>{{metric[2]}}</span></article></section>
        <section class="panel"><div class="panel-heading"><h2>近期活动</h2><span class="muted small">业务操作自动留痕 · 时间以 UTC 存储</span></div><div class="table-wrap"><table><thead><tr><th>操作</th><th>对象</th><th>执行人</th><th>时间</th></tr></thead><tbody><tr v-for="r in dashboard.recent" :key="r.id"><td>{{r.action}}</td><td class="mono">{{r.entity}}</td><td>{{r.actor}}</td><td>{{format(r.created_at)}}</td></tr><tr v-if="!dashboard.recent?.length"><td colspan="4" class="empty">暂无操作记录</td></tr></tbody></table></div></section>
      </template>

      <template v-if="page==='robots'&&!detail">
        <div class="toolbar"><input v-model="search" aria-label="搜索整机" placeholder="搜索 SN、工单、型号…"><button v-if="can('ENGINEER','OPERATOR')" class="primary" @click="open('robot','建立整机档案',{sn:'',orderId:orders.find(o=>o.status==='OPEN')?.id})">＋ 建立整机</button></div>
        <section class="panel"><div class="table-wrap"><table><thead><tr><th>整机 SN</th><th>产品 / 版本</th><th>工单</th><th>配置版本</th><th>状态</th><th>未闭环缺陷</th><th></th></tr></thead><tbody><tr v-for="r in filtered(robots)" :key="r.id"><td class="mono strong">{{r.sn}}</td><td>{{r.product_model}}<small>{{r.revision}}</small></td><td class="mono">{{r.order_no}}</td><td>V{{r.configuration_version}}</td><td><span class="badge" :class="r.status">{{display(r.status)}}</span></td><td>{{r.open_defects}}</td><td><button @click="openRobot(r.id)">打开履历 →</button></td></tr><tr v-if="!filtered(robots).length"><td colspan="7" class="empty">暂无整机，请先创建工单并建立整机档案。</td></tr></tbody></table></div></section>
      </template>

      <template v-if="page==='robots'&&detail">
        <section class="release-panel"><div><span class="badge" :class="detail.status">{{display(detail.status)}}</span><p v-if="detail.status==='RELEASED'">当前配置已通过质量放行，操作记录已归档。</p><template v-else><strong>放行检查</strong><ul v-if="detail.blockers.length"><li v-for="b in detail.blockers" :key="b">{{b}}</li></ul><p v-else class="success">所有必装件、标定及测试检查已满足。</p></template></div><button v-if="can('QUALITY')&&detail.status!=='RELEASED'" class="primary" :disabled="busy||detail.blockers.length>0" @click="open('release','质量放行确认',{note:''})">批准放行</button></section>
        <section class="panel"><div class="panel-heading"><h2>关键件装配</h2><button v-if="can('ENGINEER','OPERATOR')&&detail.status!=='RELEASED'" @click="open('bind','扫码绑定组件',{position:detail.slots[0]?.position,componentSn:''})">＋ 扫码装配</button></div><div class="table-wrap"><table><thead><tr><th>安装位置</th><th>要求物料</th><th>当前组件 SN</th><th>硬件版本</th><th></th></tr></thead><tbody><tr v-for="slot in detail.slots" :key="slot.id"><td>{{slot.position}} <span v-if="slot.required" class="muted small">必装</span></td><td class="mono">{{slot.material_code}}</td><td class="mono">{{activeAssemblies.find((a:Row)=>a.position===slot.position)?.component_sn||'待装配'}}</td><td>{{activeAssemblies.find((a:Row)=>a.position===slot.position)?.hardware_revision||'—'}}</td><td><button v-if="can('ENGINEER','OPERATOR')&&detail.status!=='RELEASED'&&activeAssemblies.find((a:Row)=>a.position===slot.position)" @click="open('remove','拆除组件并送检',{assemblyId:activeAssemblies.find((a:Row)=>a.position===slot.position).id,reason:''})">拆除</button></td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>软件与标定记录</h2><button v-if="can('ENGINEER')&&detail.status!=='RELEASED'" @click="open('config','记录软件或标定',{kind:'SOFTWARE',name:'',value:''})">＋ 添加记录</button></div><p class="panel-note">装配、软件或返修变更后，需重新记录标定并完成全部必测项。历史记录始终保留。</p><div class="table-wrap"><table><thead><tr><th>类别</th><th>名称</th><th>版本 / 参数</th><th>配置版本</th><th>执行人</th><th>时间</th></tr></thead><tbody><tr v-for="r in detail.configurations" :key="r.id"><td>{{display(r.kind)}}</td><td>{{r.name}}</td><td class="wrap mono">{{r.config_value}}</td><td>V{{r.configuration_version}}</td><td>{{r.actor}}</td><td>{{format(r.created_at)}}</td></tr><tr v-if="!detail.configurations.length"><td colspan="6" class="empty">尚未记录软件或标定</td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>测试记录</h2><button v-if="can('ENGINEER','OPERATOR','QUALITY')&&detail.status!=='RELEASED'" @click="testModal">＋ 录入测量值</button></div><div class="table-wrap"><table><thead><tr><th>测试项</th><th>测量值</th><th>判定范围</th><th>结果</th><th>配置版本</th><th>时间</th></tr></thead><tbody><tr v-for="r in detail.tests" :key="r.id"><td>{{r.name}}</td><td>{{r.measured_value}} {{r.unit}}</td><td>{{r.lower_limit}} ～ {{r.upper_limit}} {{r.unit}}</td><td><span class="badge" :class="r.passed?'RELEASED':'QUARANTINE'">{{r.passed?'通过':'不通过'}}</span><small v-if="r.configuration_version!==detail.configuration_version">历史配置，不能用于当前放行</small></td><td>V{{r.configuration_version}}</td><td>{{format(r.created_at)}}</td></tr><tr v-if="!detail.tests.length"><td colspan="6" class="empty">尚无测试记录，测试上下限由已发布工艺版本固定。</td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>缺陷与返修</h2><button v-if="can('ENGINEER','OPERATOR','QUALITY')" @click="open('defect',detail.status==='RELEASED'?'登记缺陷并撤销当前放行':'登记缺陷',{description:''})">＋ 登记缺陷</button></div><div class="table-wrap"><table><thead><tr><th>问题描述</th><th>状态</th><th>处理措施</th><th>登记人</th><th></th></tr></thead><tbody><tr v-for="r in detail.defects" :key="r.id"><td class="wrap">{{r.description}}</td><td><span class="badge" :class="r.status">{{display(r.status)}}</span></td><td class="wrap">{{r.resolution||'待处理'}}</td><td>{{r.opened_by}}</td><td><button v-if="r.status==='OPEN'&&can('ENGINEER','QUALITY')" @click="open('close','返修完成并要求重新标定、复测',{defectId:r.id,resolution:''})">关闭缺陷</button></td></tr><tr v-if="!detail.defects.length"><td colspan="5" class="empty">暂无缺陷记录</td></tr></tbody></table></div></section>
        <section class="panel"><div class="panel-heading"><h2>附件档案</h2><label v-if="can('ENGINEER','OPERATOR','QUALITY')&&detail.status!=='RELEASED'" class="button file-button">上传附件<input type="file" :disabled="busy" @change="upload" aria-label="上传测试或标定附件"></label></div><p class="panel-note">测试日志、曲线、照片、标定文件；单文件最多10MB，保存文件校验值。</p><div class="table-wrap"><table><thead><tr><th>文件</th><th>大小</th><th>SHA-256</th><th>上传人</th><th></th></tr></thead><tbody><tr v-for="r in detail.attachments" :key="r.id"><td>{{r.filename}}</td><td>{{(r.byte_size/1024).toFixed(1)}} KB</td><td class="hash mono" :title="r.sha256">{{r.sha256}}</td><td>{{r.uploaded_by}}</td><td><button @click="getFile(`/attachments/${r.id}`,r.filename)">下载</button></td></tr><tr v-if="!detail.attachments.length"><td colspan="5" class="empty">暂无附件</td></tr></tbody></table></div></section>
        <details class="panel history"><summary>查看拆装历史与放行记录</summary><div v-for="r in detail.assemblies" :key="`a${r.id}`" class="history-row"><span>{{r.position}} · {{r.component_sn}}</span><span>{{format(r.installed_at)}} → {{r.removed_at?format(r.removed_at):'当前安装'}}</span><span>{{r.remove_reason||r.installed_by}}</span></div><div v-for="r in detail.releases" :key="`r${r.id}`" class="history-row"><span>放行 · V{{r.configuration_version}}</span><span>{{r.approved_by}} · {{format(r.created_at)}}</span><span>{{r.note}}</span></div></details>
      </template>

      <template v-if="page==='orders'">
        <div class="toolbar"><input v-model="search" aria-label="搜索工单" placeholder="搜索工单、产品…"><button v-if="can('ENGINEER')" class="primary" @click="open('order','创建生产工单',{orderNo:'',bomId:boms.find(b=>b.status==='RELEASED')?.id,quantity:1})">＋ 新建工单</button></div><section class="panel"><div class="table-wrap"><table><thead><tr><th>工单号</th><th>产品 / 版本</th><th>计划数量</th><th>已建档</th><th>已放行</th><th>状态</th></tr></thead><tbody><tr v-for="r in filtered(orders)" :key="r.id"><td class="mono strong">{{r.order_no}}</td><td>{{r.product_model}} · {{r.revision}}</td><td>{{r.quantity}}</td><td>{{r.built_quantity}}</td><td>{{r.released_quantity}}</td><td><span class="badge" :class="r.status">{{display(r.status)}}</span></td></tr><tr v-if="!filtered(orders).length"><td colspan="6" class="empty">暂无工单，请先发布一个产品与工艺版本。</td></tr></tbody></table></div></section>
      </template>

      <template v-if="page==='boms'">
        <div class="toolbar"><input v-model="search" aria-label="搜索产品" placeholder="搜索产品、BOM、版本…"><button v-if="can('ENGINEER')" class="primary" @click="openBom">＋ 创建版本</button></div><div class="bom-grid"><section v-for="b in filtered(boms)" :key="b.id" class="panel bom-card"><div class="panel-heading"><div><h2>{{b.product_model}}</h2><span class="muted mono small">{{b.code}} / {{b.revision}}</span></div><span class="badge" :class="b.status">{{display(b.status)}}</span></div><h3>装配位置</h3><div v-for="slot in b.slots" :key="slot.id" class="bom-row"><span>{{slot.position}} <small>{{slot.required?'必装':'可选'}}</small></span><code>{{slot.material_code}}</code></div><h3>测试标准</h3><div v-for="spec in b.tests" :key="spec.id" class="bom-row"><span>{{spec.name}} <small>{{spec.required?'必测':'可选'}}</small></span><span>{{spec.lower_limit}} ～ {{spec.upper_limit}} {{spec.unit}}</span></div><button v-if="b.status==='DRAFT'&&can('ENGINEER')" class="primary" @click="open('publish','发布并冻结工艺版本',{id:b.id})">发布版本</button></section><div v-if="!filtered(boms).length" class="empty">暂无产品版本</div></div>
      </template>

      <template v-if="page==='components'">
        <div class="toolbar"><input v-model="search" aria-label="搜索组件" placeholder="搜索组件 SN、物料编码…"><button v-if="can('ENGINEER','OPERATOR')" class="primary" @click="open('component','组件入档',{sn:'',materialCode:'',hardwareRevision:''})">＋ 组件入档</button></div><section class="panel"><div class="table-wrap"><table><thead><tr><th>组件 SN</th><th>物料编码</th><th>硬件版本</th><th>状态</th><th></th></tr></thead><tbody><tr v-for="r in filtered(components)" :key="r.id"><td class="mono strong">{{r.sn}}</td><td class="mono">{{r.material_code}}</td><td>{{r.hardware_revision}}</td><td><span class="badge" :class="r.state">{{display(r.state)}}</span></td><td><button v-if="r.state==='QUARANTINE'&&can('QUALITY')" @click="open('clear','组件检验合格后恢复可用',{id:r.id,reason:''})">检验放行</button></td></tr><tr v-if="!filtered(components).length"><td colspan="5" class="empty">暂无组件</td></tr></tbody></table></div></section>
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

  <div v-if="modal" class="modal-backdrop" @click.self="!busy&&(modal=null)" @keydown.esc="!busy&&(modal=null)"><section class="modal" :class="{wide:modal.kind==='bom'}" role="dialog" aria-modal="true" aria-labelledby="modal-title"><div class="panel-heading"><h2 id="modal-title">{{modal.title}}</h2><button type="button" :disabled="busy" @click="modal=null" aria-label="关闭对话框">×</button></div><form @submit.prevent="save">
    <template v-if="modal.kind==='bom'"><div class="form-grid"><label>产品型号<input v-model="modal.data.productModel" required maxlength="80"></label><label>BOM编码<input v-model="modal.data.code" required maxlength="60"></label><label>版本<input v-model="modal.data.revision" required maxlength="40" placeholder="例如 A.1"></label></div><h3>装配位置</h3><div v-for="(slot,i) in modal.data.slots" :key="i" class="editor-row"><input v-model="slot.position" aria-label="安装位置" placeholder="安装位置" required maxlength="80"><input v-model="slot.materialCode" aria-label="物料编码" placeholder="物料编码" required maxlength="80"><label class="check"><input v-model="slot.required" type="checkbox">必装</label><button type="button" :disabled="modal.data.slots.length<=1" @click="modal.data.slots.splice(i,1)">移除</button></div><button type="button" @click="modal.data.slots.push({position:'',materialCode:'',required:true})">＋ 添加位置</button><h3>测试标准</h3><div v-for="(spec,i) in modal.data.tests" :key="i" class="spec-editor"><div class="form-grid"><label>测试编码<input v-model="spec.code" required maxlength="60"></label><label>名称<input v-model="spec.name" required maxlength="100"></label><label>单位<input v-model="spec.unit" required maxlength="30"></label><label>下限<input v-model.number="spec.lowerLimit" type="number" step="0.000001" required></label><label>上限<input v-model.number="spec.upperLimit" type="number" step="0.000001" required></label><label class="check"><input v-model="spec.required" type="checkbox">必测</label></div><button type="button" :disabled="modal.data.tests.length<=1" @click="modal.data.tests.splice(i,1)">移除此测试项</button></div><button type="button" @click="modal.data.tests.push({code:'',name:'',unit:'',lowerLimit:0,upperLimit:1,required:true})">＋ 添加测试项</button></template>
    <template v-if="modal.kind==='publish'"><p>发布后，此版本的装配位置和测试标准固定。变更请创建新版本，并用于新工单。</p></template>
    <template v-if="modal.kind==='order'"><label>工单号<input v-model="modal.data.orderNo" required maxlength="60"></label><label>已发布产品版本<select v-model="modal.data.bomId" required><option v-for="b in boms.filter(b=>b.status==='RELEASED')" :key="b.id" :value="b.id">{{b.product_model}} / {{b.revision}}</option></select></label><label>计划数量<input v-model.number="modal.data.quantity" type="number" min="1" max="10000" required></label></template>
    <template v-if="modal.kind==='robot'"><label>整机SN<input v-model="modal.data.sn" required maxlength="80" autofocus></label><label>生产工单<select v-model="modal.data.orderId" required><option v-for="o in orders.filter(o=>o.status==='OPEN')" :key="o.id" :value="o.id">{{o.order_no}} / {{o.product_model}}</option></select></label></template>
    <template v-if="modal.kind==='component'"><label>组件SN<input v-model="modal.data.sn" required maxlength="80"></label><label>物料编码<input v-model="modal.data.materialCode" required maxlength="80"></label><label>硬件版本<input v-model="modal.data.hardwareRevision" required maxlength="40"></label></template>
    <template v-if="modal.kind==='bind'"><label>安装位置<select v-model="modal.data.position" required><option v-for="s in detail?.slots" :key="s.id" :value="s.position">{{s.position}} / {{s.material_code}}</option></select></label><label>扫码或输入组件SN<input v-model="modal.data.componentSn" list="component-options" required maxlength="80" autocomplete="off"><datalist id="component-options"><option v-for="c in components.filter(c=>c.state==='AVAILABLE')" :key="c.id" :value="c.sn">{{c.material_code}}</option></datalist></label><p class="muted small">后端会校验物料、安装位置和组件状态。重复扫码同一组件不会重复装配。</p></template>
    <template v-if="['remove','clear'].includes(modal.kind)"><label>原因 / 检验结论<textarea v-model="modal.data.reason" required maxlength="500" rows="4"></textarea></label><p v-if="modal.kind==='remove'" class="muted small">拆下的组件进入待检状态，当前整机需要重新标定和测试。</p></template>
    <template v-if="modal.kind==='config'"><label>类别<select v-model="modal.data.kind"><option value="SOFTWARE">软件版本</option><option value="CALIBRATION">标定</option></select></label><label>名称<input v-model="modal.data.name" required maxlength="100" placeholder="例如：控制软件 / 关节零位标定"></label><label>版本、参数或文件校验值<textarea v-model="modal.data.value" required maxlength="10000" rows="5"></textarea></label><p class="muted small">本操作递增配置版本，原测试记录保留但不再用于当前放行。</p></template>
    <template v-if="modal.kind==='test'"><label>测试项<select v-model="modal.data.specId" required><option v-for="s in detail?.specs" :key="s.id" :value="s.id">{{s.name}}（{{s.lower_limit}} ～ {{s.upper_limit}} {{s.unit}}）</option></select></label><label>测量值<input v-model.number="modal.data.measuredValue" type="number" step="0.000001" required></label><p class="muted small">系统按已发布上下限自动判定；同一配置下以该项最新一次结果参与放行。</p></template>
    <template v-if="modal.kind==='defect'"><label>故障现象<textarea v-model="modal.data.description" required maxlength="1000" rows="4"></textarea></label><p v-if="detail?.status==='RELEASED'" class="error">登记后整机恢复试制状态，原放行记录保留，并产生待同步的 HOLD 事件。</p></template>
    <template v-if="modal.kind==='close'"><label>根因、处理措施与换件说明<textarea v-model="modal.data.resolution" required maxlength="1000" rows="5"></textarea></label></template>
    <template v-if="modal.kind==='release'"><label>放行说明<textarea v-model="modal.data.note" required maxlength="1000" rows="4"></textarea></label><p class="muted small">后端会再次校验全部放行条件，并归档当前配置版本。</p></template>
    <template v-if="modal.kind==='ack'"><label>实际 ERP 单据号<input v-model="modal.data.documentNo" required maxlength="100"></label><p class="muted small">请先核实 ERP 中已成功处理该业务。此操作只登记回执，不会调用 ERP 记账。</p></template>
    <template v-if="modal.kind==='user'"><label>账号<input v-model="modal.data.username" pattern="[a-zA-Z0-9_.-]{3,60}" required autocomplete="off"></label><label>姓名<input v-model="modal.data.displayName" required maxlength="80"></label><label>初始密码<input v-model="modal.data.password" type="password" minlength="12" maxlength="72" required autocomplete="new-password"></label><label>岗位角色<select v-model="modal.data.role"><option v-for="role in ['OPERATOR','ENGINEER','QUALITY','VIEWER','ADMIN']" :key="role" :value="role">{{display(role)}}</option></select></label></template>
    <template v-if="modal.kind==='password'"><label>当前密码<input v-model="modal.data.oldPassword" type="password" required autocomplete="current-password"></label><label>新密码<input v-model="modal.data.newPassword" type="password" required minlength="12" maxlength="72" autocomplete="new-password"></label><p class="muted small">修改后需重新登录。密码至少12字符，最多72字节。</p></template>
    <p v-if="error" role="alert" class="error">{{error}}</p><div class="modal-actions"><button type="button" :disabled="busy" @click="modal=null">取消</button><button class="primary" :disabled="busy">{{busy?'正在保存…':'确认保存'}}</button></div>
  </form></section></div>
</template>
