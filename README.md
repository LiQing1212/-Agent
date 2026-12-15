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

在浏览器打开 [售后工单工作台](http://127.0.0.1:5173)。前端代理将 API 请求转给本机 8080 端口。单实例演示版将工单保存到 `backend/data/tickets.json`，重启后可以继续编辑。服务默认仅监听本机，请使用演示数据。

## 分流规则与队列

分流使用评审规则 `review-0.1`。安全风险优先进入紧急人工队列，保修争议进入核保队列。资料冲突、多因素故障、机型对应的传感器报警、缺项和未知报警按规则决定去向。工单队列与待补状态可以同时显示，补录后按同一工单重新判定。已登记的安全风险在普通补录时保留。

演示规程默认关闭。要体验标准路线，在后端启动时显式开启：

```sh
mvn spring-boot:run "-Dspring-boot.run.arguments=--aftercare.routing.demo-sop-enabled=true"
```

登记 Prusa MK4 或 MK4S、首层附着差、纹理钢板、PLA，填齐基础资料并确认无报警、无安全信号，即可走演示标准检查。正式规程需由售后确认。旧 `demo-1` 工单保留已保存的分流结果，下一次补录时按评审规则重新判定。

## 自测命令

```sh
cd backend
mvn test
```

```sh
cd frontend
npm ci
npm run build
```
