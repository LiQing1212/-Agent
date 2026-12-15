# FR-03 调查启动、等待补录与恢复

## 怎样体验

1. 新建一张复杂工单，填写故障描述并勾选「涉及多种可能原因」，先留空设备型号和订单号或序列号。
2. 在「调查进度」点击「启动调查」。工作台显示调查编号和待补字段。
3. 先只补序列号，保存后点「继续原调查」。调查编号沿用，仍缺的设备型号会继续显示。
4. 再补设备型号并保存。继续原调查后显示「资料齐全，待技术调查」。
5. 可在第 2 或第 3 步之后重启调查服务。刷新工作台应能看到原调查，再按新工单版本继续。

紧急风险、保修争议和资料冲突沿用 FR-01 的人工队列，调查面板显示「等待人工复核」。同一调查后续重判为标准工单时显示「已转标准处理」。本流程的公开状态到「待技术调查」为止。需要后台排队和消息恢复时，按 [Redis Streams 异步投递说明](fr03-investigation-streams.md) 开启。

## 怎样运行

调查服务需要 Python 3.11+ 和 PostgreSQL，实测使用 Python 3.13。由一个独立 Python 环境承载调查依赖。从仓库根目录打开一个 PowerShell，设置用于 PostgreSQL 的 `AFTERCARE_INVESTIGATION_DSN`，值可使用 `postgresql://用户:口令@127.0.0.1:5432/数据库` 格式。设置 `AFTERCARE_INVESTIGATION_TOKEN` 为本机生成的至少 32 个 ASCII 字符的随机值。调查服务会用数据库账号初始化检查点表。

```powershell
cd backend
python -m pip install -r investigation/requirements.txt
python -m uvicorn investigation.app:app --host 127.0.0.1 --port 18089
```

在启动 Spring Boot 的终端设置同样的 `AFTERCARE_INVESTIGATION_TOKEN`。如更换调查端口，同时设置 `AFTERCARE_INVESTIGATION_BASE_URL`，例如 `http://127.0.0.1:18089`。然后按 [工作台运行说明](../README.md) 启动 Spring Boot 与 Vue。工单存储可沿用本地文件或 PostgreSQL，调查检查点由独立的 PostgreSQL 连接保存。

## 技术实现

- **Vue** 通过工单详情的调查面板发请求。保存新版工单后，页面重新读取调查进度，并提示从旧版本继续。
- **Spring Boot** 先找到当前组织内的工单，检查页面提交的版本，再把已保存的分流、队列和待补字段发给 Python。浏览器请求只提交版本号，服务间令牌由业务服务加在调用上。
- **FastAPI + LangGraph** 运行「判断是否缺资料 → 暂停等待 → 按新版工单重新判断」的状态图。`interrupt()` 把执行暂停在等待节点，`Command(resume=...)` 把新版本存入同一个调查。按组织和工单计算的调查编号始终一致。 [LangGraph 暂停与继续说明](https://github.com/langchain-ai/docs/blob/main/src/oss/python/langgraph/interrupts.mdx)
- **PostgreSQL** 随 LangGraph 每个已完成步骤保存检查点。进程重启后按原编号读取。相同版本重复提交会返回已有进度；同时请求继续时由 PostgreSQL 的事务级 advisory lock 串行保护，同一工单已有请求执行时返回冲突提示。

| 工作台入口 | 用法 |
| --- | --- |
| `GET /api/tickets/{ticketId}/investigation` | 读取当前调查，尚未启动时返回 `null` |
| `POST /api/tickets/{ticketId}/investigation` | 传当前工单 `revision`，启动或继续调查 |

过期工单版本返回 409，调查服务不可用返回 503。一次请求若在检查点落库后中断，可以先刷新进度，再按当前工单版本重试。

## 表结构和索引

本轮复用 LangGraph 的 PostgreSQL 检查点表。业务工单和分流信息仍由 Spring Boot 管理，检查点用按组织、工单生成的 `thread_id` 关联业务。 [PostgresSaver 表初始化与读取 API](https://reference.langchain.com/python/langgraph.checkpoint.postgres/PostgresSaver)

| 表 | 关键字段或索引 | 用途 |
| --- | --- | --- |
| `checkpoints` | 主键 `(thread_id, checkpoint_ns, checkpoint_id)`，另有 `thread_id` 索引 | 保存状态步骤、JSONB 元数据和前一检查点，支持按调查编号读最新状态 |
| `checkpoint_blobs` | 主键 `(thread_id, checkpoint_ns, channel, version)`，另有 `thread_id` 索引 | 保存工单版本、待补字段等状态通道的版本内容 |
| `checkpoint_writes` | 主键 `(thread_id, checkpoint_ns, checkpoint_id, task_id, idx)`，另有 `thread_id` 索引 | 保存与检查点关联的节点写入，包括中断后继续所需的运行信息 |
| `checkpoint_migrations` | 版本号 `v` 为主键 | 跟踪检查点数据库已应用的迁移 |

## 自测覆盖

- Python 状态图测试覆盖连续两轮补录、紧急人工优先，以及补录后转标准流程。在 `backend` 目录可运行 `python -m unittest investigation.test_workflow -v`。
- Spring Boot 接口测试先检查工单与版本，再访问调查服务，覆盖旧版本、未知工单和服务不可用提示。
- 联调在 Chrome 启动调查并确认待补字段，中途结束 Python 进程，重启后从真实 PostgreSQL 找回相同调查编号。再用两个新版工单分别验证「还缺一项」和「可以进入技术调查」。
