# 企业售后异常智能协同 Agent 平台

当前版本提供 FR-01「工单与分流」以及 FR-02 的订单证据查询、保修证据校验、配件库存证据查询和设备资料检索与引用。这是根据售后需求独立开发的项目，架构参考 [AegisOps](https://github.com/emma-sue/AegisOps) 的业务服务与工作台分工。演示数据、MCP 配置和表结构见 [订单证据说明](docs/fr02-order-evidence.md)、[保修证据说明](docs/fr02-warranty-evidence.md)、[配件库存证据说明](docs/fr02-inventory-evidence.md) 和 [设备资料检索说明](docs/fr02-device-documents.md)。

FR-03 已支持启动调查、等待工单补录、从 PostgreSQL 检查点继续同一调查，以及使用 Redis Streams 异步投递任务。资料齐全后，可由 Deep Agents 调用授权 MCP 工具自动取证。 [调查启动与恢复说明](docs/fr03-investigation-intake.md) [调查任务异步投递说明](docs/fr03-investigation-streams.md) [多轮自动取证说明](docs/fr03-agent-evidence.md)

## 本地运行

需要 Java 21、Maven 3.9+、Node.js 22.12+ 和 npm。从仓库根目录分别启动两个终端。

```sh
cd backend
mvn spring-boot:run
```

```sh
cd frontend
npm ci
npm run dev
```

在浏览器打开 [售后工单工作台](http://127.0.0.1:5173)。前端代理将 API 请求转给本机 8080 端口。服务默认仅监听本机，请使用演示数据。

## 分流规则与队列

分流使用评审规则 `review-0.2`。安全风险优先进入紧急人工队列，保修争议进入核保队列。资料冲突、多因素故障、机型对应的传感器报警、缺项和未知报警按规则决定去向。工单队列与待补状态可以同时显示，补录后按同一工单重新判定。已登记的安全风险在普通补录时保留。

演示规程和演示核验默认关闭。要体验标准路线，在后端启动时显式开启：

```sh
mvn spring-boot:run "-Dspring-boot.run.arguments=--aftercare.routing.demo-sop-enabled=true --aftercare.verification.demo-enabled=true"
```

登记 Prusa MK4 或 MK4S、首层附着差、纹理钢板和 PLA，确认无报警、无安全信号，填写可核验的演示订单号 `DEMO-ORD-001` 或序列号 `DEMO-41`，即可走演示标准检查。正式规程需由售后确认。旧工单保留已保存的分流结果，下一次补录时按当前规则重新判定。

## 列表接口、核验与重复提交

工作台使用 `GET /api/tickets?limit=20` 分页，返回 `items` 和 `nextCursor`。可按 `route`、`intakeStatus`、`queue` 筛选，改变条件后从第一页开始。无查询参数的请求延续原来的数组格式。

演示订单 `DEMO-ORD-001` 对应序列号 `DEMO-41`，`DEMO-ORD-002` 对应 `DEMO-42`。`DEMO-ORD-MULTIPLE` 和 `DEMO-ORD-TIMEOUT` 分别模拟匹配多条与服务不可用。序列号用 `DEMO-SERIAL-MULTIPLE` 和 `DEMO-SERIAL-TIMEOUT` 模拟同类情况。其他未收录的演示标识返回查无记录。核验结果与工单及分流历史一起保存。应核验的标识未通过时，工单仍可登记，不能进入标准检查。

网页保存请求携带 `Idempotency-Key`。结果不明时会重发同一标识和同一份表单，已成功的提交返回首次结果。同一操作和提交标识对应不同内容时返回 `409 IDEMPOTENCY_CONFLICT`；旧版本提交返回 `409 REVISION_CONFLICT`。文件存储把提交记录与工单一起写入；PostgreSQL 将提交记录、当前工单和历史写入同一事务。升级 PostgreSQL 安装时，重新应用本仓库的建表 SQL，以增加提交记录表和分页索引。

演示核验不访问外部订单或设备系统。未接入真实数据源时显示「未核验」。附件接口、企业身份和提交记录清理策略另行交付。

## 分流历史与存储

进入工单详情后点击「查看历史」，可回看每一版的录入事实、队列、命中规则、待补信息和判定时间。历史按版本倒序分页。旧 JSON 文件中只有最后一版的工单，自该版本开始显示历史，并标为「旧工单导入」。

默认使用单实例文件存储，保存到 `backend/data/tickets.json`。工单当前版本及历史一起写入临时文件，再原子替换。已有文件可直接打开，成功保存时写入新格式。

如需运行 PostgreSQL 模式，在 PowerShell 中设置下列环境变量。先在目标数据库执行 `backend/src/main/resources/db/ticket-history.sql`，或在专用测试数据库首次启动时设置 `AFTERCARE_POSTGRES_INITIALIZE=true` 自动建表。

```powershell
$env:AFTERCARE_STORAGE = 'postgres'
$env:AFTERCARE_POSTGRES_URL = 'jdbc:postgresql://127.0.0.1:5432/aftercare'
$env:AFTERCARE_POSTGRES_USER = 'aftercare'
# 从部署环境注入 AFTERCARE_POSTGRES_PASSWORD
cd backend
mvn spring-boot:run
```

可以用 `AFTERCARE_POSTGRES_IMPORT_FILE` 指向旧工单文件的绝对路径。导入时保留 UUID、版本和已有判定，源文件只读；再次启动会跳过同组织中已存在的工单。演示服务使用部署配置中的 `AFTERCARE_POSTGRES_ORG_ID` 固定组织，当前历史记录包含来源和时间，操作人需要接入企业身份服务后记录。

## 自测命令

```sh
cd backend
mvn test
```

PostgreSQL 集成测试使用独立测试库。设置 `AFTERCARE_TEST_PG_URL`、`AFTERCARE_TEST_PG_USER` 和 `AFTERCARE_TEST_PG_PASSWORD` 后运行 `mvn test`，可验证并发版本、事务回滚和旧文件导入。

```sh
cd frontend
npm ci
npm run build
```
