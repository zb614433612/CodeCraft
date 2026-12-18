> 🌐 English Version：[🇬🇧 P2P_EN](./p2p_EN.md)

# p2p 域 — 点对点互联（直连 · 认证 · 聊天/文件 · 远程 Agent）

> 版本：v5.1.6 ｜ 更新：2026-12-18
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`p2p` 行）

---

## 1. 一句话

p2p 域让两台 CodeCraft 通过 **IPv6 TCP 直连**互联：TLS（自签证书 + TOFU 指纹）+ **人工确认 / 私钥签名**双阶段认证；连接后可以互发聊天消息、互传文件、互调 Agent；信令通过 `p2p://` 连接串或二维码交换，无需中心服务器。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `P2pController` | `/api/p2p/**`（32 个端点） |
| `config` | `P2pConfig` | `p2p.*` 配置绑定 |
| `protocol` | `MessageFrame`、`MessageType`、`P2pConstants`、`P2pAuthAttributes`；`codec/MessageFrameDecoder`、`MessageFrameEncoder` | 帧格式与类型枚举、连接认证属性、Netty 编解码器 |
| `connection` | `P2pServer`、`P2pClient`、`P2pConnectionManager`、`ConnectionPool`、`PeerInfo` | Netty 监听 / 拨号、连接池、心跳、自动重连 |
| `security` | `P2pTlsManager`、`P2pAuthProtocol`、`P2pCrypto` | 自签证书与 TLS、6 位核对短码 / 签名验签、AES-GCM 工具 |
| `auth` | `P2pConnectionAuthService`、`PendingConnectionStore` | 连接认证（人工确认 + 公钥签名）、待确认请求队列 |
| `address` | `Ipv6AddressCollector` | 采集可用 IPv6 地址、生成本机 Peer ID |
| `signaling` | `ConnectionStringUtil`、`QrCodeSignaling`、`SignalingData` | `p2p://` 连接串（及压缩形态）生成 / 解析、二维码 |
| `message` | `MessageRouter`、`MessageHandler`、`HandshakeHandler`、`ChatMessageHandler`、`FileTransferHandler`、`DisconnectNotifyHandler` | 按消息类型路由与各处理器 |
| `service` | `FileTransferManager`、`P2pChatService`、`P2pPeerService`(+impl) | 文件接收组装、聊天记录、已知节点 |
| `agent` | `P2pAgentService`、`AgentAuthGrantHandler`、`AgentAuthCancelHandler`、`AgentInvokeHandler`、`AgentResponseHandler` | 远程 Agent 授权与调用 |
| `mapper` | `P2pKnownPeerMapper`、`P2pChatMessageMapper`、`P2pAgentAuthorizationMapper`、`P2pAgentConversationMapper` | SQL 在 `resources/mapper/p2p/`（4 个 XML） |
| `model` | entity：`P2pKnownPeer`、`P2pChatMessage`、`P2pAgentAuthorization`、`P2pAgentConversation` | — |

## 3. 对外接口（`/api/p2p`，32 个端点）

| 分组 | 端点 | 说明 |
|---|---|---|
| 本机信息 | `GET/POST /name`、`GET /status`、`GET /address` | 自定义本机名称、运行状态、本机连接地址 |
| 信令 | `POST /qrcode`、`POST /qrcode/parse` | 生成二维码（含连接串）、解析连接串 |
| 连接管理 | `POST /connect`、`POST /disconnect/{peerId}`、`POST /reconnect/{peerId}`、`DELETE /peer/{peerId}`、`GET /peers`、`PUT /peer/{peerId}/remark` | 拨号、断开、重连、移除节点、在线节点列表、备注 |
| 连接认证 | `GET /auth/pending`、`POST /auth/pending/{id}/approve`、`POST /auth/pending/{id}/reject`、`GET /auth/trusted`、`DELETE /auth/trusted/{peerId}`、`GET /auth/outgoing` | 待确认请求、同意 / 拒绝、已信任设备、本机等待对端确认的核对码 |
| 消息与文件 | `POST /send/{peerId}`、`POST /send-file/{peerId}`、`GET /file/{peerId}/{transferId}`、`GET /file/{peerId}/{transferId}/thumbnail`、`POST /file/{peerId}/{transferId}/open-dir`、`GET /file/{peerId}/{transferId}/progress`、`GET /messages/{peerId}`、`GET /messages/{peerId}/history`、`DELETE /messages/{peerId}` | 发消息、发文件、取接收文件 / 缩略图 / 进度 / 打开目录、聊天记录与历史、清空 |
| 远程 Agent | `POST /agent-auth/grant/{peerId}`、`POST /agent-auth/cancel/{peerId}`、`GET /agent-auth/sent/{peerId}`、`GET /agent-auth/received/{peerId}`、`POST /agent/invoke/{peerId}` | 授权 / 取消授权、我发起的 / 收到的授权、调用对端 Agent |

## 4. 核心链路

### 4.1 协议与传输

- Netty TCP（IPv6 监听）：魔数 `0xCCCC`、协议版本 `0x01`、**最大帧 10MB**；`MessageFrameDecoder` / `MessageFrameEncoder` 编解码；
- `MessageType` 16 种：`HEARTBEAT(0x00)`、`HANDSHAKE`、`FILE_TRANSFER`、`CHAT_MESSAGE`、`CODE_SYNC`、`REMOTE_SHELL`、`SNAPSHOT_SHARE`、`DISCONNECT_NOTIFY`、`AGENT_AUTH_GRANT`、`AGENT_AUTH_CANCEL`、`AGENT_INVOKE`、`AGENT_RESPONSE`、`CONNECT_REQUEST`、`AUTH_CHALLENGE`、`CONNECT_RESULT`；
- 心跳：`IdleStateHandler` 15 秒发心跳、60 秒超时判对端离线；重连指数退避 1 秒 → 60 秒；
- `ConnectionPool` 维护 channel ↔ peerId；`P2pServer` 默认监听 9527，`P2pConnectionManager` 管 Server / Client 生命周期。

### 4.2 地址与信令

- `Ipv6AddressCollector` 遍历网卡，优先 **公网 GUA（2000::/3）**，其次 **ULA（fc00::/7）**，跳过回环 / 未启用接口；
- 本机 `peerId` = SHA-256 十六进制（64 字符）；
- 连接串格式：`p2p://[2001:db8::1]:9527?peerId=xxx&fp=yyy&key=zzz`（`fp` = 证书指纹，`key` 可选，URL 编码）；
- 另提供**压缩连接串**（Base64(JSON `p/a/f/k`)，便于手动输入）；二维码 300×300 像素。

### 4.3 TLS 与信任模型

- `P2pTlsManager`：BouncyCastle 生成 RSA 2048 自签证书（有效期 365 天），存 `data/p2p/certs/`（`p2p-keystore.jks`、`p2p-cert.der`）；
- 信任用 **TOFU（首次使用即信任）+ 指纹校验**（连接串里带 `fp`）。

### 4.4 连接认证（人工确认 + 公钥签名，两阶段）

```
首次连接（设备未信任）：
  客户端 CONNECT_REQUEST(peerId, 公钥, 随机数) ──▶ 服务端
  服务端 AUTH_CHALLENGE(服务端随机数) ──────────▶ 客户端
  双方各自算出同一个 6 位核对码 → 本机用户核对后点「允许」
  客户端 CONNECT_REQUEST(签名) ───────────────▶ 服务端验签
  服务端 CONNECT_RESULT(accepted) ────────────▶ 客户端（此后才放行业务帧）

后续连接（设备已信任）：
  同样挑战-签名流程，服务端验签通过直接放行，不再弹窗
```

- **短码为什么防中间人**：短码由「双方证书指纹 + 双方随机数」共同算出（比较后排序拼接，保证两端算出同一值，`P2pAuthProtocol.shortCode`）；中间人没有两边私钥、控制不了双方随机数；
- **已授权设备冒充不了**：每次连接用私钥对「客户端随机数:服务端随机数」签名（SHA256withRSA），服务端用信任表里的公钥验签；
- 客户端等待对端确认超时 **30 秒**（`AUTH_TIMEOUT_SECONDS`）；待确认请求放 `PendingConnectionStore`，信任结果存 `p2p_known_peer`（`trusted=1` + `public_key`）；
- **认证闸门**（`MessageRouter.channelRead`）：「连上什么都做不了」就靠这一条——**未认证连接只允许 `CONNECT_REQUEST` / `AUTH_CHALLENGE` / `CONNECT_RESULT` 三种帧**，其余（聊天注入、伪造授权、调 Agent、文件传输）一律 `ctx.close()`；认证成功后 `AUTHENTICATED=true` 才放行业务帧。

### 4.5 消息路由

`MessageRouter` 按 `MessageType` 分发 `MessageHandler`（`registerHandler` / `unregisterHandler`）；`HEARTBEAT` 由 `IdleStateHandler` 处理直接跳过；未注册类型走 `fallbackListener`。`DisconnectNotifyHandler`：主动断开前告知对方，避免对方无谓重连。

### 4.6 聊天与文件传输

- `P2pChatService` 落库 `p2p_chat_message`；历史查询**单次上限 200 条**（原 limit 默认 50 无上限，传百万级会把整表读进内存）；
- `FileTransferManager` 接收会话：`FILE_META` 建会话 → `FILE_CHUNK` 组装 → `FILE_COMPLETE` 落盘；分块 1MB，最大文件 **2GB**（分块上限 8192），单块上限 8MB，传输超时 **120 秒**；图片生成缩略图（最大宽 400）；
- **路径安全**：`peerId`（来自 HANDSHAKE）与 `transferId`（来自 FILE_META）都是对端可控字符串，必须经 `sanitizePathSegment`（字符白名单 + 长度 ≤64）校验后才拼路径——否则对端传 `..\..\..` 或绝对路径即可路径穿越；非法直接 `failed`、不建任何目录；
- 接收目录 `data/p2p/received`；图片通道上限 20MB（`MAX_IMAGE_SIZE`）。

### 4.7 远程 Agent（`P2pAgentService`）

- **授权**：双方各存一份方向相反的记录（`sent` = 我授权给对方，`received` = 对方授权给我），唯一索引 `(peer_id, agent_config_id, direction)`；
- **取消授权**：先更新本地 DB，再 best-effort 通知对方；
- **调用校验**：收到 `AGENT_INVOKE` 时必须查**本地授权**，非 `active` 一律拒绝；
- **上下文继承**：`p2p_agent_conversation`（`peer_id + agent_config_id → conversation_id`）让同一对端 + 同一 Agent 的调用延续同一会话；
- 请求 / 响应走 `AGENT_INVOKE` / `AGENT_RESPONSE` 帧；`pendingInvocations`（requestId → CompletableFuture）等待响应，AI 调用超时 180 秒。

## 5. 数据表

| 表 | 关键字段 / 索引 |
|---|---|
| `p2p_known_peer` | `peer_id`（PK）、`name`、`remark`、`address`、`cert_fingerprint`、`public_key`、`trusted`、`permissions`（默认 `chat,file,agent`）、`first_connected_at` / `last_connected_at`、`connect_count` |
| `p2p_chat_message` | `peer_id`、`sender_name`、`content`、`direction`、`message_type`（chat / file / agent…）、`agent_config_id` / `agent_name`、文件字段（`file_name` / `file_size` / `mime_type` / `file_category` / `transfer_id` / `file_status` / `local_path`）、`created_at`；索引 `idx_p2p_msg_peer`、`idx_p2p_msg_time` |
| `p2p_agent_authorization` | `peer_id`、`agent_config_id`、`agent_name` / `agent_description` / `agent_avatar`（冗余）、`user_id`、`direction`（sent / received）、`status`（active / cancelled）、`created_at` / `cancelled_at`；唯一索引 `uk_paa_peer_agent_dir` |
| `p2p_agent_conversation` | `peer_id`、`agent_config_id`、`conversation_id`、`created_at` / `updated_at`；唯一索引 `uk_pac_peer_agent` |

## 6. 配置（`application.yml` → `p2p.*`）

| 键 | 默认 | 说明 |
|---|---|---|
| `enabled` | `true` | 是否启用 P2P |
| `port` | `9527` | IPv6 TCP 监听端口 |
| `heartbeat-interval` / `heartbeat-timeout` | `15` / `60` | 心跳间隔 / 超时判离线（秒） |
| `reconnect-base-delay` / `reconnect-max-delay` | `1` / `60` | 重连指数退避（秒） |
| `max-frame-length` | `10485760` | 最大消息帧（10MB） |
| `cert-validity-days` / `cert-dir` | `365` / `data/p2p/certs` | 自签证书有效期与目录 |
| `peer-cache-expire-minutes` | `5` | 在线节点缓存过期 |

## 7. 依赖与协作

- 允许依赖（`p2p` 行）：`chat`（`DeepSeekService` 执行远程 Agent 调用、`PendingQuestionStore`）、`conversation`、`agent`（`AgentConfigService`）、`ops`（`ConfigService`、`UserService`）、`platform`。
- 被依赖：按矩阵仅 `ops` 被允许依赖 p2p（目前无引用）；p2p 是**被动接入**域，其余业务域不直接依赖它。

## 8. 测试

| 测试 | 关注点 |
|---|---|
| `p2p/mapper/P2pMapperXmlTest` | 4 个 Mapper XML 与接口一致 |
| `p2p/security/P2pAuthProtocolTest` | 6 位短码、签名验签、公钥编解码 |
| `p2p/service/PathTraversalTest` | 文件接收路径穿越防护 |

## 9. 改动注意

- **认证闸门不能放宽**：未认证连接只允许 `CONNECT_REQUEST` / `AUTH_CHALLENGE` / `CONNECT_RESULT`，其他帧一律断开；
- 短码必须由「双方指纹 + 双方随机数」排序拼接算出，两端才能一致；已信任设备必须校验私钥签名；
- `sanitizePathSegment` 白名单与长度上限不能去掉（防路径穿越）；收件目录只允许 `data/p2p/received`；
- 历史消息 `MAX_PAGE_LIMIT = 200`，不要再放开成无上限；
- 远程 Agent 收到 `AGENT_INVOKE` 必须查本地 `active` 授权，不可信任对端自述；
- 帧大小、心跳、重连退避等常量集中在 `P2pConstants`，改默认值要同步 `application.yml` 与类型校验。
