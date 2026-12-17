> 🌐 中文版：[🇨🇳 P2P](./p2p.md)

# p2p domain — peer-to-peer connectivity (direct link · auth · chat/files · remote agents)

> Version: v5.1.2 ｜ Updated: 2026-12-17
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `p2p` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The p2p domain links two CodeCraft instances over **IPv6 TCP**: TLS (self-signed cert + TOFU fingerprint) plus two-phase **human confirmation / private-key signature** authentication. Once connected, peers chat, exchange files and invoke each other's agents. Signalling uses `p2p://` connection strings or QR codes — no central server.

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `P2pController` | `/api/p2p/**` (32 endpoints) |
| `config` | `P2pConfig` | `p2p.*` binding |
| `protocol` | `MessageFrame`, `MessageType`, `P2pConstants`, `P2pAuthAttributes`; `codec/MessageFrameDecoder`, `MessageFrameEncoder` | frame format and type enum, auth attributes, Netty codecs |
| `connection` | `P2pServer`, `P2pClient`, `P2pConnectionManager`, `ConnectionPool`, `PeerInfo` | Netty listen/dial, pool, heartbeat, auto reconnect |
| `security` | `P2pTlsManager`, `P2pAuthProtocol`, `P2pCrypto` | self-signed cert & TLS, 6-digit code / sign & verify, AES-GCM helpers |
| `auth` | `P2pConnectionAuthService`, `PendingConnectionStore` | connection auth (manual confirm + public-key signature), pending queue |
| `address` | `Ipv6AddressCollector` | collect usable IPv6 addresses, derive local Peer ID |
| `signaling` | `ConnectionStringUtil`, `QrCodeSignaling`, `SignalingData` | `p2p://` string (and compact form) build/parse, QR code |
| `message` | `MessageRouter`, `MessageHandler`, `HandshakeHandler`, `ChatMessageHandler`, `FileTransferHandler`, `DisconnectNotifyHandler` | routing by message type and handlers |
| `service` | `FileTransferManager`, `P2pChatService`, `P2pPeerService`(+impl) | inbound file assembly, chat history, known peers |
| `agent` | `P2pAgentService`, `AgentAuthGrantHandler`, `AgentAuthCancelHandler`, `AgentInvokeHandler`, `AgentResponseHandler` | remote agent authorization and invocation |
| `mapper` | `P2pKnownPeerMapper`, `P2pChatMessageMapper`, `P2pAgentAuthorizationMapper`, `P2pAgentConversationMapper` | SQL in `resources/mapper/p2p/` (4 XMLs) |
| `model` | entity: `P2pKnownPeer`, `P2pChatMessage`, `P2pAgentAuthorization`, `P2pAgentConversation` | — |

## 3. HTTP API (`/api/p2p`, 32 endpoints)

| Group | Endpoints | Notes |
|---|---|---|
| Local info | `GET/POST /name`, `GET /status`, `GET /address` | local display name, status, connection address |
| Signalling | `POST /qrcode`, `POST /qrcode/parse` | QR code (with connection string), parse connection string |
| Connections | `POST /connect`, `POST /disconnect/{peerId}`, `POST /reconnect/{peerId}`, `DELETE /peer/{peerId}`, `GET /peers`, `PUT /peer/{peerId}/remark` | dial, disconnect, reconnect, remove peer, online peers, remark |
| Connection auth | `GET /auth/pending`, `POST /auth/pending/{id}/approve`, `POST /auth/pending/{id}/reject`, `GET /auth/trusted`, `DELETE /auth/trusted/{peerId}`, `GET /auth/outgoing` | pending requests, approve/reject, trusted devices, codes this machine is waiting on |
| Messages & files | `POST /send/{peerId}`, `POST /send-file/{peerId}`, `GET /file/{peerId}/{transferId}`, `GET /file/{peerId}/{transferId}/thumbnail`, `POST /file/{peerId}/{transferId}/open-dir`, `GET /file/{peerId}/{transferId}/progress`, `GET /messages/{peerId}`, `GET /messages/{peerId}/history`, `DELETE /messages/{peerId}` | send message/file, fetch received file / thumbnail / progress / open dir, chat history, clear |
| Remote agents | `POST /agent-auth/grant/{peerId}`, `POST /agent-auth/cancel/{peerId}`, `GET /agent-auth/sent/{peerId}`, `GET /agent-auth/received/{peerId}`, `POST /agent/invoke/{peerId}` | grant / cancel, sent / received authorizations, invoke remote agent |

## 4. Key flows

### 4.1 Protocol and transport

- Netty TCP (IPv6 listener): magic `0xCCCC`, version `0x01`, **max frame 10MB**; `MessageFrameDecoder` / `MessageFrameEncoder`;
- 16 `MessageType`s: `HEARTBEAT(0x00)`, `HANDSHAKE`, `FILE_TRANSFER`, `CHAT_MESSAGE`, `CODE_SYNC`, `REMOTE_SHELL`, `SNAPSHOT_SHARE`, `DISCONNECT_NOTIFY`, `AGENT_AUTH_GRANT`, `AGENT_AUTH_CANCEL`, `AGENT_INVOKE`, `AGENT_RESPONSE`, `CONNECT_REQUEST`, `AUTH_CHALLENGE`, `CONNECT_RESULT`;
- Heartbeat: `IdleStateHandler` sends every 15s, times out at 60s; reconnect backoff 1s → 60s exponentially;
- `ConnectionPool` maps channel ↔ peerId; `P2pServer` listens on 9527 by default; `P2pConnectionManager` owns server/client lifecycle.

### 4.2 Addresses and signalling

- `Ipv6AddressCollector` walks interfaces, preferring **global unicast GUA (2000::/3)** then **ULA (fc00::/7)**, skipping loopback / down interfaces;
- local `peerId` = SHA-256 hex (64 chars);
- connection string format: `p2p://[2001:db8::1]:9527?peerId=xxx&fp=yyy&key=zzz` (`fp` = cert fingerprint, optional URL-encoded `key`);
- a **compact form** is also available (Base64 of JSON `p/a/f/k`) for manual entry; QR code 300×300.

### 4.3 TLS and trust model

- `P2pTlsManager`: BouncyCastle self-signed RSA 2048 certificate (365 days), stored under `data/p2p/certs/` (`p2p-keystore.jks`, `p2p-cert.der`);
- trust is **TOFU (trust on first use) + fingerprint check** (the connection string carries `fp`).

### 4.4 Connection auth (manual confirm + public-key signature, two phases)

```
First connection (untrusted device):
  client CONNECT_REQUEST(peerId, public key, nonce) ──▶ server
  server AUTH_CHALLENGE(server nonce) ───────────────▶ client
  both sides compute the same 6-digit code → local user checks and clicks "allow"
  client CONNECT_REQUEST(signature) ─────────────────▶ server verifies
  server CONNECT_RESULT(accepted) ───────────────────▶ client (business frames allowed from now on)

Subsequent connections (trusted device):
  same challenge-signature flow, server accepts on valid signature without a popup
```

- **Why the short code defeats MITM**: it is derived from "both certificate fingerprints + both nonces" (sorted before concatenation so both ends compute the same value, `P2pAuthProtocol.shortCode`); an attacker has neither private key and cannot control both nonces;
- **Why trusted devices cannot be impersonated**: every connection signs "client nonce:server nonce" with the private key (SHA256withRSA) and the server verifies against the public key stored in the trust table;
- client waits up to **30 seconds** for the peer's confirmation (`AUTH_TIMEOUT_SECONDS`); pending requests live in `PendingConnectionStore`, trust results in `p2p_known_peer` (`trusted=1` + `public_key`);
- **auth gate** (`MessageRouter.channelRead`): this single rule makes "connected but can do nothing" true — **unauthenticated connections may only send `CONNECT_REQUEST` / `AUTH_CHALLENGE` / `CONNECT_RESULT`**; anything else (chat injection, forged authorization, agent invocation, file transfer) triggers `ctx.close()`; only after `AUTHENTICATED=true` are business frames let through.

### 4.5 Message routing

`MessageRouter` dispatches by `MessageType` to `MessageHandler`s (`registerHandler` / `unregisterHandler`); `HEARTBEAT` is handled by `IdleStateHandler` and skipped here; unknown types go to `fallbackListener`. `DisconnectNotifyHandler` tells the peer before an intentional disconnect so it does not reconnect needlessly.

### 4.6 Chat and file transfer

- `P2pChatService` persists `p2p_chat_message`; history queries are **capped at 200 rows** (the old `limit` defaulted to 50 with no cap — a million-row request pulled the whole table into memory);
- `FileTransferManager` receiver sessions: `FILE_META` opens a session → `FILE_CHUNK` assembles → `FILE_COMPLETE` finalizes; 1MB chunks, max file **2GB** (8192 chunks), max chunk 8MB, transfer timeout **120s**; images get a thumbnail (max width 400);
- **Path safety**: `peerId` (from HANDSHAKE) and `transferId` (from FILE_META) are peer-controlled strings; both must pass `sanitizePathSegment` (character whitelist + length ≤ 64) before being joined into a path — otherwise `..\..\..` or an absolute path performs path traversal; invalid input fails immediately without creating any directory;
- receive directory `data/p2p/received`; image channel limit 20MB (`MAX_IMAGE_SIZE`).

### 4.7 Remote agents (`P2pAgentService`)

- **Authorization**: each side stores its own record with opposite direction (`sent` = I granted the peer, `received` = the peer granted me), unique index `(peer_id, agent_config_id, direction)`;
- **Cancel**: update local DB first, then notify the peer best-effort;
- **Invocation check**: on `AGENT_INVOKE`, the local authorization must be checked — anything not `active` is rejected;
- **Context inheritance**: `p2p_agent_conversation` (`peer_id + agent_config_id → conversation_id`) keeps calls to the same peer+agent in one conversation;
- request/response use `AGENT_INVOKE` / `AGENT_RESPONSE`; `pendingInvocations` (requestId → CompletableFuture) awaits the response with an AI timeout of 180s.

## 5. Tables

| Table | Key columns / indexes |
|---|---|
| `p2p_known_peer` | `peer_id` (PK), `name`, `remark`, `address`, `cert_fingerprint`, `public_key`, `trusted`, `permissions` (default `chat,file,agent`), `first_connected_at` / `last_connected_at`, `connect_count` |
| `p2p_chat_message` | `peer_id`, `sender_name`, `content`, `direction`, `message_type` (chat / file / agent …), `agent_config_id` / `agent_name`, file fields (`file_name` / `file_size` / `mime_type` / `file_category` / `transfer_id` / `file_status` / `local_path`), `created_at`; index `idx_p2p_msg_peer`, `idx_p2p_msg_time` |
| `p2p_agent_authorization` | `peer_id`, `agent_config_id`, `agent_name` / `agent_description` / `agent_avatar` (redundant), `user_id`, `direction` (sent / received), `status` (active / cancelled), `created_at` / `cancelled_at`; unique `uk_paa_peer_agent_dir` |
| `p2p_agent_conversation` | `peer_id`, `agent_config_id`, `conversation_id`, `created_at` / `updated_at`; unique `uk_pac_peer_agent` |

## 6. Configuration (`application.yml` → `p2p.*`)

| Key | Default | Notes |
|---|---|---|
| `enabled` | `true` | Enable P2P |
| `port` | `9527` | IPv6 TCP listen port |
| `heartbeat-interval` / `heartbeat-timeout` | `15` / `60` | heartbeat interval / offline timeout (s) |
| `reconnect-base-delay` / `reconnect-max-delay` | `1` / `60` | exponential reconnect backoff (s) |
| `max-frame-length` | `10485760` | max message frame (10MB) |
| `cert-validity-days` / `cert-dir` | `365` / `data/p2p/certs` | self-signed cert validity and directory |
| `peer-cache-expire-minutes` | `5` | online peer cache expiry |

## 7. Dependencies and collaboration

- Allowed dependencies (`p2p` row): `chat` (`DeepSeekService` for remote agent execution, `PendingQuestionStore`), `conversation`, `agent` (`AgentConfigService`), `ops` (`ConfigService`, `UserService`), `platform`.
- Consumers: per the matrix only `ops` may depend on p2p (currently unused); p2p is a **passive integration domain** that no other business domain directly depends on.

## 8. Tests

| Test | Focus |
|---|---|
| `p2p/mapper/P2pMapperXmlTest` | four mapper XMLs vs interfaces |
| `p2p/security/P2pAuthProtocolTest` | 6-digit short code, sign/verify, public key encode/decode |
| `p2p/service/PathTraversalTest` | receive path traversal guard |

## 9. Change notes

- **Never loosen the auth gate**: unauthenticated connections allow only `CONNECT_REQUEST` / `AUTH_CHALLENGE` / `CONNECT_RESULT`; anything else closes the channel;
- the short code must be derived from sorted fingerprints + nonces so both ends agree; trusted devices always require a private-key signature;
- keep `sanitizePathSegment`'s whitelist and length cap (path traversal); receive dir only under `data/p2p/received`;
- history `MAX_PAGE_LIMIT = 200` — do not remove the cap;
- on `AGENT_INVOKE`, always check the local `active` authorization; never trust the peer's claim;
- frame size, heartbeat and backoff constants live in `P2pConstants`; changing defaults must sync both `application.yml` and type validation.
