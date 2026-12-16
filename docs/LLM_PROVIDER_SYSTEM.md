> 🌐 English Version：[🇬🇧 LLM_PROVIDER_SYSTEM_EN](./LLM_PROVIDER_SYSTEM_EN.md)
# 多 LLM Provider 支持系统

> 版本：v5.0.0 | 更新：2026-12-16 | 受众：开发者 / AI 协作伙伴
> 本文档描述 CodeCraft 的多 LLM Provider 支持系统，包括架构设计、数据模型、核心组件和使用方式。

---

## 一、系统概述

CodeCraft 支持多种 LLM 平台（DeepSeek / OpenAI / Anthropic / Ollama / MiMo / MiniMax / 火山引擎方舟等），用户可以在运行时动态切换不同的 LLM Provider，每个 Agent 也可以绑定特定的 Provider。

### 1.1 核心特性

- **多 Provider 支持**：支持 DeepSeek、OpenAI、Anthropic、Ollama、MiMo、MiniMax、火山引擎（方舟）等主流 LLM 平台
- **动态切换**：前端运行时可随时切换 Provider，无需重启服务
- **Agent 绑定**：每个 Agent 可以绑定特定的 Provider 和模型
- **统一接口**：所有 Provider 通过统一的 `LLMClient` 接口调用，屏蔽平台差异
- **热刷新**：Provider 配置变更后自动刷新客户端缓存

---

## 二、架构设计

### 2.1 系统拓扑图

```
┌─────────────────────────────────────────────────────────────────────────┐
│                        Vue 3 前端 (frontend-v3/)                          │
│                                                                         │
│  ┌─────────────────┐    ┌─────────────────┐    ┌─────────────────┐     │
│  │ CodeAssistantView│    │ AgentSelector   │    │ProviderConfigView│    │
│  │ (聊天主界面)     │    │ (Agent 选择器)  │    │ (Provider 管理) │     │
│  └────────┬────────┘    └────────┬────────┘    └────────┬────────┘     │
│           │                      │                      │              │
│           │ providerCode         │ providerId           │ CRUD         │
│           │ (运行时切换)         │ (Agent 绑定)         │              │
│           └──────────────────────┼──────────────────────┘              │
│                                  │                                     │
│                                  ▼                                     │
│  ┌─────────────────────────────────────────────────────────────────┐   │
│  │                    REST API + SSE                               │   │
│  └─────────────────────────────────────────────────────────────────┘   │
└─────────────────────────────────────────────────────────────────────────┘
                                  │
                                  ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                    Spring Boot 3.4 后端                                │
│                                                                         │
│  ┌─────────────────────────────────────────────────────────────────┐   │
│  │              LLMProviderController (REST API)                   │   │
│  │              GET/POST/PUT/DELETE /api/llm-providers              │   │
│  └─────────────────────────────────────────────────────────────────┘   │
│                                  │                                     │
│                                  ▼                                     │
│  ┌─────────────────────────────────────────────────────────────────┐   │
│  │              LLMClientManager (核心管理器)                      │   │
│  │                                                                 │   │
│  │  ┌─────────────────┐  ┌─────────────────┐  ┌─────────────────┐ │   │
│  │  │ Provider 路由   │  │ Client 缓存     │  │ 热刷新          │ │   │
│  │  │ resolveClient() │  │ ConcurrentHashMap│  │ refreshClients()│ │   │
│  │  └─────────────────┘  └─────────────────┘  └─────────────────┘ │   │
│  └─────────────────────────────────────────────────────────────────┘   │
│                                  │                                     │
│                                  ▼                                     │
│  ┌─────────────────────────────────────────────────────────────────┐   │
│  │              LLMClient 接口 (统一抽象层)                        │   │
│  │                                                                 │   │
│  │  ┌─────────────┐ ┌─────────────┐ ┌─────────────┐ ┌─────────────┐│   │
│  │  │DeepSeekClient│ │ OpenAIClient│ │AnthropicClient│ │ OllamaClient││   │
│  │  └─────────────┘ └─────────────┘ └─────────────┘ └─────────────┘│   │
│  │  ┌─────────────┐ ┌─────────────┐                               │   │
│  │  │  MiMoClient │ │ AbstractLLM │                               │   │
│  │  └─────────────┘ │   Client    │                               │   │
│  │                  └─────────────┘                               │   │
│  └─────────────────────────────────────────────────────────────────┘   │
│                                  │                                     │
│                                  ▼                                     │
│  ┌─────────────────────────────────────────────────────────────────┐   │
│  │              LLMWebClientManager (WebClient 管理)               │   │
│  │                                                                 │   │
│  │  - 每个 Provider 独立的 WebClient 实例                          │   │
│  │  - 动态 API Key 注入                                            │   │
│  │  - 连接池管理                                                   │   │
│  └─────────────────────────────────────────────────────────────────┘   │
└─────────────────────────────────────────────────────────────────────────┘
                                  │
                                  ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                        LLM 平台 API                                    │
│                                                                         │
│  ┌─────────────┐ ┌─────────────┐ ┌─────────────┐ ┌─────────────┐      │
│  │ DeepSeek API│ │ OpenAI API  │ │Anthropic API│ │ Ollama API  │      │
│  └─────────────┘ └─────────────┘ └─────────────┘ └─────────────┘      │
└─────────────────────────────────────────────────────────────────────────┘
```

### 2.2 数据流

```
用户在前端切换 Provider
    ↓
CodeAssistantView.onProviderSwitch(providerCode)
    ↓
AgentSelector.saveRuntime() → 持久化到 agent_config 表
    ↓
用户发送消息
    ↓
ChatRequest.providerCode = agentRuntime.providerCode
    ↓
DeepSeekServiceImpl.prepareConversationContext()
    ↓
LLMClientManager.resolveClientByCode(providerCode)
    ↓
返回对应的 LLMClient 实例
    ↓
LLMClient.buildRequestBody() → 构建 Provider 特定格式的请求体
    ↓
LLMClient.streamChat() / blockingChat() → 调用 LLM API
    ↓
LLMClient.extractContentFromStreamChunk() → 解析 Provider 特定格式的响应
```

---

## 三、数据模型

### 3.1 llm_provider 表

```sql
CREATE TABLE IF NOT EXISTS llm_provider (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(30) NOT NULL UNIQUE COMMENT 'Provider编码：deepseek/openai/anthropic/ollama/custom',
  name VARCHAR(100) NOT NULL COMMENT '显示名称，如 DeepSeek / OpenAI / Claude',
  base_url VARCHAR(300) NOT NULL COMMENT 'API Base URL，如 https://api.deepseek.com',
  api_key VARCHAR(200) COMMENT 'API Key（可加密存储，为空时从 sys_config 兜底读取）',
  default_model VARCHAR(100) COMMENT '该 Provider 的默认模型名',
  model_list TEXT COMMENT '可用模型列表 JSON 数组，如 ["deepseek-v4-pro","deepseek-v4-flash"]',
  request_template VARCHAR(30) DEFAULT 'deepseek' COMMENT '请求模板类型：deepseek / openai / anthropic / ollama / custom',
  is_default TINYINT DEFAULT 0 COMMENT '是否为默认 Provider',
  enabled TINYINT DEFAULT 1 COMMENT '是否启用',
  sort_order INT DEFAULT 0 COMMENT '排序号',
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  INDEX idx_provider_code (code),
  INDEX idx_provider_enabled (enabled)
) DEFAULT CHARSET=utf8mb4 COMMENT='LLM Provider 配置表';
```

### 3.2 agent_config 表新增字段

```sql
ALTER TABLE agent_config ADD COLUMN provider_id BIGINT DEFAULT NULL COMMENT 'LLM Provider ID';
ALTER TABLE agent_config ADD COLUMN provider_code VARCHAR(30) DEFAULT NULL COMMENT 'LLM Provider Code';
ALTER TABLE agent_config ADD COLUMN character_profile TEXT DEFAULT NULL COMMENT '角色设定';
```

### 3.3 ProviderConfig 实体类

```java
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProviderConfig {
    private Long id;
    /** Provider 编码：deepseek / openai / anthropic / ollama / custom */
    private String code;
    /** 显示名称 */
    private String name;
    /** API Base URL */
    private String baseUrl;
    /** API Key（可加密存储） */
    private String apiKey;
    /** 默认模型名称 */
    private String defaultModel;
    /** 可用模型列表（JSON数组字符串） */
    private String modelList;
    /** 请求模板类型：deepseek / openai / anthropic / ollama / custom */
    private String requestTemplate;
    /** 是否为默认 Provider */
    private Integer isDefault;
    /** 是否启用 */
    private Integer enabled;
    /** 排序号 */
    private Integer sortOrder;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
```

### 3.4 AgentConfig 实体类新增字段

```java
/** 绑定的 LLM Provider ID，关联 llm_provider.id（null 或 0 表示使用默认 Provider） */
private Long providerId;
/** 前端动态选择的 LLM Provider Code（如 deepseek/openai），运行时持久化 */
private String providerCode;
/** 角色性格配置 JSON 字符串（如 {"name":"圆圆","species":"人",...}） */
private String characterProfile;
```

---

## 四、核心组件

### 4.1 LLMClient 接口

所有 LLM Provider 都必须实现此接口，屏蔽不同平台的 API 差异。

```java
public interface LLMClient {
    /** 获取 Provider 编码（如 "deepseek"、"openai"） */
    String getProviderCode();

    /** 获取当前使用的 WebClient 实例 */
    WebClient getWebClient();

    /** 构建 API 请求体 */
    Map<String, Object> buildRequestBody(
            List<Map<String, Object>> messages,
            String model,
            Double temperature,
            String thinkingMode,
            boolean stream,
            List<Map<String, Object>> tools);

    /** 流式聊天（SSE） */
    Flux<String> streamChat(Map<String, Object> requestBody);

    /** 阻塞式聊天（非流式） */
    String blockingChat(Map<String, Object> requestBody, Duration timeout);

    /** 从 SSE 流式块中提取内容增量 */
    String extractContentFromStreamChunk(String sseChunk);

    /** 从 SSE 流式块中提取思考过程增量 */
    String extractReasoningFromStreamChunk(String sseChunk);

    /** 获取 API 端点路径（如 "/v1/chat/completions"） */
    default String getChatEndpoint() {
        return "/v1/chat/completions";
    }

    /** 从阻塞式响应中提取最终内容 */
    String extractContentFromBlockingResponse(String responseBody);
}
```

### 4.2 LLMClientManager

核心管理器，负责 Provider 注册、路由和缓存。

```java
@Slf4j
@Component
public class LLMClientManager {
    /** Provider Code → LLMClient 缓存 */
    private final Map<String, LLMClient> clientMap = new ConcurrentHashMap<>();

    /** Provider Code → ProviderConfig 缓存 */
    private final Map<String, ProviderConfig> configMap = new ConcurrentHashMap<>();

    /** 根据 Provider Code 获取 LLMClient */
    public LLMClient resolveClientByCode(String providerCode) { ... }

    /** 根据 Provider ID 获取 LLMClient */
    public LLMClient resolveClientByProviderId(Long providerId) { ... }

    /** 获取第一个可用的 LLMClient（按 sortOrder 排序） */
    public LLMClient getFirstClient() { ... }

    /** 热刷新所有 Provider */
    public synchronized void refreshClients() { ... }
}
```

### 4.3 Provider 实现类

| Provider | 实现类 | requestTemplate | 说明 |
|----------|--------|-----------------|------|
| DeepSeek | `DeepSeekClient` | `deepseek` | 兼容 OpenAI 格式，支持 thinking 参数 |
| OpenAI | `OpenAIClient` | `openai` | 标准 OpenAI API 格式 |
| Anthropic | `AnthropicClient` | `anthropic` | Claude API 格式，支持 thinking 参数 |
| Ollama | `OllamaClient` | `ollama` | 本地 Ollama 服务 |
| MiMo | `MiMoClient` | `mimo` | 小米 MiMo 模型 |
| MiniMax | `MiniMaxClient` | `minimax` | MiniMax API（OpenAI 兼容，thinking adaptive + reasoning_split） |
| 火山引擎（方舟） | `VolcengineArkClient` | `volcengine`（别名 `ark` / `doubao`） | 方舟（豆包及方舟上的 DeepSeek/GLM 等），OpenAI 兼容；thinking.type = enabled/disabled/auto |
| 自定义 | `OpenAIClient` | `custom` | 最小 OpenAI 兼容模式 |

### 4.4 DeepSeek 官方工具 API 联动（v2.0.3）

`DeepSeekToolsApiClient` 让 `web_search` / `web_fetch` 在「使用 DeepSeek 官方 API」时自动改走官方端点，无需用户额外配置：

| 项 | 说明 |
|----|------|
| 启用条件 | Provider `baseUrl` 主机为 `api.deepseek.com` 且 apiKey 非空（占位符 `__MUST_CONFIGURE_API_KEY__` 视为未配置） |
| 端点 | `POST /v1/tools/search`（query / count / need_content 等）、`POST /v1/tools/fetch`（url） |
| 认证 | 与 Chat Completions 共用 `Authorization: Bearer <apiKey>`，由 `LLMWebClientManager` 统一注入 |
| 路径解析 | `resolveApiPath()` 兼容 baseUrl 带 / 不带 `/v1` |
| 失败策略 | 抛异常由工具捕获后回退原链路（Bing/百度、Jina/本地），不影响工具可用性 |
| 判定依据 | `baseUrl` 域名（不是 providerCode）——第三方中转 / 自建兼容服务不会误启用 |
| 子 Agent | `AgentForkManager` 通过 `ToolContext.setProviderCode(...)` 传递，保证子 Agent 内判定一致 |

> 为什么不用 providerCode：用户可自定义 code（如 `deepseek-proxy`），而域名是「是否官方」的客观事实。

### 4.5 火山引擎（方舟）增强适配

火山方舟提供聊天之外的多项平台能力，本系统按「能力按需启用、缺少凭证自动跳过、失败自动回退」的方式适配：

| 能力 | 实现类 | 需要的配置 | 说明 |
|------|--------|-----------|------|
| 对话 / 工具调用 | `VolcengineArkClient` | 模板 `volcengine` + `apiKey`（Ark API Key） | 端点自动补齐 `/api/v3/chat/completions`（baseUrl 带不带 `/api/v3` 都可）；`thinking.type` 映射 `enabled/disabled/auto`；`reasoning_effort` 仅对 `deepseek-v4` 系列下发，避免其他模型 400 |
| 图片识别（视觉理解） | `FileVisionService` + `image_url` 内容块 | 模型具备视觉能力 | 方舟只接受 `detail = low/high/xhigh`，适配器自动把 OpenAI 风格的 `auto` 归一为 `high`；`doubao-seed` 系列支持图像输入，方舟上的 `deepseek-*` 文本模型不支持（前置拦截并给出明确提示） |
| 余额查询 | `VolcengineBillingClient` + `ProviderBalanceService` | `extraConfig` 中 `accessKey` / `secretKey` | 费用中心 OpenAPI `QueryBalanceAcct`（V4 签名，POST `billing.volcengineapi.com`）；返回可用余额/现金余额/信控额度/冻结/欠费；未配置 AK/SK 时仅该能力不可用 |
| 联网搜索 | `VolcengineSearchApiClient` | `extraConfig` 中 `searchApiKey`，或环境变量 `VOLCENGINE_SEARCH_API_KEY` / `WEB_SEARCH_API_KEY` | 豆包搜索 Custom 版（`POST https://open.feedcoopapi.com/search_api/web_search`），返回结构化结果（Title/Url/Summary/Content/AuthInfoLevel 等）；`web_search` 工具优先使用，失败或无结果自动回退 Bing/百度 |
| 网页抓取 | `VolcengineSearchApiClient#fetchByUrl` | 同上 | 以 URL 的域名 + 路径关键词检索并命中同一 URL 的正文（best-effort），未命中回退 Jina Reader / 本地抓取 |

配置示例（Provider 管理页也可直接填表）：

```sql
UPDATE llm_provider SET
  request_template = 'volcengine',
  base_url         = 'https://ark.cn-beijing.volces.com/api/v3',
  api_key          = '<ARK_API_KEY>',
  default_model    = 'doubao-seed-2-1-pro-260628',
  extra_config     = '{"accessKey":"AK...","secretKey":"SK...","searchApiKey":"..."}'
WHERE code = 'volcengine';
```

> `extra_config` 是为平台增强凭证新增的可选列（启动时自动 `ALTER TABLE` 补齐，旧库无需手工迁移）。
> 列表接口对 `accessKey` / `secretKey` / `searchApiKey` 做掩码返回，提交含掩码时视为「未修改」。
> 联网搜索的 Key 与方舟 Ark Key **不通用**（需在联网搜索控制台单独创建）；未配置时该能力静默跳过，不影响对话。
> 所有增强能力的能力判定都基于「请求模板 + 实际域名 + 凭证有效性」，与用户自定义的 providerCode 名称无关。

#### 4.5.1 费用中心 V4 签名的两个易错点

余额查询走的是**账号级 OpenAPI**，与对话用的 Ark API Key 完全无关。签名实现见
`VolcengineBillingClient#buildAuthorization`，有两点与直觉不同：

**① `content-type` 不参与签名。**
官方 `@volcengine/openapi` 的 `Signer` 把一批头列入 `unsignableHeaders`：

```js
["authorization", "content-type", "content-length", "user-agent", "presigned-expires", "expect"]
```

理由是这些头可能被 HTTP 客户端自动改写（例如追加 `charset`），一旦参与签名就会出现
「本地算出的签名 ≠ 实际发出的请求」→ `SignatureDoesNotMatch`。因此本项目只签：

```
SignedHeaders=host;x-content-sha256;x-date
```

固定输入下的官方参考签名（用于回归测试 `VolcengineAdapterTest#billingSignatureMatchesOfficialReference`）：

```
AK=AKLTtest  SK=secretKey  region=cn-beijing  X-Date=20240101T120000Z  body={}
→ 3839df22847a0c14255427ad172f08cbcf020b3aeccbea9ef90a1b6306a63d11
```

> 注意区分**代码偏差**与**凭证错误**：签名头里多带 `content-type` 是一个真实的实现偏差（已修正，
> 用官方 SDK 交叉校验可复现差异），但它**不会**表现为「AK 有效时仍然 401」——
> 排查时若发现「改用官方签名算法后依然 `SignatureDoesNotMatch`」，那问题就与签名算法无关，
> 应转向 SK 值本身（见下表）。

**② 凭证缺失与凭证错误必须分清。**
火山对失败原因的返回码是有语义的，可据此定位到底是哪一层错了：

| 服务端返回 | 含义 | 常见原因 |
|-----------|------|---------|
| `InvalidAccessKey` | AK 本身不存在 | AK 填错 / 不是这一对；注意与下面的 `SignatureDoesNotMatch` 区分 |
| `SignatureDoesNotMatch` | **AK 存在**，但算出的签名不匹配 | SK 错误、或参与签名的头不一致（见 ①） |
| `InvalidSecretToken` | 用了临时凭证但没带/带错 `X-Security-Token` | 用的是 STS 临时 AK/SK，需同时填 sessionToken |
| `InvalidCredential` | `Authorization` 头格式非法 | AK 里混入了非法字符（如 `/`），常见于被 base64 二次编码的值 |

### 4.6 MiniMax / 小米 MiMo 增强能力

> 结论先说：**MiniMax 三件套（搜索 / 图片识别 / 额度）都能适配；MiMo 只能适配图片识别与（Cookie 方式的）余额；两家都没有公开的「网页抓取」接口。**

| 平台 | 能力 | 支持情况 | 实现 / 配置 |
|------|------|----------|-------------|
| MiniMax | 联网搜索 | ✅ 支持 | `MiniMaxCodingPlanClient` → `POST {host}/v1/coding_plan/search`（body `{"q":"..."}`），返回 `organic[title/link/snippet/date]`；`web_search` 优先使用，失败或无结果回退 Bing/百度 |
| MiniMax | 图片识别 | ✅ 支持（两条路径） | ① 模型侧：`MiniMax-M3` / VL 系列走 chat 多模态 `image_url` 块；② 独立接口：`POST {host}/v1/coding_plan/vlm`（prompt + image_url，支持公网 URL 或 base64，JPEG/PNG/WebP） |
| MiniMax | 余额 / 额度 | ⚠️ 仅「套餐额度」 | `GET {host}/v1/token_plan/remains`（Coding Plan / Token Plan Key），展示剩余百分比、剩余次数、重置时间（`balanceType=quota`）；官方未开放「现金余额」OpenAPI，故前端以「额度 xx%」展示 |
| MiniMax | 网页抓取 | ❌ 无官方抓取接口 | 保持 Jina Reader / 本地抓取链路 |
| MiMo（小米） | 图片识别 | ✅ 支持 | `mimo-v2.5` / `mimo-v2.5-pro` 原生多模态（图片/音频/视频），走 chat `image_url` 块；适配器会剔除 MiMo 协议未声明的 `detail` 字段；早期纯文本模型前置拦截 |
| MiMo（小米） | 余额 | ⚠️ 需控制台 Cookie | MiMo 未开放余额 OpenAPI（推理 Key `sk-` 无法查询）：`GET https://platform.xiaomimimo.com/api/v1/balance` + 扩展配置 `{"mimoCookie":"..."}`，Cookie 约 24 小时有效，过期需重新粘贴并给出明确提示 |
| MiMo（小米） | 联网搜索 / 抓取 | ❌ 无官方接口 | 保持 Bing/百度 + Jina/本地链路 |

配置示例（Provider 管理页「扩展配置」）：

```json
// MiniMax（搜索 + 额度；apiHost 可省略，默认跟随 baseUrl 域名，国内 api.minimaxi.com / 国际 api.minimax.io）
{"codingPlanKey":"sk-cp-...","apiHost":"https://api.minimaxi.com"}

// 小米 MiMo（余额，浏览器 F12 复制 balance 请求的 Cookie）
{"mimoCookie":"api-platform_serviceToken=...; userId=..."}
```

> - MiniMax 的搜索 / 额度接口配套 **Coding Plan / Token Plan Key**，普通模型 Key 可能被拒（返回 `base_resp.status_code` 非 0，如 `2062 no active token plan`）；失败时搜索自动回退、额度仅不展示，不影响对话。
> - MiniMax `current_interval_usage_count` 语义为「**剩余**」而非已用（社区实测），解析时优先用 `current_interval_remaining_percent`，计数做兜底。
> - MiMo 的 Cookie 只有约 24 小时有效期，属于平台限制；失效时前端会提示重新粘贴，而不是静默失败。

### 4.7 阿里百炼（阿里云 Model Studio）—— 2026-12-15 由「通义千问」适配器彻底重写

模板主名 `bailian`，历史名 `qwen` / `dashscope` / `tongyi` 保留为别名（老配置无缝兼容）。
适配器 `BailianClient`，支持三种计费形态 + **百炼托管的第三方模型**（DeepSeek V4/V4.1、GLM、Kimi…）：

| 计费形态 | Base URL | API Key 形态 | 计费模式 |
|---------|----------|--------------|---------|
| Token Plan | `https://token-plan.cn-beijing.maas.aliyuncs.com/compatible-mode/v1`（新加坡 `token-plan.ap-southeast-1...`） | `sk-sp-...` | QUOTA（Credits 套餐） |
| 按量付费 | `https://dashscope.aliyuncs.com/compatible-mode/v1` 或 `https://{WorkspaceId}.{region}.maas.aliyuncs.com/compatible-mode/v1` | `sk-...` | TOKEN |
| Coding Plan | `https://coding.dashscope.aliyuncs.com/v1` | Coding Plan Key | QUOTA |

| 能力 | 支持情况 | 实现 / 配置 |
|------|----------|-------------|
| 对话 / 工具调用 | ✅ 支持 | `BailianClient`，OpenAI 兼容端点 `{baseUrl}/compatible-mode/v1/chat/completions`（端点自适应：裸域名自动补 `/compatible-mode/v1`，`/v1` 端点直接拼 `/chat/completions`，已写全则原样使用） |
| 思考模式 | ✅ 支持 | 百炼扩展参数（流式）：`enable_thinking`（`non-thinking→false`、`thinking*→true`）+ `thinking_budget`（thinking_max 默认 8192，可用 `extraConfig.thinkingBudget` 覆盖）。**非流式请求（压缩/摘要/子任务）强制 `enable_thinking=false`** 并剥掉 budget 等 —— 官方错误码：非流式调思考模型 400（`parameter.enable_thinking must be set to false for non-streaming calls`）；混合思考模型默认开思考，不关会思考几万 token 撑爆 45s 压缩超时 |
| reasoning_content 回传 | ✅ 支持 | 官方《深度思考 → 传递思考过程》原文：`preserve_thinking` 控制模型**是否读取**历史 assistant 消息的 `reasoning_content`（默认值按型号），思考链属于多轮上下文的一部分 → 一律**原样回传**（不删、不改写），字段缺失时补空串占位（`requiresReasoningPadding()=true`）。⚠️ 5.0.0 曾按「默认不许回传、否则 400」的错误理解剥离思考链，导致 deepseek-v4.1-flash 反复重读同一批文件，已修正 |
| 图片识别 | ✅ 支持 | Qwen-VL / Omni / Plus 系列 + 百炼托管的视觉模型 `deepseek-v4.1-flash`（1017/1214 同族）；`qwen-max` / `deepseek-v4-pro` / `deepseek-v4-flash` 等纯文本模型前置拦截并给出提示 |
| 官方联网搜索 / 网页抓取 | ✅ 支持 | **Responses API 模型内置工具**（`{baseUrl}/responses`，`tools: [{"type":"web_search"}]` / `web_extractor`）：`BailianToolsApiClient` 接入 `web_search` / `web_fetch` 工具。Token Plan 与按量付费均可用（Token Plan 按 Credits 抵扣；Chat Completions 不触发内置工具） |
| 对话级联网搜索（按量付费） | ✅ 可选 | `extraConfig` 配 `{"enableSearch": true}` → 流式请求下发 `enable_search: true` + `search_options`（Token Plan 端点不下发） |
| 余额查询 | ⚠️ 仅按量付费 | 阿里云费用中心 `QueryAccountBalance`（BssOpenApi），需 `extraConfig` 的 `accessKey` / `secretKey`。Token Plan / Coding Plan 端点判「不支持余额查询」（账户余额 ≠ 套餐额度） |

> ⚠️ 不要用 `openai` 公共契约模板接百炼：它故意不下发任何厂商参数，而百炼的深度思考模型（deepseek-v4.1-flash / deepseek-v4-pro 等）**默认开启思考** → 非流式压缩（45s 超时）会经常超时。必须用 `bailian` 模板（非流式会带 `enable_thinking=false`）。
> Token Plan 与按量付费的 **API Key + Base URL 必须配套**（`sk-sp-` ↔ token-plan 域名、`sk-` ↔ dashscope/workspace 域名），混用会 401/403。
> 官方文档：通用接入指南（`/model-studio/more-tools`）、Token Plan 常见问题、联网搜索（`/model-studio/web-search`）、网页抓取（`/model-studio/web-extractor`）、创建响应（`/model-studio/qwen-api-via-openai-responses`）。

### 4.8 OpenAI / Anthropic「公共契约」适配器

OpenAI 与 Anthropic 两个模板定位为**协议公共契约**：只要服务符合对应协议规范，就能用同一模板接入
（官方、Azure、OpenRouter 与各类中转站、vLLM / LM Studio / One-API 自建网关、GLM / DeepSeek / MiniMax 的 `/anthropic` 兼容层等）。

| 维度 | OpenAI（`openai` / `custom`） | Anthropic（`anthropic`） |
|------|------------------------------|--------------------------|
| 端点解析 | 裸域名 → `/v1/chat/completions`；已含 `/v1` → 不重复拼接；已写全 `/chat/completions` → 原样使用（绝对 URL，避免 baseUrl 路径被覆盖） | 裸域名 → `/v1/messages`；`/anthropic` 兼容层 → `/anthropic/v1/messages`；已写全 `/messages` → 原样使用 |
| 参数分级 | **仅官方**（`api.openai.com`）下发 `max_tokens`（8192）与 `reasoning_effort`；第三方兼容服务不下发（各家上限与支持度不一，交给服务端默认，避免 400） | `thinking` **仅在开启时下发**（很多兼容层不认识该字段会 400）；`max_tokens` 默认 8192，可用 `extraConfig.maxTokens` 覆盖，思考模式自动放宽到 `budget + 8192` 以满足 `max_tokens > budget_tokens` |
| 模型名归一 | `openai/gpt-4o`、`azure/o3-mini` 这类前缀写法按**最后一段**判定，避免把中转站命名误判成推理模型 | — |
| 图片 | 直接透传 `image_url` 块 | **自动协议转换**：`image_url` → `image/source`（`data:` URL → `base64` + `media_type`；http(s) → `url`） |
| 工具 | `tools` 原样透传（OpenAI 函数调用格式） | `tools` → `{name, description, input_schema}`，并移除部分兼容层不支持的 `tool_choice` |
| 推理模型 | `o1 / o3 / o4 / gpt-5` 系列自动改用 `max_completion_tokens` 并移除 `temperature` | — |

> 这两个适配器的能力判定与参数下发都以「协议 + 实际 baseUrl」为准，不绑定具体厂商，
> 因此可以放心把任意兼容服务挂到这两个模板上；厂商专有能力（图片理解接口、余额、结构化搜索等）交给各自的专用模板。

### 4.9 GPT（OpenAI 官方专精）vs OpenAI（公共契约）

两个模板都跑 OpenAI Chat Completions 协议，但**职责严格分离**，别配错：

| 维度 | `gpt`（官方专精，`GptClient`） | `openai`（公共契约，`OpenAIClient`） |
|------|-------------------------------|--------------------------------------|
| 适用对象 | OpenAI 官方 GPT / o 系列（`api.openai.com` 或官方代理） | Azure / OpenRouter / 各类中转站 / vLLM / LM Studio / One-API 等**任意兼容服务** |
| 端点 | 默认 `https://api.openai.com/v1/chat/completions` | 任意 baseUrl（含中转站自定义路径，已写全则原样使用） |
| 输出上限 | **统一下发** `max_completion_tokens`（普通 8192 / 推理 16384；外部注入的 `max_tokens` 自动转换） | **不下发**（各家上限未知，交给服务端默认，避免 400） |
| `reasoning_effort` | **按模型精细下发**：GPT-5 支持 `none`/`minimal`；o 系列不支持 `none`（故 non-thinking 时不下发）；`thinking→medium`、`thinking_max→high`，也支持直接传 `low`/`high`/`xhigh` | 不下发（第三方支持度不一） |
| `temperature` | 推理模型 或 开启推理（非 `none`）时自动移除 | 仅推理模型移除 |
| `stream_options` | 流式自动带 `{"include_usage": true}` | 不添加 |
| 模型名归一 | `openai/gpt-5`、`azure/gpt-5` 按最后一段判定 | 同左 |
| 典型误用 | 把**第三方中转站**配到 `gpt` → 可能因 `max_completion_tokens`/`reasoning_effort`/`stream_options` 报 400 | 把**官方 GPT** 配到 `openai` → 失去推理档位控制，且不会统计流式用量 |

> 官方侧有两个容易踩的坑：① `max_tokens` 在新接口中已废弃，GPT-5 / o 系列会直接 400，必须用 `max_completion_tokens`；
> ② 推理模型与「开启了 reasoning_effort（非 none）」的请求都**不接受 `temperature`**。

### 4.10 适配器选型总表（维护必读）

| requestTemplate | 适配器类 | 适用对象 | 不要用于 |
|-----------------|----------|----------|----------|
| `deepseek` | `DeepSeekClient` | DeepSeek 官方 API（`thinking.type` / `reasoning_effort` 原生语义） | 方舟上的 DeepSeek（用 `volcengine`）、中转站（用 `openai`） |
| `volcengine` / `ark` / `doubao` | `VolcengineArkClient` | 火山方舟（豆包及方舟托管模型），`thinking.type=auto/enabled/disabled` | DeepSeek 官方、第三方兼容中转站 |
| `bailian` / `qwen` / `dashscope` / `tongyi` | `BailianClient` | 阿里云百炼（Token Plan / 按量付费 / Coding Plan，含 DeepSeek 等百炼托管模型），`enable_thinking` / `enable_search`；Responses 内置搜索/抓取见 `BailianToolsApiClient` | DeepSeek 官方（用 `deepseek`）、火山方舟（用 `volcengine`）、其他兼容服务（用 `openai`） |
| `gpt` / `gpt-official` / `chatgpt` | `GptClient` | OpenAI 官方 GPT / o 系列：`max_completion_tokens` + `reasoning_effort` 全档位 + `stream_options` | 任何第三方兼容服务 |
| `openai` | `OpenAIClient` | **公共契约**：任意 OpenAI 兼容服务 | 官方 GPT 需要推理档位控制时（用 `gpt`） |
| `anthropic` | `AnthropicClient` | **公共契约**：Anthropic 官方 / Claude 中转 / GLM、DeepSeek、MiniMax 的 `/anthropic` 兼容层 | OpenAI 协议服务 |
| `ollama` | `OllamaClient` | 本机 / 内网 Ollama（`/api/chat`），离线与数据不出网 | 云端 OpenAI 兼容 API（vLLM / LM Studio 的 `/v1` 端点用 `openai`） |
| `mimo` / `xiaomi-mimo` | `MiMoClient` | 小米 MiMo 开放平台 v2.5 系列（多模态） | 其他兼容服务 |
| `minimax` / `minimax-cn` / `minimax-intl` | `MiniMaxClient` | MiniMax OpenAI 兼容端点（M3 / M2.x） | MiniMax 的 `/anthropic` 端点（用 `anthropic`） |
| `custom` | `OpenAIClient`（最小兼容模式） | 未知网关兜底 | 能匹配到具体模板时优先用具体模板（参数更准确） |

> 每个适配器类的 Javadoc 顶部都有「适用范围（选型指引）」块（适用 / 不适用 / 专属能力），
> 新增或调整 Provider 时先看类注释与本节表格；该总表与 `LLMClientManager` 类注释保持同步。

---

## 五、Provider 路由逻辑

### 5.1 路由优先级

```
前端动态 providerCode > Agent 配置 providerCode > Agent 配置 providerId > 第一个可用 Provider
```

> v3.0.8 起在 providerId 之前新增 Agent 配置 providerCode 层：`providerCode` 是 UI 每次切换都会写入的语义源（用户可见的「当前 Provider」），优先以它选型可自动纠正「code 已更新、id 残留旧值」的历史脏数据（修复 v3 切换 Provider 无效问题的核心）。code 命中要求 Provider 处于启用状态（`getProviderConfig` 仅含启用的 Provider），停用/已删除时回退 providerId。

### 5.2 路由流程图

```
DeepSeekServiceImpl.prepareConversationContext()
    ↓
    ├─ 1. 检查 ChatRequest.providerCode（前端动态切换）
    │      ↓
    │      LLMClientManager.resolveClientByCode(providerCode)
    │      ↓
    │      找到 → 返回 LLMClient
    │      ↓
    │      未找到 → 继续下一步
    │
    ├─ 2. 检查 AgentConfig.providerCode（Agent 绑定，v3.0.8 新增层）
    │      ↓
    │      code 非空且 Provider 已启用？
    │      ↓ 是
    │      LLMClientManager.resolveClientByCode(agentProviderCode)
    │      ↓
    │      找到 → 返回 LLMClient
    │      ↓
    │      未找到（code 为空 / Provider 停用）→ 继续下一步
    │
    ├─ 3. 检查 AgentConfig.providerId（Agent 绑定）
    │      ↓
    │      LLMClientManager.resolveClientByProviderId(providerId)
    │      ↓
    │      找到 → 返回 LLMClient
    │      ↓
    │      未找到 → 继续下一步
    │
    └─ 4. 获取第一个可用 Provider（按 sortOrder 排序）
           ↓
           LLMClientManager.getFirstClient()
           ↓
           找到 → 返回 LLMClient
           ↓
           未找到 → 抛出异常 "没有可用的 LLM Provider"
```

**写入侧一致性保障（v3.0.8）**：`AgentConfigServiceImpl.updateRuntime()` 收到 `providerCode` 时以它为语义源同步 `providerId`——只传 code 时按 code 反查 id（查不到则清空绑定），传空串视为「跟随默认」并清空 providerId，杜绝两字段错位。

---

## 六、前端集成

### 6.1 Provider 切换 UI

在 `CodeAssistantView.vue` 中，用户可以通过"更多设置"面板切换 Provider：

```vue
<!-- 低频：更多设置弹出面板 -->
<div v-if="showMoreSettings" class="more-settings-popover">
  <div class="more-settings-item">
    <span class="mode-emoji">📡</span>
    <span class="mode-label">Provider</span>
    <a-select
      :value="agentRuntime.providerCode || providerOptions[0]?.code"
      @change="(v: string) => { onProviderSwitch(v) }"
      size="small"
      class="model-select"
    >
      <a-select-option
        v-for="prov in providerOptions"
        :key="prov.code"
        :value="prov.code"
      >{{ prov.name }}</a-select-option>
    </a-select>
  </div>
</div>
```

### 6.2 动态模型列表

根据当前选择的 Provider 动态刷新模型列表：

```typescript
/** 根据当前 Provider 刷新模型列表 */
const refreshModelList = () => {
  const providers = providerOptions.value
  if (providers.length === 0) {
    availableModels.value = []
    return
  }

  const runtime = agentSelectorRef.value?.runtime
  // 找到当前使用的 Provider
  const prov = (runtime?.providerCode
    ? providers.find((p: ProviderConfig) => p.code === runtime.providerCode)
    : null) || providers[0]

  if (prov?.parsedModelList && prov.parsedModelList.length > 0) {
    availableModels.value = prov.parsedModelList
    // 如果当前模型不在新 Provider 列表中，自动切到默认模型
    const currentModel = runtime?.model
    if (runtime && (!currentModel || !prov.parsedModelList.includes(currentModel))) {
      runtime.model = prov.defaultModel || prov.parsedModelList[0]
      agentSelectorRef.value?.saveRuntime()
    }
  } else {
    availableModels.value = providers.flatMap((p: ProviderConfig) => p.parsedModelList || [])
  }
}
```

### 6.3 无 Provider 引导界面

当没有配置任何 Provider 时，显示引导界面：

```vue
<div v-if="providerOptions.length === 0" class="no-provider-guide">
  <div class="guide-icon">🔌</div>
  <h2 class="guide-title">尚未配置 LLM Provider</h2>
  <p class="guide-desc">AI 助手需要通过 LLM Provider 连接大模型才能工作</p>
  <a-button type="primary" size="large" class="guide-btn" @click="router.push('/config')">
    前往设置 创建 Provider
  </a-button>
</div>
```

---

## 七、REST API

### 7.1 LLMProviderController

| 方法 | 路径 | 说明 | 权限 |
|------|------|------|------|
| GET | `/api/llm-providers` | 获取所有启用的 Provider 列表 | admin |
| GET | `/api/llm-providers/{id}` | 获取单个 Provider 详情 | admin |
| POST | `/api/llm-providers` | 创建 Provider | admin |
| PUT | `/api/llm-providers/{id}` | 更新 Provider | admin |
| DELETE | `/api/llm-providers/{id}` | 删除 Provider | admin |

### 7.2 ProviderBalanceController

| 方法 | 路径 | 说明 | 权限 |
|------|------|------|------|
| GET | `/api/llm-providers/{code}/balance` | 查询 Provider 账户余额（仅 DeepSeek 支持；聊天页面在进入页面 / 每次对话结束后调用，用于展示余额） | 登录用户 |

**响应示例（DeepSeek）**

```json
{
  "code": 200,
  "message": "操作成功",
  "data": {
    "providerCode": "deepseek",
    "isAvailable": true,
    "balanceInfos": [
      {
        "currency": "CNY",
        "totalBalance": "110.00",
        "grantedBalance": "10.00",
        "toppedUpBalance": "100.00"
      }
    ],
    "updatedAt": 1678886400000
  }
}
```

### 7.3 请求/响应示例

**创建 Provider**

```json
POST /api/llm-providers
{
  "code": "openai",
  "name": "OpenAI",
  "baseUrl": "https://api.openai.com",
  "apiKey": "sk-xxx",
  "defaultModel": "gpt-4o",
  "modelList": "[\"gpt-4o\",\"gpt-4o-mini\",\"gpt-3.5-turbo\"]",
  "requestTemplate": "openai"
}
```

**响应**

```json
{
  "code": 200,
  "message": "Provider 创建成功",
  "data": {
    "id": 2,
    "code": "openai",
    "name": "OpenAI",
    "baseUrl": "https://api.openai.com",
    "apiKey": "****",
    "defaultModel": "gpt-4o",
    "modelList": "[\"gpt-4o\",\"gpt-4o-mini\",\"gpt-3.5-turbo\"]",
    "requestTemplate": "openai",
    "isDefault": 0,
    "enabled": 1,
    "sortOrder": 0,
    "createdAt": "2026-07-01T10:00:00",
    "updatedAt": "2026-07-01T10:00:00"
  }
}
```

---

## 八、配置指南

### 8.1 添加新的 Provider

1. 访问 `/config` 页面（或 `/provider-config` 页面）
2. 点击"新增 Provider"按钮
3. 填写配置信息：
   - **编码**：唯一标识，如 `openai`、`anthropic`
   - **名称**：显示名称，如 `OpenAI`、`Anthropic`
   - **Base URL**：API 端点，如 `https://api.openai.com`
   - **API Key**：API 密钥（可选，为空时从系统配置读取）
   - **默认模型**：默认使用的模型名
   - **模型列表**：JSON 数组格式的可用模型列表
   - **请求模板**：选择对应的 API 格式
4. 点击"创建 Provider"

### 8.2 为 Agent 绑定 Provider

1. 访问 `/agent-config` 页面
2. 编辑目标 Agent
3. 在"LLM Provider"下拉框中选择要绑定的 Provider
4. 保存配置

### 8.3 运行时切换 Provider

1. 在聊天界面底部，点击"更多"按钮
2. 在"Provider"下拉框中选择要使用的 Provider
3. 系统会自动刷新模型列表
4. 选择的 Provider 会持久化到当前 Agent 配置

---

### 峰谷计价（Peak / Off-Peak Pricing，v3.3.5 新增）

DeepSeek 官方按**调用时段**分两档单价：**空闲价 = 高峰价的 50%**。

| 项 | 规则 |
|---|---|
| 高峰时段 | 北京时间**周一至周五（不含中国法定节假日）09:00–12:00、14:00–18:00**（**左闭右开**：12:00 整算空闲） |
| 空闲时段 | 其余全部时间（含周末、法定节假日全天） |
| 时区 | 强制 `Asia/Shanghai`，**绝不依赖 JVM 默认时区**（否则服务器跑 UTC 会全天误判空闲、金额少一半） |
| 调休上班日 | 由平台档案 `honorMakeupWorkdays` 声明；默认 `false` = 严格按官网字面（周末一律空闲） |

**配置（`application.yml`）**：

```yaml
llm:
  pricing:
    peak-period:
      enabled: true              # 总开关；false = 全天按基准价（紧急回滚，无需改代码）
      zone: Asia/Shanghai
      peak-multiplier: 2.0       # 模型未配 peak-* 时的兜底倍率
      windows: [09:00-12:00, 14:00-18:00]
      workdays: [MON, TUE, WED, THU, FRI]
      holiday:
        source: AUTO             # AUTO | BUILTIN_CN | REMOTE | CONFIG_ONLY | NONE
        remote-url: "https://raw.githubusercontent.com/NateScarlet/holiday-cn/master/{year}.json"
        cache-dir: data/holiday-cache
        extra-holidays: []       # 手工覆盖（优先级最高）
        extra-workdays: []
    models:
      deepseek-flash:
        peak-pricing: true       # 开启该模型的峰谷计价
        cache-hit-input: 0.02    # 空闲价（基准）
        cache-miss-input: 1.0
        output: 4.0
        peak-cache-hit-input: 0.04   # 高峰价（缺省时按 peak-multiplier 放大基准价）
        peak-cache-miss-input: 2.0
        peak-output: 8.0
```

**代码职责分工**：

| 组件 | 职责 |
|---|---|
| `ProviderProfile.PeakPricingSpec` | **平台事实**：是否分峰谷、时区、窗口（**留空继承全局配置**）、节假日地区、调休口径 |
| `ProviderRegistry.buildDeepSeek()` | 为 DeepSeek 官方注册 `PeakPricingSpec` |
| `PeakPeriodProperties` | 全局策略：总开关 / 默认窗口与工作日 / 倍率 / 节假日数据源 |
| `PeakPeriodPolicy` | 纯判定：`isPeak(spec, time)` / `periodOf` / `nextSwitchAt`（无 IO、无网络） |
| `HolidayCalendar` | 节假日三层数据源（内置 → 本地缓存 → 远端）+ 启动预热 + 每日 03:00 刷新（**主链路不联网**） |
| `TokenPricingConfig.resolveFor(model, isPeak, multiplier)` | 选价（空闲 / 高峰） |
| `TokenUsageParser.resolveProviderContext(provider)` | **统一入口**：一次解析出档案 → 计费模式 + 峰谷规格 |
| `TokenUsageService.pricingContext(provider)` | 前端展示上下文（当前时段 / 下次切换 / 双价） |

**计价快照（`llm_token_usage` 三列）**：

| 列 | 含义 |
|---|---|
| `pricing_period` | `peak` / `off-peak` / NULL（平台无峰谷，或本列上线前的历史数据） |
| `pricing_version` | 口径版本（`2026-11-18-peak-v1`）；**历史数据不回算**，靠它区分新旧记录 |
| `unit_price_snapshot` | 当时生效的三档单价（JSON，审计用） |

**新增 Provider 支持峰谷 —— 只改两处**：

1. `ProviderRegistry.buildXxx()` 里设置 `PeakPricingSpec`（`enabled=true` + 时区 / 节假日地区）；
2. `application.yml` 给模型配 `peak-pricing: true` 与 `peak-*` 三档单价。

> 计价链路（`TokenUsageParser` / `PeakPeriodPolicy` / `TokenUsageService`）**不需要任何改动** ——
> 这是「像适配器一样加功能」的结构性保证。

**与 QUOTA 的关系**：`PricingMode.QUOTA`（套餐 / 次数制）**永远不估算金额**，峰谷开关对它无效；
`PeakPricingSpec.enabled` 与 `PriceItem.peakPricing` 是**与关系**，两者都为 `true` 才真正分时计价。

## 九、扩展指南

### 9.1 添加新的 Provider 实现（完整 SOP）

> **代码里的唯一总入口**：`LLMClient` 接口类头的「新增 Provider 适配清单」（A/B/C/D 四组）。
> 本节是它的文档版，用于评审与交接；两者若有出入，**以代码注释为准**。
>
> 核心认知：**A 组不做跑不通；B 组不做不报错，只静默缺功能**。
> 典型症状对照：对话能跑通，但「成本看板没金额 / 发图 400 / 余额按钮灰掉 / 联网只走 Bing」
> —— 都不是 Bug，是 B 组漏项。

#### A. 必写代码（不做就跑不通）

| # | 做什么 | 位置 / 说明 |
|---|--------|-------------|
| A1 | 新建 `XxxClient extends AbstractLLMClient` | 不建议直接实现 `LLMClient`：基类已实现流式/阻塞发送、超时、SSE 拆帧、错误体提取 |
| A2 | 实现 `buildThinkingParams(String thinkingMode)` | **唯一的 abstract 方法**。入参只会是 `normalizeThinkingMode` 归一化后的 5 档（none/low/medium/high/max）或空串 auto，**不要**比较 `thinking_low` 这类原始字符串 |
| A3 | 实现 3 个解析方法 | `extractContentFromStreamChunk`（正文增量）/ `extractReasoningFromStreamChunk`（思考链，无则 null）/ `extractContentFromBlockingResponse`（非流式正文） |
| A4 | 确认工具调用**增量结构** | 主链路 `DeepSeekServiceImpl` 固定按 OpenAI 的 `choices[].delta.tool_calls`（index/id/arguments 增量拼接）解析，**协议不同必须在适配器内转换**，否则「能聊天、一调工具就断」 |
| A5 | **在 `ProviderRegistry` 登记档案** | ⭐ T12 之后**唯一注册点**：填 `template`（主名）/ `aliases`（历史与区域别名）/ `adapterType`（用哪个适配器实现）/ `auth`（认证头名称+前缀，成对填写）/ `hostDetection`（平台专属域名，用于名字识别不出时兜底）。**不要再改** `LLMClientManager.createClient` 的 switch 或 `LLMWebClientManager` 的认证头逻辑 —— 两者都已改为查表分派 |
| A6 | **消费方统一用 `ProviderRegistry.resolveFor(...)` 解析档案** | 三参重载 `resolveFor(requestTemplate, code, baseUrl)` 是**唯一解析入口**，优先级：① template 精确 → ② template 前缀 → ③ code 前缀 → ④ baseUrl 域名兜底。**禁止**再写 `if (template 为空) template = code;` + `findByTemplate(...)` —— 审查阶段发现 8 个消费方都这么写且**全都漏掉前缀匹配**，导致 `code=volcengine-custom` 这类自定义命名会出现：适配器回退 `DeepSeekClient`、认证头退回 `Authorization+Bearer`（mimo 必然 401）、计费判成 `TOKEN`（套餐制被估出虚假金额）、视觉拿不到模型级规则（纯文本模型发图被静默丢弃）。**同一个名字不该因为填在 template 还是 code 字段而结论不同** |

#### B. 能力开关（不写不报错，功能静默缺失）

| # | 能力 | 覆写 / 配置 | 漏掉的症状 |
|---|------|-------------|-----------|
| B1 | 流式 usage（成本） | `getUsageProtocol()` + `requiresStreamUsageOption()` + `application.yml → llm.pricing.models.<模型>` | 成本看板金额全空、聊天页显示「—」 |
| B2 | reasoning_content 回传 | `requiresReasoningPadding()`（DeepSeek 系 / 百炼必开） | thinking 模型第二轮起 400：`reasoning_content must be passed back` |
| B3 | 必需请求头 | `getRequestHeaders()`（如 Anthropic 的 `anthropic-version`） | 端点写对了但 400/401 |
| B4 | 端点路径 | `getChatEndpoint()`（默认 `/v1/chat/completions`） | 404 |
| B5 | 图片识别 | `ProviderRegistry` 档案的 `vision` 声明（yml 的 `vision-rules` 是**可选覆盖层**）+ 适配器内块协议转换（`image_url → image/source`、剔除不认的 `detail`） | 发图 400 / 图片被静默丢弃 |
| B6 | 文件上传（Files API） | 实现 `FilesApiClient` + 在档案的 `filesApi` 字段声明（T7 后 `FilesApiClientManager` 已查表）；未声明则**自动降级本地 + base64**，功能仍可用 | 只能走 inline base64，大文件超限报错 |
| B7 | 联网搜索 | 在档案的 `search` 字段声明类型（`VOLCENGINE` / `BAILIAN` / `MINIMAX_PLAN` / `DEEPSEEK_OFFICIAL`）+ 实现对应 ApiClient（T8 后身份判定已查表） | 只剩通用抓取（Bing / 百度 / Jina），拿不到平台结构化结果 |
| B8 | 余额 / 额度查询 | 在档案的 `balance` 字段声明类型（`DEEPSEEK_OFFICIAL` / `VOLCENGINE_BILLING` / `ALIYUN_BILLING` / `MINIMAX_PLAN` / `MIMO_COOKIE`）+ 必要时新增 BillingClient（T6 已删 5 个 `isXxx`，改为查表分派） | 余额按钮提示「不支持余额查询」 |
| B9 | 输出上限 / 推理模型判定 | `llm.model-capabilities`（reasoning-model-prefixes 等）+ `extraConfig.maxTokens` | 输出被截断，或推理模型被塞 temperature 遭拒 |

#### C. 唯一真相源（T12 后：4 份副本 → 1 份）

> **核心教训**：能力规则一旦有副本就必然漂移，而且漂移**不报错**。
> 典型症状是「界面说能发图、实际图片被静默丢弃」和「界面说能查余额、点下去报缺凭证」。

| 能力 | 重构前散落在（4 份副本） | 现在（1 份） |
|------|--------------------------|--------------|
| 视觉 | ① `ModelCapabilityConfig` 代码默认值 ② `application.yml` 的 `vision-rules` ③ `ModelCapabilityRules` 的 if 链 ④ 前端 `VISION_TEMPLATES` + `visionStateOf()` | `ProviderRegistry` 的 `vision`（yml 降为**可选覆盖层**，T5） |
| Files API | `FilesApiClientManager.createClient` 的 switch | 档案的 `filesApi`（T7） |
| 联网搜索 | `SearchTool` 的 if 优先级链 + 3 个 ApiClient 各自的身份判定 | 档案的 `search`（T8） |
| 余额 | `ProviderBalanceService` 的 5 个 `isXxx` + baseUrl host 兜底猜测 | 档案的 `balance` + `BALANCE_DETECTION_ORDER`（T6） |
| 计费模式 | 无（此前未建模 → 套餐制被按 token 估出虚假金额） | 档案的 `pricingMode` + `quotaModeUrlKeywords`（T4） |
| 适配器选型 / 认证头 | `LLMClientManager.createClient` 的 switch + `LLMWebClientManager` 的**两个** switch | 档案的 `adapterType` + `auth`（T12） |

#### D. 前端现在怎么拿能力（T9/T10/T11）

后端通过 `ProviderCapabilityService` 下发结论，前端**从「推导者」降级为「展示者」**：

| 接口 | 用途 |
|------|------|
| `GET /api/llm-providers/capabilities` | 全部 Provider 的批量能力（含**凭证成对判定**） |
| `GET /api/llm-providers/templates` | 全部内置模板档案（新建下拉 + 无凭证预览） |
| `GET /api/llm-providers/{code}/capabilities` | 单个 Provider（精确到「缺 secretKey」） |

前端 `provider-capability.ts` 只保留**离线兜底**规则（后端不可达时用），
因此**不必**再与新模板逐条同步（不同步最多退化成「旧结论」，不会显示错误能力）。
`ProviderEditDrawer.vue` 的模板下拉已改为从 `/templates` 拉取。

**旧版前端已移除**（4.1.0）：`frontend/` 目录及其中的 `ConfigView.vue` /
`ProviderConfigView.vue` / `CodeAssistantView.vue`（`BALANCE_TEMPLATES`）已随经典版一起删除，
现在只剩 v3 一套实现（见上）。

#### E. 单测（main 方法式，pom 无 junit 依赖）

| 测试 | 覆盖 |
|------|------|
| `ProviderRegistrySelfCheck` | 档案完整性、视觉规则等价、别名一致、**适配器漂移必须为 0** |
| `AuthHeaderEquivalenceTest` | 认证头与旧 switch **逐条等价**（含 ollama/custom 发裸 key 的历史行为） |
| `AdapterVisionMatrixTest` | 各适配器块协议转换 + 视觉防线 |
| `PricingModeGuardTest` | 套餐制不估价（含真实用量回放） |
| `ProviderCapabilityServiceTest` | 能力接口三态、凭证成对判定、边界 |
| `TokenUsageMultiProtocolTest` | 新 usage 协议 |

#### F. 提交前自检清单

- [ ] `mvn -q compile -DskipTests -DskipFrontend=true` 通过
- [ ] `ProviderRegistrySelfCheck` 全绿（**漂移条数必须为 0**）
- [ ] 新 Provider 能正常对话（A1~A3）
- [ ] 触发一次工具调用，`tool_calls` 与 `role=tool` 正常配对（A4）
- [ ] 成本看板出现金额，或确认套餐制显示「不估价」（B1 / T4）
- [ ] 开思考跑两轮不 400（B2）
- [ ] 发一张图（B5）；若模型是纯文本，确认后端**真的拦截**并提示换模型
- [ ] 余额按钮可用，或精确提示缺哪个凭证字段（B8）
- [ ] v3 下拉能自动看到新模板（无需改前端）
- [ ] 已在 `LLMClient` 清单与本文档登记新模板

#### G. 代码示例

```java
// ① 唯一注册点：在 ProviderRegistry 里加一个档案
private static ProviderProfile newProviderProfile() {
    ProviderProfile p = new ProviderProfile();
    p.setTemplate("new_provider");
    p.setAliases(new LinkedHashSet<>(list("new-provider-legacy")));  // 历史别名
    p.setUsageProtocol(UsageProtocols.OPENAI);
    p.setAdapterType(AdapterType.OPENAI);      // ← 决定用哪个适配器实现
    p.setAuth(new AuthSpec("Authorization", "Bearer "));   // ← 认证头（名称+前缀成对）
    p.setVision(...); p.setSearch(...); p.setBalance(...); p.setFilesApi(...);
    p.setPricingMode(PricingMode.TOKEN);
    p.setDisplay(new DisplaySpec("NewProvider", "", order, true));
    return p;
}

// ② 适配器本身仍然要写（buildThinkingParams + 3 个解析方法）
public class NewProviderClient extends AbstractLLMClient { ... }
```

> ⚠️ **不要再**在 `LLMClientManager.createClient` 里加 `case`，也**不要**在
> `LLMWebClientManager` 里加认证头分支 —— 两处都已改为按档案查表分派。
> 加了也不会生效，反而会让「档案声明」与「实际行为」重新分裂成两份。

#### H. 新增 Provider 到底要改几处（实测清单）

**A. 只新增一个平台（复用现有协议，如再接入一个 OpenAI 兼容服务）—— 改 1 个文件**

| 步骤 | 文件 | 做法 | 漏了会怎样 |
|---|---|---|---|
| 1 | `ProviderRegistry.java` | 加 `buildXxx()` + 在 `PROFILES` 注册，关键字段全填：`template` / `aliases` / `adapterType` / `auth` / `vision` / `search` / `balance` / `filesApi` / `pricingMode` / `display` / `hostDetection` | 走 `resolveFor` 兜底逻辑，可能被识别成别的平台；界面显示「未识别模板」 |
| 2 | — | **前端 0 处必改** | — |

> 为什么前端不用改：模板下拉（`ProviderEditDrawer`）从 `GET /api/llm-providers/templates` 拉；
> 展示名/配色（`ProviderRow`）已改为「后端 `display.label` / `display.iconTone` 优先」；
> 四项能力文案由 `GET /{code}/capabilities` 提供。**只要档案填对，界面自动正确。**

**B. 新增平台且有「官方联网搜索」—— 在 A 基础上再加 3 处**

| 步骤 | 文件 | 做法 | 漏了会怎样 |
|---|---|---|---|
| 1 | `SearchTool.java` | 字段 + 构造注入 + `search()` 里的 if 分支（按 `isAvailable()` 判据） | 联网静默降级成通用抓取 |
| 2 | `ProviderRegistry.java` | `search` 字段声明新 `SearchProvider` 枚举值 | 档案与实际不符 |
| 3 | `ProviderCapabilityService.buildSearch` | 补 `case` | **方法末尾 `throw` 会直接抛异常**（不再静默显示「暂未接入判断」） |

**C. 新增平台且有「余额查询」—— 在 A 基础上再加 3 处**

| 步骤 | 文件 | 做法 | 漏了会怎样 |
|---|---|---|---|
| 1 | `ProviderBalanceService.java` | 加 `queryXxxBalance()` + `queryBalance` 的 switch 补 case | **编译报错**（switch 穷举，无 default） |
| 2 | `ProviderRegistry.java` | `balance` 字段声明新 `BalanceProvider` 枚举值 | 余额按钮灰掉 |
| 3 | `ProviderCapabilityService.buildBalance` | 补 `case` | 方法末尾 `throw` 抛异常 |

**D. 新增平台且有「Files API 云端存储」—— 在 A 基础上再加 2 处**

| 步骤 | 文件 | 做法 | 漏了会怎样 |
|---|---|---|---|
| 1 | `FilesApiClientManager.createClient` | 加 `case`（配合新建 `XxxFilesApiClient`） | **编译报错**（switch 穷举，无 default） |
| 2 | `ProviderRegistry.java` | `filesApi` 字段声明新 `FilesApiProvider` 枚举值 | 文件只存本地（不发往云端，属安全降级） |

**E. 写了全新适配器类（协议差异大）—— 再加 2 处**

| 步骤 | 文件 | 做法 | 漏了会怎样 |
|---|---|---|---|
| 1 | `ProviderProfile.AdapterType` | 加枚举值 | — |
| 2 | `LLMClientManager.createClient` | 补 `case` | **编译报错**（switch 穷举，无 default） |
| 3 | `AdapterVisionMatrixTest` | 若该平台需剔除 `detail`，把平台名加入 `verified` 集合 | 交叉校验断言失败，提示补哪一行 |

**F. 视觉能力：档案里的 `stripImageDetail` / `blockFormat` 是「描述性声明」**

这两个字段**不驱动运行时**，真正的转换写在各适配器内部（原因见 `ProviderProfile` 字段注释）。
新增适配器时要做两步：① 在适配器里调用 `stripImageDetail` / 实现块转换；② 在档案里登记。
两者一致性由 `AdapterVisionMatrixTest.declaredVsActualStripDetail()` 守住 ——
只登记不实现（或反之）会让测试失败。

**总览：仅加平台 = 1 文件；加搜索 = 4 文件；加余额 = 4 文件；全新适配器 = 再加 2 文件。前端恒为 0。**

### 9.2 自定义请求模板

如果某个 Provider 的 API 格式与现有模板都不匹配，可以使用 `custom` 模板类型，它会使用最小的 OpenAI 兼容模式（不发送 thinking 等特有参数）。

---

## 十、已知问题与注意事项

| 问题 | 说明 | 建议 |
|------|------|------|
| API Key 安全 | 当前 API Key 明文存储在数据库中 | 后续应支持加密存储 |
| Provider 不存在 | 前端切换到已删除的 Provider 时会回退到默认 Provider | 前端应显示提示信息 |
| 模型列表同步 | 某些 Provider 的模型列表可能变化 | 后续应支持从 API 动态获取模型列表 |
| 并发请求 | 多个用户同时切换 Provider 时可能出现竞态条件 | 已使用 ConcurrentHashMap 缓存 |

---

> 📌 **文档维护约定**: 新增 LLM Provider 实现或修改 Provider 路由逻辑后，请同步更新本文档。
