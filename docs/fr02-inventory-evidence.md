# FR-02 配件库存证据查询

## 怎样体验

在启动后端的 PowerShell 设置 `$env:AFTERCARE_EVIDENCE_DEMO_ENABLED = 'true'`，然后按 [本地运行说明](../README.md) 启动后端和 Vue。打开工单详情，保存机型 `PRUSA_MK4S`（也支持输入 `Prusa MK4S`），点击「查看配件库存」。用配件编号 `DEMO-PRUSA-LOADCELL`，分别选择以下仓库。演示配件代表 Prusa MK4S 上用于感知喷嘴接触压力的负载传感器，编号、仓库和数量均为虚构。

| 场景 | 操作 | 应看到的结果 |
| --- | --- | --- |
| 有可用库存 | 上海 `DEMO-SH-01` | 在库 12、已预留 3、可用 9，可回看证据 |
| 库存为零 | 深圳 `DEMO-SZ-01` | 有库存记录，可用 0 件，可回看证据 |
| 查无记录 | 上海查询 `DEMO-UNKNOWN`，或用其他机型查询示例件 | 查无匹配记录，仅显示查询历史 |
| 上游超时 | 杭州 `DEMO-HZ-01` | 查询失败，可再试，仅显示查询历史 |

本模块查询演示快照，只写工单的查询历史与证据。真实仓库读接口、锁库存、扣减、补发仍需业务系统接入。页面中的「库存快照」是演示数据的采集时间，「查询于」是每次发起请求的时间。

## 页面、REST 与 MCP 如何配合

Vue 从选中的工单拿到编号和版本，再将用户选的配件编号和仓库发给 Spring Boot。Spring Boot 取工单已保存的机型，核对版本和仓库授权，把查询结果记到该版本。页面和 Agent 使用同一个服务，所以对同一个输入的判断一致。历史结果留在发起查询的旧版本下，切换工单或完成补录时，页面丢弃之前仍在路上的请求，避免结果显示在另一张工单上。

| 入口 | 用途 |
| --- | --- |
| `POST /api/tickets/{id}/inventory-queries` | 传 `revision`、`partNumber`、`warehouseCode`。已记录的查询返回 201，响应体 `status` 区分 `FOUND`、`NOT_FOUND`、`FAILED` |
| `GET /api/tickets/{id}/inventory-queries` | 最近 30 条，包含历史版本 |
| `GET /api/tickets/{id}/inventory-evidence/{evidenceId}` | 按编号回看同一工单内的库存快照 |
| MCP `read_part_inventory` | 传 `ticketId` 加上上述三个字段。沿用现有 HTTP MCP 的 Bearer token 和单工单授权，配置见 [订单证据说明](fr02-order-evidence.md) |

过期工单版本返回 409，未授权仓库返回 403。MCP 会将这类请求拒绝为工具错误。已授权的查询即使超时，也会正常返回一条记录，JSON 中的 `status = FAILED`、`reasonCode = SOURCE_TIMEOUT` 和 `retryable = true` 提醒调用方处理。查无记录则返回 `NOT_FOUND`，其库存数量为空。

## 表结构及设计理由

PostgreSQL 表 `aftercare_inventory_query` 每行保存一次查询。这个模块一条查询最多产生一份库存快照，因此把结果和证据放在同一行，一次写入即可。

| 字段 | 类型 | 用途 |
| --- | --- | --- |
| `org_id`、`query_id` | UUID | 联合主键。按组织区分查询 |
| `ticket_id`、`ticket_revision` | UUID、BIGINT | 与 `org_id` 一起外键关联工单版本 |
| `evidence_id` | 可空 UUID | 命中库存记录时分配，包括可用量为 0 的情况。与 `org_id` 联合唯一，供引用、回看 |
| `part_number`、`warehouse_code`、`source_system` | TEXT | 记下查了什么配件、哪个仓库、哪个来源 |
| `queried_at`、`status` | TIMESTAMPTZ、TEXT | 记录查询时间和结果。数据库约束要求只有 `FOUND` 能有证据编号 |
| `snapshot` | JSONB | 保存查询结果、原因、可重试标记。命中时另含来源记录号、零件名称、适配机型、在库量、预留量、可用量和库存快照时间 |

历史索引用 `(org_id, ticket_id, queried_at DESC, query_id DESC)`，便于直接查一张工单最近的查询。读取单份证据使用 `(org_id, evidence_id)` 唯一索引并核对工单。默认本地 JSON 文件保存同一份数据，旧文件没有库存字段时自动按空历史读取。现有文件导入 PostgreSQL 时，会把新导入工单的库存历史一并迁移。

## 自测覆盖

- 后端 HTTP 测试覆盖可用 9、可用 0、无匹配、超时、机型不匹配、越权仓库、工单版本冲突及跨工单读取。
- PostgreSQL 集成测试覆盖重开存储后仍可读取证据和超时记录，以及组织隔离。
- 前端构建检查和浏览器联调覆盖工作台查询、零库存展示和证据回看。MCP 联调覆盖工具注册、授权范围和查询响应。
