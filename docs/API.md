# MES API

Base URL：`/api`。除登录外均要求 `Authorization: Bearer <JWT>`。普通接口返回 JSON 对象或数组；业务失败返回 `{ "message": "原因" }`，HTTP 状态 400（参数）、401（认证）、403（权限）、404（不存在）、409（业务冲突）、413（附件过大）、429（登录频率限制）。所有时间以 UTC 存储。业务数据和附件由后端读写 MySQL，数据库凭据不暴露给客户端。

示例请求体中的 `1` 应替换为创建接口返回的真实ID。生产接入脚本应使用受限岗位账号。ADMIN具备所有权限；其它角色的范围见README。

## 认证及账号

| 方法及路径 | 请求体 | 说明 |
|---|---|---|
| POST `/auth/login` | `{"username":"admin","password":"你的密码"}` | 返回token、username、display_name、role；8小时有效 |
| GET `/auth/me` | — | 当前用户 |
| POST `/auth/password` | `{"oldPassword":"原密码","newPassword":"新密码至少12字符"}` | 修改后旧令牌失效 |
| GET `/users` | — | 管理员查询，不返回密码哈希 |
| POST `/users` | `{"username":"operator01","displayName":"操作员","password":"随机初始密码至少12字符","role":"OPERATOR"}` | 管理员创建用户；角色ADMIN/ENGINEER/OPERATOR/VIEWER |

密码最多72字节。登录限制按来源地址和账号计数，10分钟最多30次连续尝试；成功后清零。反向代理后来源地址为代理地址，生产可接入统一身份及入口限流。

## 主数据与工单

GET `/dashboard`：返回整机、已放行、未闭环缺陷、未关闭生产工单和返修工单、待同步事件数量及最近8条审计。

GET `/boms`：返回版本及嵌套的 `slots`、`tests`、`softwares`、`inspections`。

POST `/boms`（ADMIN/ENGINEER）：

```json
{
  "code": "H01-BOM",
  "productModel": "H01",
  "revision": "A.1",
  "calibrationRequired": false,
  "slots": [
    { "position": "左膝", "materialName": "左膝关节", "materialCode": "JOINT-KNEE", "required": true }
  ],
  "tests": [
    { "code": "IDLE-A", "name": "空载电流", "unit": "A", "lowerLimit": 0, "upperLimit": 2, "required": true }
  ],
  "inspections": [
    { "code": "VISUAL", "name": "外观检查", "standard": "无损伤，标识清晰" }
  ]
}
```

返回 `{"id":1}`。至少一个必装位置；`calibrationRequired` 可省略（默认 `false`），设为 `true` 后每台整机放行前必须有标定记录。测试标准、放行点检标准均可不配置，`softwares` 软件部位可省略或传空数组。未配置软件部位时无需记录软件版本；配置后，放行前仍须逐项记录。已配置的测试标准中，标记为必测的项目仍须通过；已配置的放行点检项仍须在当前装配/返修版本下记录并合格。安装位置、测试编码、软件部位和点检编码不能重复；BOM编码+版本唯一。数值精度为18位、6位小数。

POST `/boms/{id}/publish`，请求 `{}`：发布冻结版本。

PUT `/boms/{id}`（ADMIN/ENGINEER）：编辑未发布的 DRAFT，使用与创建相同的 BOM 请求体。编码和版本号不可修改；移除的装配位置、测试项和点检项会软停用并保留历史。已发布版本返回409。

POST `/boms/{id}/revisions`（ADMIN/ENGINEER）：`{"revision":"A.2"}`。仅接受已发布源版本，复制产品、装配位置、标定要求、测试标准、软件部位和放行点检标准为新 DRAFT；新版本号在同一 BOM 编码下必须唯一。已有工单继续关联原版本。

GET `/orders`：工单、BOM版本、建档/放行计数及 SN 规划数量。

工单号由服务端分配：生产工单 `WO-00001`，返修工单 `RW-00001`，序号至少 5 位、各自递增。启动时自动补齐历史三位编号并修正返修单的旧 `WO-` 前缀，保留业务 ID 和关联；编号冲突时使用该类当前最大序号之后的号码，并记录 `ORDER_NUMBER_MIGRATION` 审计。

POST `/orders`（ADMIN/ENGINEER）：只接受已发布BOM；不要提交工单号，服务端生成并在响应中返回。半自动连续 SN 示例：`{"bomId":1,"quantity":18,"snMode":"SEQUENCE","snStart":"s001"}`，会预留 `s001` 至 `s018`；起始 SN 必须以数字结尾并保留数字位数。全手动示例：`{"bomId":1,"quantity":2,"snMode":"MANUAL","serialNumbers":["S001","S002"]}`，清单数量须与计划数量相等。两种方式都会检查清单内部重复，并拒绝数据库中已存在或被其他工单预留（不区分大小写）的 SN。响应包含工单号、SN 数量和连续模式的起止号码。
GET `/orders/{id}/serial-numbers`：查看工单预留的 SN 清单及每个号码是否已分配。

POST `/orders/{id}/pause`（ADMIN/ENGINEER）：暂停 OPEN 工单；暂停工单不能新增整机，已有整机可以继续处理。

POST `/orders/{id}/resume`（ADMIN/ENGINEER）：恢复 PAUSED 工单为 OPEN。已完成 CLOSED 工单不可暂停或恢复。工单取消尚未实现。

GET `/repair-orders`：返回返修工单及整机、生产工单和关联缺陷摘要；对每个换件位置分别返回换下件与换入件的组件 ID、SN、批次号和物料编码，以及更换时间 `replaced_at` 和执行人 `replaced_by`。换下件在建单预留时关联，完工后履历仍保留。

POST `/repair-orders`（ADMIN/ENGINEER/OPERATOR）：
`{"robotId":1,"defectId":2,"description":"左膝异响","parts":[{"position":"左膝","componentId":8}]}`。不要提交工单号，服务端生成并在响应中返回。生产工单使用 `WO-` 前缀，返修工单使用 `RW-` 前缀，序号至少 5 位、不足时补零，分别独立递增；例如生产工单 `WO-00001` 和返修工单 `RW-00001` 不共享序号。`defectId` 可省略或为 `null`；如填写，缺陷必须属于所选整机、仍未关闭且没有其他未完成返修单。`parts` 可为空，最多50项；换件必须来自可用库存，位置和物料编码须匹配整机 BOM，选中后会预留库存。对已放行整机新建返修单会撤销当前放行、重开生产工单、递增返修版本并生成 HOLD 事件。

POST `/repair-orders/{id}/pause`、`POST /repair-orders/{id}/resume`（ADMIN/ENGINEER/OPERATOR）：暂停或恢复返修单。

POST `/repair-orders/{id}/close`（ADMIN/ENGINEER/OPERATOR）：`{"resolution":"更换轴承并完成检查"}`。仅 OPEN 返修单可关闭；关联的缺陷会同步关闭。返修版本递增，未完成返修工单会阻止整机放行，关闭后仍须完成当前版本的测试和点检。

GET `/defects`：返回缺陷列表及关联整机 SN，供返修单关联选择。

GET `/components`：按单件返回库存，包含物料编码、批次号、核心件标记、可选 SN 和库存状态。

POST `/component-receipts`（ADMIN/ENGINEER/OPERATOR）批次入库：
`{"materialCode":"JOINT-KNEE","batchNo":"LOT-2026-001","hardwareRevision":"A.1","quantity":2,"requiresSerial":true,"serialNumbers":["J001","J002"]}`。`hardwareRevision` 为选填，只记录组件实际硬件修订号，不是整机 BOM 版本，也不参与装配限制；省略或留空均按未登记保存。同一物料编码的 `requiresSerial` 首次设定后固定；核心件必须每件录入唯一 SN。非核心件 `serialNumbers` 可省略或留空；如填写必须与数量相同。每批最多1000件，每件以独立库存记录保存批次号。

POST `/components`（ADMIN/ENGINEER/OPERATOR）：单件入库兼容接口，`{"sn":"J001","materialCode":"JOINT-KNEE","hardwareRevision":"A.1","batchNo":"LOT-2026-001"}`。`hardwareRevision` 同样为选填；批量收货请使用 `/component-receipts`。

POST `/components/{id}/clear`（ADMIN/OPERATOR）：`{"reason":"待检组件检验合格"}`。仅待检组件可恢复可用。

## 整机与执行

| 方法及路径 | 请求体 / 返回 |
|---|---|
| GET `/robots` | 整机摘要列表 |
| POST `/robots` | `{"orderId":1}` → `{"id":1,"sn":"s001"}`；已规划 SN 的工单省略 `sn` 时按工单顺序分配下一个未使用号码，也可指定该工单清单中的号码。历史无 SN 计划工单须手动填写 `sn`；所有模式均检查重复。 |
| POST `/robots/batch` | `{"orderId":1,"quantity":3,"serialNumbers":[]}`；按数量批量建档。已规划 SN 的工单留空清单时按顺序分配下一个可用 SN；也可提交数量相等的指定 SN 清单。历史无 SN 计划工单必须手动提供清单。任一 SN 校验失败时整批回滚。 |
| GET `/robots/{id}` | 整机、slots、specs、software_specs、inspection_specs、assemblies（SN与批次号分字段）、configurations、tests、inspections、defects、repair_orders（含历史换出/换入批次号、更换时间、执行人及完工人/时间）、releases、attachments、blockers |
| GET `/robots/{id}/report` | 下载完整履历JSON，含附件元数据，不内嵌文件字节 |
| POST `/robots/{id}/assemblies` | `{"position":"左膝","componentId":8}`；兼容 `componentSn`；从可用批次库存选择组件 |
| POST `/robots/{id}/assemblies/{assemblyId}/remove` | `{"reason":"异响，更换并送检"}` |
| POST `/robots/{id}/configurations` | `{"kind":"SOFTWARE","softwareSpecId":1,"value":"v0.1.0 / sha256:..."}`；软件部位必须来自工艺版本预设 |
| POST `/robots/{id}/configurations` | `{"kind":"CALIBRATION","name":"关节零位","value":"工具版本及标定参数","recalibrateOnChange":false}`；可提前标定；为 `true` 时后续装配或返修需重新标定 |
| POST `/robots/{id}/inspections` | `{"specId":1,"passed":true,"note":"外观合格"}`；记录产品版本预设的放行点检 |
| POST `/robots/{id}/defects` | `{"description":"左膝异响"}` |
| POST `/robots/{id}/defects/{defectId}/close` | `{"resolution":"原因、维修/换件措施及结论"}` |
| POST `/robots/{id}/release` | `{"note":"全部必测项目通过，批准放行"}` |
| POST `/robots/{id}/force-release` | `{"reason":"Temporary approval after admin review"}`; ADMIN only; skips normal release checks, requires a reason, marks the robot and release history as forced, and emits `ROBOT_FORCE_RELEASED`. |

新建工单时必须先规划完整 SN 清单；建立整机时只能使用所选工单预留且尚未分配的 SN。省略 `sn` 时按清单顺序分配下一个号码，也可指定该工单清单中的号码。历史上未规划 SN 的工单仍可手动填写，但不能与现有整机或其他工单预留 SN 冲突。

测试上传（ADMIN/ENGINEER/OPERATOR）：POST `/robots/{id}/tests`

```json
{ "eventId": "testbench-01-run-20261028-0001", "specId": 1, "measuredValue": 1.2 }
```

返回测试记录及后端计算的 `passed`。客户端必须为同一次测量保留相同eventId，以便超时重传。相同ID及内容返回原记录；相同ID不同内容返回409。同一必测项以当前装配/返修版本最新结果参与放行；旧版本结果保留但无效。所有预设软件部位必须各有版本记录。每个放行点检项均须在当前装配/返修版本下记录，且最新结果必须合格；失败后可重新点检，历史记录保留。

软件和标定记录不改变装配/返修版本；装配/拆卸和返修会改变该版本。产品版本未要求标定时，无标定记录不阻止放行；要求标定时须记录。已有标定记录的 `recalibrateOnChange` 为 `true` 时，后续装配/返修仍须重新标定。配置value首版为受长度限制的原文，便于记录版本、参数JSON或校验值。后端不执行刷机、标定，也不验证硬件软件兼容矩阵，实际发布与设备程序应在后续集成中补充。

若缺陷关联了 OPEN/PAUSED 返修工单，直接关闭缺陷会返回409；应通过返修工单完成，以便同步消耗换件库存、更新装配履历并关闭缺陷。

## 附件

- POST `/robots/{id}/attachments`：`multipart/form-data`，字段 `file`。文件最大10MB且不能为空。返回附件ID和SHA-256。
- GET `/attachments/{id}`：经认证下载二进制，`Content-Disposition: attachment`。
- 整机详情的 attachments 仅包含元数据。文件由后端保存到 MySQL `LONGBLOB`；下载时校验大小和 SHA-256。
- 已放行整机禁止继续上传；如需要追加返修材料，先按缺陷流程重开。

## 审计与ERP

- GET `/audit?page=1`（ADMIN/ENGINEER/OPERATOR）：返回 `{ "total": 100, "items": [...] }`，每页50条。
- GET `/erp-events`（ADMIN/ENGINEER）：返回待同步/已回执事件。
- POST `/erp-events/{id}/ack`（ADMIN/ENGINEER）：`{"documentNo":"ERP-GR-001"}`。人工核实ERP成功处理后登记实际单据号；同一单据重复提交幂等，不能覆盖成另一个单据。

ERP适配器尚未实现。当前事件类型为 `ROBOT_RELEASED` 和 `ROBOT_HOLD`；业务事务与outbox插入原子提交，后续适配器需要实现轮询/锁定/重试/ERP幂等/错误对账。不能将请求已收到等同于ERP已过账。

基础列表接口面向小规模试制，返回全部记录；审计有分页。扩大到大量整机、组件或测试记录之前，应补充服务端分页、索引及归档策略。
