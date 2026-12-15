# FR-02 订单证据查询 · 实现说明

## 1. 使用方式

打开一张已保存的工单，从「订单证据」点击「查询订单并留证」。订单号与序列号可以只填一个，两者都填写时要同时匹配。成功命中后，点击「打开证据」可以查看当时的订单明细、购买渠道、交付日期、来源和查询时间。

从 `backend` 目录启动演示：

```powershell
$env:AFTERCARE_EVIDENCE_DEMO_ENABLED = 'true'
mvn spring-boot:run
```

从 `frontend` 目录运行 `npm ci` 与 `npm run dev` 后，打开 [本地工作台](http://127.0.0.1:5173)。演示开关默认关闭，启用时服务只允许监听本机地址。FR-01 的初核是独立开关。

| 工单中保存的标识 | 预期结果 | 页面可查看的信息 |
| --- | --- | --- |
| `DEMO-ORD-001` 或 `DEMO-41`，也可同时填入两者 | 已取得证据 | 订单明细 `DEMO-ORD-001-01`，机型 PRUSA_MK4S，演示官网直营，交付日期 2026-03-12。 |
| `DEMO-ORD-404` | 查无记录 | 数据源正常响应，没有匹配项。 |
| 只填序列号 `DEMO-SERIAL-MULTIPLE`，或按模拟订单号 `DEMO-ORD-MULTIPLE` 查询 | 匹配多条 | 提示有两条候选，需要核对唯一标识。 |
| `DEMO-ORD-TIMEOUT` 或 `DEMO-SERIAL-TIMEOUT` | 查询失败 | 标记来源超时，可重新发起一次查询。 |

以上订单、交付日期、渠道和异常均为测试数据。超时由演示目录模拟，按钮重试会产生新的查询记录。

## 2. 技术栈与实现方式

- **Vue 3** 展示最近 30 次查询和证据详情。取证只使用已保存的工单内容，填写新标识后先保存工单。
- **Java 21、Spring Boot 和 Jackson** 接收网页请求，由 `OrderEvidenceService` 核对工单版本，再查询与 FR-01 共用的演示订单目录。查询只读取订单信息，保存的是售后取证记录。
- **官方 MCP Java SDK 1.0.0** 在 `/mcp` 提供 Streamable HTTP 的 `lookup_order` 工具，与网页复用同一取证服务。协议握手和工具调用由 SDK 处理。 [MCP Java SDK 快速开始](https://java.sdk.modelcontextprotocol.io/latest/quickstart/)
- **PostgreSQL 和 JDBC** 存查询记录和证据快照。应用也可用本地 JSON 文件演示，复用 FR-01 的原子文件写入。

```text
网页请求或 MCP 工具调用
        ↓
读取已保存工单 → 核对版本 → 从工单拿订单号与序列号
        ↓
查演示订单目录 → 记录状态和查询时间
        ↓
唯一匹配时，同时生成证据编号和订单快照
```

查无记录、匹配多条和查询失败都留查询记录。只有唯一匹配才生成证据。查无记录返回匹配数量 0，超时的匹配数量为空。证据关联查询开始时的工单版本。补录后可以重查，之前的快照保持原样。

## 3. 接口与 MCP 授权

| 接口 | 用途 |
| --- | --- |
| `POST /api/tickets/{id}/order-queries` | 提交 `{"revision": 1}`，记录一次查询。返回工单号、版本、查询编号、来源、时间、状态及可选证据。 |
| `GET /api/tickets/{id}/order-queries` | 按查询时间倒序返回最近 30 次查询。 |
| `GET /api/tickets/{id}/order-evidence/{evidenceId}` | 读取该工单下已保存的快照。用另一张工单读取同一证据编号会返回 404。 |
| MCP `lookup_order` | 工具参数为 `ticketId` 和 `revision`。服务端从工单获取订单号与序列号。 |

MCP 默认关闭。启动前设置 `AFTERCARE_EVIDENCE_MCP_ENABLED=true`、`AFTERCARE_EVIDENCE_MCP_TICKET_ID` 和独立的 `AFTERCARE_EVIDENCE_MCP_TOKEN`（至少 32 字符）。MCP 客户端指向 `http://127.0.0.1:8080/mcp`，请求携带 `Authorization: Bearer <token>`。HTTP 层校验令牌，工具层校验工单 UUID。浏览器内的 REST 入口用于本机演示，企业用户身份和按角色授权仍待对接。

## 4. PostgreSQL 表结构与设计

数据库建表语句在 [ticket-history.sql](../backend/src/main/resources/db/ticket-history.sql)。现有 PostgreSQL 环境重新执行脚本后会增加以下两张表，也可以在专用演示库使用 `AFTERCARE_POSTGRES_INITIALIZE=true`。

| 表 | 关键字段 | 约束和作用 |
| --- | --- | --- |
| `aftercare_order_query` | `org_id`、`query_id`、`ticket_id`、`ticket_revision`、`source_system`、`queried_at`、`status`、`snapshot` | 主键为组织和查询编号。组合外键指向已保存的工单版本。所有受理的查询都写一条记录。倒序索引覆盖组织、工单、查询时间和查询编号。 |
| `aftercare_order_evidence` | `org_id`、`evidence_id`、`query_id`、`source_record_ref`、`snapshot` | 主键为组织和证据编号。每次成功查询最多一条证据，通过组织和查询编号关联。快照以 JSONB 固化当时的明细、设备、渠道和交付日期。 |

查询和证据分表是为了保留失败经过，同时让证据编号始终对应一份可回看的事实。成功查询的两条记录在同一事务内提交。示例订单主数据位于 Java 演示目录，暂不需要为它维护 ERP 镜像表。

## 5. 验收重点

- 按订单号、按设备序列号查询，分别覆盖命中、查无记录、多条匹配和来源超时。
- 比较查询记录和证据快照，确认只有唯一匹配生成可引用记录，且补录后仍能回看旧版。
- 验证 PostgreSQL 外键、组织隔离与本地文件重开后的持久化。
- 通过真实 MCP 请求验证协议初始化、工具列表、允许的工单，以及无令牌和超出工单范围时的拒绝。
