# FR-03 调查任务异步投递与恢复

## 怎样体验

1. 开启异步模式，启动数据库、调查 API、业务服务和工作台。先创建一张复杂工单，留空设备型号。
2. 在「调查进度」点击「启动调查」。后台进程停着时，页面显示「任务已排队」。同版本重复提交沿用原任务。
3. 启动后台进程。工作台自动刷新，显示调查进入「等待补录」。
4. 在工单表单补录并保存，再点「继续原调查」。新版工单有自己的后台任务编号，调查编号沿用第一轮。

队列也用于异步恢复调查流程。若要在资料齐全后自动调用 MCP 工具，请按 [多轮自动取证说明](fr03-agent-evidence.md) 配置。

## 技术实现

1. **Spring Boot / FastAPI** 在提交时校验版本，把可信的工单版本、分流队列和待补字段写入 PostgreSQL。接口返回 HTTP 202 和任务编号。此时已经有一份可查的任务记录，Redis 暂时不可用也可以先排队。
2. **后台 Python 进程** 定期找需要投递的 PostgreSQL 任务，在 Redis Stream 里只发任务 UUID。把 PostgreSQL 任务表也用作待投递表，避免 API 在写库与发消息之间退出时丢单。若后台发完消息但没更新数据库便退出，允许重新发布，消费者会按任务 UUID 去重。
3. **Redis Streams** 通过消费者组把消息分给后台进程。进程崩溃时，已领取而未确认的消息仍能由另一个进程重新接管。后台先保存执行结果，再用 `XACK` 确认消息。已完成任务再次收到消息时会直接确认，同一个调查检查点不会再前进一次。 [Redis XREADGROUP](https://redis.io/docs/latest/commands/xreadgroup/) [Redis XAUTOCLAIM](https://redis.io/docs/latest/commands/xautoclaim/)
4. **LangGraph / PostgreSQL** 沿用原调查的线程编号，继续已有检查点。同一任务靠事务外的会话级 advisory lock 防止两个进程同时运行，连接关闭时释放。旧任务已落后于新版本时，后台会标记「已被更新版本替代」。处理失败会登记原因，最多自动执行三次失败尝试，耗尽后可从工作台重试该任务。

未结束的任务发布后如果仍没完成，每隔至少 60 秒允许补发一次。Redis 消息丢失时，后台可以按 PostgreSQL 任务记录补投。消费者接管普通未确认消息的空闲阈值为 15 秒。数据库任务记录是状态依据，Redis 消息确认后可以移除。请为这份 Stream 保留独立的键，由本模块的一个消费者组消费。

## 启动与接口

使用 PostgreSQL、Redis 6.2+ 和 Python 3.11+。自测使用真实 Redis 7.2.3 和 PostgreSQL 17。先按 [调查启动与恢复说明](fr03-investigation-intake.md) 安装依赖并设置 PostgreSQL DSN 与服务令牌。

在 `backend` 目录启动调查 API，打开异步模式。

```powershell
$env:AFTERCARE_INVESTIGATION_ASYNC_ENABLED = 'true'
python -m uvicorn investigation.app:app --host 127.0.0.1 --port 18089
```

打开另一个终端，在 `backend` 目录启动后台进程。它使用和 API 相同的 `AFTERCARE_INVESTIGATION_DSN`。如 Redis 需要口令，把认证信息放在本机的 Redis 连接环境变量中。

```powershell
$env:AFTERCARE_INVESTIGATION_REDIS_URL = 'redis://127.0.0.1:6379/0'
python -m investigation.worker
```

Spring Boot 和 Vue 沿用原启动方式。可用 `AFTERCARE_INVESTIGATION_STREAM` 指定专用 Stream 键，默认 `aftercare:investigation:tasks`。异步开关默认关闭，旧的同步本地演示可继续使用。

| 工作台接口 | 异步行为 |
| --- | --- |
| `POST /api/tickets/{ticketId}/investigation` | 传入已保存的工单 `revision`，返回 HTTP 202、`task` 回执和已有调查进度 |
| `GET /api/tickets/{ticketId}/investigation` | 返回最近工单版本的任务回执和检查点。首次任务尚未执行时可只有 `task` |

## 表结构与索引

新增 `aftercare_investigation_task`。LangGraph 检查点表照常保存调查执行位置。

| 字段或索引 | 作用 |
| --- | --- |
| `task_id` UUID 主键 | 任务编号。Redis 只传这个编号，后台再从数据库取可信输入 |
| `(org_id, ticket_id, ticket_revision)` 唯一键 | 同一组织、工单和版本只对应一条任务记录。也可用来查询工单最近的任务 |
| `input` JSONB | 保存 Spring Boot 查到的工单版本、分流、队列和待补字段 |
| `status`、`failure_count`、`last_error` | 保存排队、运行、完成、失败或被替代的状态，以及失败次数和原因 |
| `available_at`、`publish_after`、`created_at`、`updated_at` | 控制重试与补投时间，并记录变更时间 |
| 部分索引 `(publish_after, created_at)` | 只覆盖 `QUEUED` 和 `RUNNING`，让后台快速找到到期任务 |

## 自测范围

- Python 单测核对重复消息、另一进程持有锁、旧版本和无法保存回执的处理。
- 浏览器和真 Redis、PostgreSQL 联调验证先写任务、后启动 Redis，消费者领取后退出、未确认消息重领，调查服务重启后继续补录，以及重复投递得到原任务结果。
