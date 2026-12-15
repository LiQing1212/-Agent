# 企业售后异常智能协同 Agent 平台

当前版本提供 FR-01「工单与分流」。这是根据售后需求独立开发的项目，架构参考 [AegisOps](https://github.com/emma-sue/AegisOps) 的业务服务与工作台分工。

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

分流使用评审规则 `review-0.1`。安全风险优先进入紧急人工队列，保修争议进入核保队列。资料冲突、多因素故障、机型对应的传感器报警、缺项和未知报警按规则决定去向。工单队列与待补状态可以同时显示，补录后按同一工单重新判定。已登记的安全风险在普通补录时保留。

演示规程默认关闭。要体验标准路线，在后端启动时显式开启：

```sh
mvn spring-boot:run "-Dspring-boot.run.arguments=--aftercare.routing.demo-sop-enabled=true"
```

登记 Prusa MK4 或 MK4S、首层附着差、纹理钢板、PLA，填齐基础资料并确认无报警、无安全信号，即可走演示标准检查。正式规程需由售后确认。旧 `demo-1` 工单保留已保存的分流结果，下一次补录时按评审规则重新判定。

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
