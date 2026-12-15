# FR-03 Deep Agents 多轮自动取证

## 在工作台体验

使用授权的复杂工单，例如 Prusa MK4S 打印途中停机并报告 `26528`。要同时体验保修和库存，保留演示订单 `DEMO-ORD-001`、设备序列号 `DEMO-41` 和发票 `DEMO-INV-001`。在「调查进度」输入报修日期 `2026-12-15`、配件 `DEMO-PRUSA-LOADCELL` 和仓库 `DEMO-SZ-01` 后启动调查。等待后台任务完成。

工作台会显示订单、设备资料、保修、配件库存各自的查询结果和证据编号。有可引用记录的结果可在页面打开原来的 FR-02 证据。深圳演示仓预期显示「可用 0 件」。保修缺报修日期或当前调查没有找到唯一订单时，工具提示补证。库存需要确切的配件和仓库编号，由操作人员提供。

## 启动方式

1. 在 `backend` 的 Python 3.11+ 环境运行 `python -m pip install -r investigation/requirements-agent.txt`。
2. 按 [异步调查说明](fr03-investigation-streams.md) 准备 PostgreSQL、Redis Streams、FastAPI 和工作进程。给 FastAPI 和工作进程都设置 `AFTERCARE_AGENT_ENABLED=true`。FastAPI 同时设置 `AFTERCARE_INVESTIGATION_ASYNC_ENABLED=true`。
3. 在 Spring Boot 打开 `AFTERCARE_EVIDENCE_DEMO_ENABLED` 与 `AFTERCARE_EVIDENCE_MCP_ENABLED`，配置获准调查的 `AFTERCARE_EVIDENCE_MCP_TICKET_ID` 和独立的 `AFTERCARE_EVIDENCE_MCP_TOKEN`。把同一个工单 UUID 和 MCP 令牌设置到后台工作进程。
4. 启动工作进程前，在本机设置 `DEEPSEEK_API_KEY`。默认对话模型是 DeepSeek 官方 `deepseek-flash`，地址 `https://api.deepseek.com`。可通过 `AFTERCARE_AGENT_MODEL` 和 `AFTERCARE_AGENT_BASE_URL` 覆盖；本地 MCP 默认 `http://127.0.0.1:8080/mcp`，可通过 `AFTERCARE_AGENT_MCP_URL` 更改端口。 [DeepSeek 官方模型与接口](https://api-docs.deepseek.com/)

Spring Boot 的现有 MCP 配置一次授权一张演示工单。工作进程取证前核验同一工单编号。未经授权的工单保留原调查状态，取证区域显示授权缺项。

## 怎样实现多轮取证

1. **Vue、Spring Boot、Redis Streams** 保存并投递工单版本和补充信息。日期、配件与仓库作为本次取证的输入，同一个工单版本复用同一个后台任务。FastAPI 在任务入队时记录是否启用自动取证，已有的普通调查任务仍按入队时的配置处理。若需用新版工单重新取证，先保存工单再继续调查。
2. **LangGraph** 先运行原来的资料检查。只有进入「待技术调查」的工单才进入自动取证。待补录、标准流程和人工复核仍由现有分支处理。
3. **Deep Agents + DeepSeek** 针对报警码、故障类别和已提供的条件选择取证工具。模型只接收这些调查条件和筛选后的工具结果。订单号、设备序列号、发票号与请求令牌留在业务服务。MCP 请求的工单号与版本由 Python 注入，模型不能覆盖。订单证据 ID 由真实订单查询取得，再交给保修工具。
4. **受控工具** 仅允许订单、保修、库存、设备资料四个 MCP 查询。模型收到的工具清单和实际执行时都各做一次准入检查。执行流程有 LangGraph 步数上限，每次调查最多写入 8 个不同的真实 MCP 查询回执。模型返回的调查备注供售后复核，证据编号与取证完成状态由程序按真实回执整理。 [Deep Agents 工具与中间件](https://reference.langchain.com/python/deepagents/graph/create_deep_agent)
5. **恢复与版本** Deep Agents 的步骤同样落到 PostgreSQL 检查点。恢复时继续原版本的取证线程，同一工具和请求已保存的回执会复用。工单升版会执行新一轮取证，旧版本结果保留为历史。当前采用整轮按工单版本隔离，逐字段判断哪些旧证据仍有效属于后续细化。

## 表和索引

| 表 | 字段和索引用途 |
| --- | --- |
| `aftercare_agent_evidence_run` | 主键 `(investigation_id, ticket_revision)`。保存是否正在取证、已完成、待补证或失败，以及待核事项、模型备注和更新时间 |
| `aftercare_agent_evidence_call` | 主键 `(investigation_id, ticket_revision, tool_name, request_key)`。保存各次 MCP 调用状态、引用编号及筛选后的事实。`request_key` 由规范化参数计算，支持恢复时查重。外键关联所属取证轮次 |
| LangGraph 检查点表 | 取证线程用调查编号与工单版本定位，和之前的补录流程线程分开，保留模型与工具调用的执行位置 |

FR-02 保存原始业务证据，FR-03 保存引用和查询回执。如果进程恰在 MCP 已成功写入、但 Python 还没保存回执时退出，恢复有可能多留一条只读查询记录，已经写入回执的调用会直接复用。

## 自测

单测覆盖保修须使用已确认订单、缺输入时阻止查询、零库存值和回执复用。联调使用可控的 OpenAI 兼容模型端点，依次触发四个真实 MCP 工具，并在第一轮取证后注入一次模型服务错误，检查 Redis 续跑、回执去重、越权拒绝和浏览器回看。
