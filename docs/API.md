# MES API

Base URL：`/api`。除登录外均要求 `Authorization: Bearer <JWT>`。普通接口返回JSON对象或数组；业务失败返回 `{ "message": "原因" }`，HTTP状态400（参数）、401（认证）、403（权限）、404（不存在）、409（业务冲突）、413（附件过大）、429（登录频率限制）、502（飞书网络、权限或配额等上游错误）。所有时间以UTC存储。业务数据由后端读写飞书多维表格，飞书凭据不暴露给客户端。

示例请求体中的 `1` 应替换为创建接口返回的真实ID。生产接入脚本应使用受限岗位账号。ADMIN具备所有权限；其它角色的范围见README。

## 认证及账号

| 方法及路径 | 请求体 | 说明 |
|---|---|---|
| POST `/auth/login` | `{"username":"admin","password":"你的密码"}` | 返回token、username、display_name、role；8小时有效 |
| GET `/auth/me` | — | 当前用户 |
| POST `/auth/password` | `{"oldPassword":"原密码","newPassword":"新密码至少12字符"}` | 修改后旧令牌失效 |
| GET `/users` | — | 管理员查询，不返回密码哈希 |
| POST `/users` | `{"username":"operator01","displayName":"操作员","password":"随机初始密码至少12字符","role":"OPERATOR"}` | 管理员创建用户；角色ADMIN/ENGINEER/OPERATOR/QUALITY/VIEWER |

密码最多72字节。登录限制按来源地址和账号计数，10分钟最多30次连续尝试；成功后清零。反向代理后来源地址为代理地址，生产可接入统一身份及入口限流。

## 主数据与工单

GET `/dashboard`：返回整机、已放行、未闭环缺陷、未关闭工单、待同步事件数量及最近8条审计。

GET `/boms`：返回版本及嵌套的 `slots`、`tests`。

POST `/boms`（ADMIN/ENGINEER）：

```json
{
  "code": "H01-BOM",
  "productModel": "H01",
  "revision": "A.1",
  "slots": [
    { "position": "左膝", "materialCode": "JOINT-KNEE", "required": true }
  ],
  "tests": [
    { "code": "IDLE-A", "name": "空载电流", "unit": "A", "lowerLimit": 0, "upperLimit": 2, "required": true }
  ]
}
```

返回 `{"id":1}`。至少一个必装位置和一个必测项；同一版本的安装位置和测试编码不能重复；BOM编码+版本唯一。数值精度为18位、6位小数。

POST `/boms/{id}/publish`，请求 `{}`：发布冻结版本。

GET `/orders`：工单、BOM版本及建档/放行计数。

POST `/orders`（ADMIN/ENGINEER）：`{"orderNo":"WO-001","bomId":1,"quantity":5}`。只接受已发布BOM。

GET `/components`：组件列表。

POST `/components`（ADMIN/ENGINEER/OPERATOR）：`{"sn":"J001","materialCode":"JOINT-KNEE","hardwareRevision":"A.1"}`。

POST `/components/{id}/clear`（ADMIN/QUALITY）：`{"reason":"待检组件检验合格"}`。仅待检组件可恢复可用。

## 整机与执行

| 方法及路径 | 请求体 / 返回 |
|---|---|
| GET `/robots` | 整机摘要列表 |
| POST `/robots` | `{"sn":"R001","orderId":1}` → `{"id":1}` |
| GET `/robots/{id}` | 整机、slots、specs、assemblies、configurations、tests、defects、releases、attachments、blockers |
| GET `/robots/{id}/report` | 下载完整履历JSON，含附件元数据，不内嵌文件字节 |
| POST `/robots/{id}/assemblies` | `{"position":"左膝","componentSn":"J001"}` |
| POST `/robots/{id}/assemblies/{assemblyId}/remove` | `{"reason":"异响，更换并送检"}` |
| POST `/robots/{id}/configurations` | `{"kind":"SOFTWARE","name":"控制软件","value":"v0.1.0 / sha256:..."}` |
| POST `/robots/{id}/configurations` | `{"kind":"CALIBRATION","name":"关节零位","value":"工具版本及标定参数"}` |
| POST `/robots/{id}/defects` | `{"description":"左膝异响"}` |
| POST `/robots/{id}/defects/{defectId}/close` | `{"resolution":"原因、维修/换件措施及结论"}` |
| POST `/robots/{id}/release` | `{"note":"全部必测项目通过，批准放行"}` |

测试上传（ADMIN/ENGINEER/OPERATOR/QUALITY）：POST `/robots/{id}/tests`

```json
{ "eventId": "testbench-01-run-20261028-0001", "specId": 1, "measuredValue": 1.2 }
```

返回测试记录及后端计算的 `passed`。客户端必须为同一次测量保留相同eventId，以便超时重传。相同ID及内容返回原记录；相同ID不同内容返回409。同一必测项以当前配置版本最新结果参与放行；旧配置结果保留但无效。

配置value首版为受长度限制的原文，便于记录版本、参数JSON或校验值。后端不执行刷机、标定，也不验证硬件软件兼容矩阵，实际发布与设备程序应在后续集成中补充。

## 附件

- POST `/robots/{id}/attachments`：`multipart/form-data`，字段 `file`。文件最大10MB且不能为空。返回附件ID和SHA-256。
- GET `/attachments/{id}`：经认证下载二进制，`Content-Disposition: attachment`。
- 整机详情的attachments仅包含元数据。文件均由后端代理上传/下载飞书素材，保存到多维表格附件字段；下载时校验大小和 SHA-256。
- 已放行整机禁止继续上传；如需要追加返修材料，先按缺陷流程重开。

## 审计与ERP

- GET `/audit?page=1`（ADMIN/ENGINEER/QUALITY）：返回 `{ "total": 100, "items": [...] }`，每页50条。
- GET `/erp-events`（ADMIN/ENGINEER）：返回待同步/已回执事件。
- POST `/erp-events/{id}/ack`（ADMIN/ENGINEER）：`{"documentNo":"ERP-GR-001"}`。人工核实ERP成功处理后登记实际单据号；同一单据重复提交幂等，不能覆盖成另一个单据。

ERP适配器尚未实现。当前事件类型为 `ROBOT_RELEASED` 和 `ROBOT_HOLD`；业务事务与outbox插入原子提交，后续适配器需要实现轮询/锁定/重试/ERP幂等/错误对账。不能将请求已收到等同于ERP已过账。

基础列表接口面向小规模试制，返回全部记录；审计有分页。扩大到大量整机、组件或测试记录之前，应补充服务端分页、索引及归档策略。
