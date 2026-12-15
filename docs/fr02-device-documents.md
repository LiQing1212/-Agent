# FR-02 设备资料检索与引用

## 怎样体验

当前资料目录收录两条 Original Prusa MK4S 负载传感器报警的官方知识库文章。应用固定了文章的标题、章名、链接和中文摘要，方便在工单里回看出处。`catalog-v1` 是本站收录版本。厂商网页可以继续更新，保存的引用快照仍保留查询时的元数据和摘要。 [Loadcell Timeout 官方原文](https://help.prusa3d.com/article/loadcell-timeout-31528-core-one-35528-core-one-l-26528-mk4s-36528-core-one-indx-13528-mk4-27528-mk3-9s-21528-mk3-9_405757?product=mk4s) [Loadcell Tare Error 官方原文](https://help.prusa3d.com/article/loadcell-tare-error-31524-core-one-35524-core-one-l-26524-mk4s-13524-mk4-27524-mk3-9s-21524-mk3-9_405725?product=mk4s)

在工单里保存设备型号 `PRUSA_MK4S`（也可输入 `Prusa MK4S`），打开「设备资料」。

| 输入或场景 | 应看到的结果 |
| --- | --- |
| `26528` | 直接命中 Loadcell Timeout，回看 `What happened?` 章节 |
| `设备一直收不到测量样本` | 开启 BGE-M3 后，语义匹配 Loadcell Timeout |
| `负载传感器归零失败` | 开启 BGE-M3 后，Loadcell Tare Error 排在第一 |
| `电脑如何安装办公软件` | 开启 BGE-M3 后，查无匹配资料，无证据编号 |
| 另一机型查 `26528` | 查无该机型的匹配资料 |
| 停止本地模型，再输入故障描述 | 本次检索失败，仍记录查询历史；已保存的引用仍可查看 |

## 启动 BGE-M3 和 pgvector

本机模型包在 `D:/heima/PythonAI/资料&软件/edurag/bge-m3.zip`。已提取的 ONNX 文件位于本地 `backend/target/bge-m3/onnx`，属于构建目录。新环境从模型包提取 `bge-m3/onnx/` 内的文件，保留 `model.onnx`、外部权重、常量文件和 `tokenizer.json` 的相对位置。仓库提供的是推理代码，模型权重由各环境自行提供。 [BAAI BGE-M3 模型说明](https://huggingface.co/BAAI/bge-m3)

用具有 `numpy`、`onnxruntime`、`tokenizers` 的 Python 环境。当前电脑实测可用的是 Conda 的 `edu_rag` 环境。下面从仓库根目录分别启动模型与业务后端。

```powershell
cd backend
python tools/bge_m3_server.py --model-dir target/bge-m3/onnx
```

本地模型监听 `127.0.0.1:18085`。可以访问 `/health` 核对模型名和 1024 维向量。若改了端口，业务服务需同时配置 `AFTERCARE_DOCUMENTS_EMBEDDING_URL`。

准备一套安装 pgvector 的 PostgreSQL，在当前终端注入数据库口令，然后启动 Spring Boot。

```powershell
cd backend
$env:AFTERCARE_STORAGE = 'postgres'
$env:AFTERCARE_POSTGRES_URL = 'jdbc:postgresql://127.0.0.1:5432/aftercare'
$env:AFTERCARE_POSTGRES_USER = 'aftercare'
$env:AFTERCARE_POSTGRES_INITIALIZE = 'true'
$env:AFTERCARE_EVIDENCE_DEMO_ENABLED = 'true'
$env:AFTERCARE_DOCUMENTS_SEMANTIC_ENABLED = 'true'
mvn spring-boot:run
```

本地初始化模式会依次应用 `ticket-history.sql` 和 `device-document-vectors.sql`。业务账号若没有安装扩展或建表权限，可让数据库管理员先应用脚本，并用 `AFTERCARE_POSTGRES_INITIALIZE=false` 启动。前端沿用 [本地运行方式](../README.md)。使用文件存储做轻量演示时，启用 `AFTERCARE_EVIDENCE_DEMO_ENABLED` 即可体验报警码和关键词查询。

## 技术实现

1. Vue 发送工单版本和查询词。Spring Boot 从已保存的工单读取机型，在本地目录里取同机型资料。Agent 通过 MCP 走同一逻辑。
2. 查询中有五位报警码时，直接匹配厂商码。普通故障描述交给本机 Python 进程。它通过 ONNX Runtime 执行 BGE-M3，输出经过归一化的 1024 维向量。
3. Java 首次遇到当前组织、机型和内容版本时，把资料摘要等索引文本向量化并保存在 pgvector。再次查询会复用资料向量。数据库在当前组织、机型、模型和活跃目录范围内，按精确余弦距离排序并返回最多五条；低于配置阈值的结果不留作证据。默认相似度阈值为 0.52，当前样本用于演示召回行为。
4. Spring Boot 把本次检索方法、状态和引用快照保存在工单版本下。回看时读快照，原文可从页面打开。模型进程或向量存储出错会记录 `FAILED`；搜索成功但没有达到阈值的适用资料记录 `NOT_FOUND`。

| 入口 | 用法 |
| --- | --- |
| `POST /api/tickets/{id}/document-queries` | 传 `revision` 和 `searchText`，返回查询编号、状态、检索方式和引用列表 |
| `GET /api/tickets/{id}/document-queries` | 最近 30 次查询，包含历史工单版本 |
| `GET /api/tickets/{id}/document-evidence/{evidenceId}` | 回看该工单的资料引用快照 |
| MCP `search_device_documents` | 传 `ticketId`、`revision`、`searchText`，沿用 [授权配置](fr02-order-evidence.md) |

## 表结构与索引

| 表 | 字段和索引 | 设计理由 |
| --- | --- | --- |
| `aftercare_device_document_query` | 主键 `(org_id, query_id)`；`ticket_id`、`ticket_revision` 外键关联工单版本；`device_model`、`status`、`queried_at` 和 `snapshot JSONB` | 每次查询留一条记录。快照记录查询词、检索方式、原因和多个资料出处 |
| 同上 | 唯一键 `(org_id, evidence_id)`；历史索引 `(org_id, ticket_id, queried_at DESC, query_id DESC)` | 查到资料才生成证据编号。支持按工单查询历史与按编号回看 |
| `aftercare_device_document_vector` | 主键 `(org_id, device_model, embedding_model, chunk_key)`；`embedding vector(1024)` | 同一资料更新摘要、关键词、版本或出处后，内容哈希会变，可隔离新旧向量。主键限制检索候选；小目录使用精确余弦距离计算 |

## 自测范围

Java 测试核对资料字段、机型约束、错误报警码、版本冲突、工单和组织隔离。语义联调用本机 BGE-M3 和真实 pgvector，检查相近描述、无关描述和模型不可用的不同结果。工作台通过浏览器验证搜词、显示章节和回看原文入口。MCP 联调检查工具注册与单工单授权。
