> 🌐 English Version：[🇬🇧 ASSET_EN](./asset_EN.md)

# asset 域 — 文件资产（上传 · 云端/本地双写 · 引用 · 视觉注入）

> 版本：v5.5.3 ｜ 更新：2026-12-31
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`asset` 行）

---

## 1. 一句话

asset 域管理用户的**文件资产**：本地副本落盘（`data/file-assets/`，可配）+ 图片可选上传到 Provider 的 Files API（云端）；维护「资产 ↔ 会话/消息」引用并在引用归零时清理；把图片资产转成 LLM 的 vision 内容块，注入上下文的最后一条 user 消息。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `FileAssetController` | `/api/files/**`（上传、列表、详情、重命名、删除、能力、云端列表/删除、预览） |
| `service` | `FileAssetService`（对外门面） | 上传 / 查询 / 删除 / 引用 / 预览 |
| `service/impl` | `FileAssetServiceImpl`（1191 行） | 双写流程、引用归零级联、orphan 补偿 |
| `mapper` | `FileAssetMapper`、`FileReferenceMapper` | SQL 在 `resources/mapper/asset/` 两个 XML |
| `model` | entity：`FileAsset`、`FileReference`；dto：`FileObject`、`FilePage`、`FileUploadRequest`；vo：`FileAssetVO`、`FilePageVO`、`CloudFileVO`、`CloudFileListVO`、`CloudFileDeleteResultVO` | — |
| `support` | `FileAssetStore`（本地副本，目录逃逸防护）、`FileVisionService`（vision 注入）、`FilesApiClient` / `AbstractFilesApiClient` / `FilesApiClientManager` / `FilesApiException`、`support/impl/DeepSeekFilesApiClient`、`AnthropicFilesApiClient` | 存储、云端客户端、视觉注入 |

## 3. 对外接口（`/api/files`）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/files` | multipart 上传（**≤ 64MB**）：图片（JPEG/PNG/GIF/WebP）→ 本地副本 + 云端 Files API；文档（pdf/word/excel/文本/代码）→ 仅本地存储 |
| GET | `/api/files` | 当前用户全部文件（跨会话，含未引用），游标分页 + 筛选；`withRefs=true` 附带引用 |
| GET | `/api/files/page` | 页码分页（page / pageSize）+ 总数与占用空间统计 |
| GET | `/api/files/{id}` | 单个资产（含引用信息，供历史回显定位） |
| PATCH | `/api/files/{id}` | 重命名（只改本地显示名） |
| DELETE | `/api/files/{id}` | 删除：远端 Files API（404 视为成功）→ 引用 + 记录 + 本地副本 |
| GET | `/api/files/supported` | Files API 能力查询（指定或缺省 Provider） |
| GET | `/api/files/cloud` | 云端文件清单，与本地记录比对标注「已登记 / 仅云端」 |
| DELETE | `/api/files/cloud/{fileId}` | 删除云端文件（幂等：404 视为已删）；本地有同 provider+fileId 记录时联动清理 |
| GET | `/api/files/{id}/preview` | 流式返回本地副本（图片），仅本人可访问 |

## 4. 核心链路

### 4.1 上传（双写与补偿）

流程：**本地副本先落盘 → 远端 Files API 上传（永久保存，不传 `expires_after`）→ 写记录**；任一步失败做补偿清理。

- 图片：`storage_type = cloud`（云端 + 本地副本双写）；
- 文档：`storage_type = local`（仅本地存储，因为 Files API 不解析文档；扩展名白名单 `DOC_EXTENSIONS` 与 `Parser` 支持范围对齐，保证 `chat_attachment` 工具能解析）；
- 限制：单文件 **≤ 64MB**（对齐 DeepSeek Files API 上限）、文件名 / 显示名 ≤ 512、列表单页 ≤ 200。
- 三个上传入口：`upload(MultipartFile, ...)`、`uploadLocalBytes(bytes, ...)`（截图 / 粘贴）、`uploadLocalFile(path, ...)`（已有磁盘文件，不重复读入内存）。

### 4.2 本地副本存储（`FileAssetStore`）

- 目录 `data/file-assets/`（`file-asset.store.dir` 可配），文件名为 `<uuid><ext>`；
- `file_asset.local_path` 只存文件名，目录由 `FileAssetStore` 拼接（存储目录与记录解耦）；
- **目录逃逸防护**：`resolve(storedName)` 归一化后必须 `startsWith(storeDir)`，否则返回 null；
- 保存用**流拷贝**（`getInputStream` + `Files.copy`），不用 `transferTo`（部分容器下会把临时文件移走，导致二次读取失败）。

### 4.3 删除与「引用归零」级联

- 单文件删除：远端删除（404 视为成功）→ 删引用 + 记录 + 本地副本；
- 会话删除：conversation 域收集 `referencedAssetIds(conversationId)` → `clearReferences` → 对受影响资产调用 `cleanupIfUnreferenced(id)`；**引用归零才删本体**；
- **远端删除失败**：记录标 `status = orphan` 并累计 `orphan_retry_count`，由定时任务 `retryOrphanCleanup`（`@Scheduled`，每批 100 条、可开关）重试；连续失败超过阈值（默认 5）升级为 ERROR 告警并保留记录待人工处理。

### 4.4 引用关系（跨域只经门面）

| 方法 | 调用方 | 说明 |
|---|---|---|
| `linkToMessage(fileAssetIds, userId, conversationId, messageId)` | chat | 发送消息时建立引用 |
| `referencesByConversation(conversationId)` | chat | 重建桌面截图消息用 |
| `referencedAssetIds(conversationId)` | conversation | 删会话前收集资产 id |
| `clearReferences(conversationId)` | conversation | 清空会话引用 |

> 其他域**不得直接注入本域 Mapper**（守卫 R2）。

### 4.5 Files API 客户端（`FilesApiClient`）

- 统一接口：`upload` / `list` / `retrieve` / `delete`（同步阻塞），响应归一化为 `FileObject` / `FilePage`，错误统一抛 `FilesApiException`；`supportsVision()` 默认 true；
- `AbstractFilesApiClient` 提供基类（WebClient 调用、字段归一、错误转换）；
- `FilesApiClientManager`：按 **`ProviderRegistry` 档案的 `filesApi` 声明**分派（`deepseek` → `DeepSeekFilesApiClient`，`anthropic` → `AnthropicFilesApiClient`）；**未适配模板返回 null**，**不抛异常也不猜一个客户端**，上层据此走「仅本地存储」；实例缓存 key = `code::baseUrl`（baseUrl 变即重建）；
- 认证头 / 连接池 / 并发限流 / 429·5xx 重试复用 `LLMWebClientManager`；
- 隐私口径：**用户没选的 Provider 绝不替他上传**，绝不把用户文件传到任何第三方云盘。

### 4.6 视觉注入（`FileVisionService`）

- `buildFileBlocks(fileAssetIds, ...)`：Files API 可用 → `{"type":"file","file_id":"..."}`；否则本地副本 base64 降级 `{"type":"image_url","image_url":{"url":"data:<mime>;base64,...","detail":"auto"}}`；
- 限额：单次最多 **8 张图**；base64 降级路径总大小上限 **32MiB**（按 1.37 膨胀系数估算）；仅 JPEG/PNG/GIF/WebP；
- `injectBlocksIntoTurnUserMessage(messages, blocks, anchorText)`：把块注入**本轮那条**用户消息（content 数组化，幂等）；锚点失配时放弃注入并告警——倒序找「最后一条 user」会命中系统续写 / 截图注入消息，那些消息落库只存纯文本、重建不补块，会造成跨轮前缀断裂；
- `appendVisionWarnings(messages, warnings, anchorText)`：失效 / 被跳过的项给文本提示，**不静默丢图**；同样按锚点定位，返回是否改写成功，调用方据此决定是否同步回库（改写与落库必须同锚点）；
- `supportsVisionModel(...)`：模型 vision 能力判定（后端防线，前端拦截的兜底）；内部用 Caffeine 缓存。
- **注入顺序铁律**：数组化必须在所有「字符串注入」（技能 / 附件提示 / 语言指令 / detour）**之后**执行——那些注入以 `(String) msg.get("content")` 强转拼接，提前数组化会 `ClassCastException`。

### 4.7 异常与事务语义

- 控制器统一转换：`NoSuchElementException` → 404，`IllegalArgumentException` → 400，`IllegalStateException` → 500；
- 所有出参脱敏且校验归属（`userId`）；`password*` 类字段不适用于本域，但 `FileAssetVO` 同样不回显本地绝对路径之外的内部信息；
- **含远端 IO 的方法不加 `@Transactional`**（远端网络调用不进事务，由调用链保证顺序）。

## 5. 数据表

| 表 | 关键字段 |
|---|---|
| `file_asset` | `file_id`（远端 ID，local 为 NULL）、`provider_code`、`user_id`、`filename`、`display_name`、`mime_type`（内容魔数判定）、`size`、`local_path`（文件名）、`storage_type`（cloud / local）、`source`（upload / paste）、`status`（active / deleted / orphan）、`orphan_retry_count`、`expires_at`、`created_at` |
| `file_reference` | `file_asset_id`、`conversation_id`、`message_id`、`created_at` |

- **不建数据库外键**：远端删除需要应用层参与，级联由 `FileAssetService` 显式处理；
- 索引：`idx_file_asset_user` / `_fid` / `_status`，`idx_file_ref_asset` / `_conv` / `_msg`。

## 6. 配置

| 键 | 说明 |
|---|---|
| `file-asset.store.dir` | 本地副本目录（默认 `data/file-assets`） |
| `file-asset.orphan-cleanup.*` | orphan 补偿：`enabled`、`interval-ms`（默认 30 分钟）、`initial-delay-ms`（默认 2 分钟）、`max-retries`（默认 5） |

## 7. 依赖与协作

- 允许依赖（`asset` 行）：`llm`、`workspace`、`ops`、`platform`（Files API 能力判据来自 llm 的 `ProviderRegistry` / `LLMWebClientManager`）。
- 被依赖：`chat`（上传 / 引用 / 视觉注入）、`conversation`（删会话级联）、`tool`（`chat_attachment` 读附件）、`agent`、`workspace` 等。

## 8. 测试

| 测试 | 关注点 |
|---|---|
| `asset/mapper/FileAssetMapperXmlTest` | 两个 Mapper XML 与接口一致性 |

（视觉块协议转换另由 llm 域的 `AdapterVisionMatrixTest` 覆盖。）

## 9. 改动注意

- 上传是「本地先落盘 → 远端 → 写记录」的顺序，失败必须补补偿清理，不要把顺序倒过来；
- Files API 未适配模板返回 **null**（不是异常、不是默认客户端）——这是隐私口径；
- 文档类只走本地存储，图片才走云端；
- `FileVisionService` 的数组化顺序不能提前（会 `ClassCastException`），且失效项要留提示；
- 删除链路里「404 视为成功」和 orphan 补偿别删；
- 本地路径解析必须保留 `startsWith(storeDir)` 的逃逸校验。
