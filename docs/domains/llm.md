> 🌐 English Version：[🇬🇧 LLM_EN](./llm_EN.md)

# llm 域 — LLM 平台接入（Provider）

> 版本：v5.2.3 ｜ 更新：2026-12-21
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`llm` 行）

---

## 1. 一句话

llm 域是**所有模型平台的统一接入层**：Provider 配置的增删改查、协议适配器（多模板）、能力档案（`ProviderRegistry` 是唯一真相源）、用量解析与成本估算、余额查询、模型列表探测、错误格式化与限流重试。

## 2. 包结构

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `LLMProviderController`、`ProviderBalanceController`、`ProviderModelListController` | `/api/llm-providers` 全部端点 |
| `service` | `ProviderConfigService`、`ProviderCapabilityService`、`ProviderBalanceService`、`ModelListService` | 配置 CRUD、能力结论、余额、模型列表 |
| `service/impl` | 上述四个接口的实现 | — |
| `mapper` | `ProviderConfigMapper` | SQL：`resources/mapper/llm/ProviderConfigMapper.xml`，表 `llm_provider` |
| `model` | entity：`ProviderConfig`；dto：`ModelListProbeRequest`；vo：`ProviderCapabilityVO`、`ProviderBalanceVO` | — |
| `profile` | `ProviderRegistry`（**能力档案唯一查表入口，11 个内置模板**）、`ProviderProfile`（档案结构：`template` / `aliases` / `adapterType` / `auth` / `vision` / `search` / `balance` / `filesApi` / `pricingMode` / `display` / `peakPricing` …） | 纯静态查表（无 Bean、无网络） |
| `support` | 适配器与基础设施（见下表） | 适配 / 路由 / 发送 / 用量 / 定价 / 限流 / 健康 / 错误 |

### support 包速查

| 类 | 职责 |
|---|---|
| `LLMClient` | 统一接口 + **新增 Provider 的 A/B/C/D 四组清单**（SOP） |
| `AbstractLLMClient` | 基类：请求体骨架、流式/阻塞发送、超时、SSE 拆帧、错误体提取、认证头；子类实现 1 个 abstract 方法（`buildThinkingParams`）+ 按需覆写 8 个钩子 |
| 适配器 | `DeepSeekClient`、`VolcengineArkClient`、`BailianClient`、`GptClient`、`OpenAIClient`、`AnthropicClient`、`OllamaClient`、`MiMoClient`、`MiniMaxClient` |
| 平台专项 API 客户端 | `MiniMaxCodingPlanClient`、`BailianToolsApiClient`、`DeepSeekToolsApiClient`、`VolcengineSearchApiClient`、`AliyunBillingClient`、`VolcengineBillingClient` |
| `LLMClientManager` | Provider 注册（启动扫描 `llm_provider`）、路由（agentConfigId → providerId → Provider → LLMClient）、API Key 解析（Provider 自身 → `sys_config` 兜底 → 配置文件）、默认回退、热刷新；**模板选型总表**写在类头 |
| `LLMWebClientManager` | 每 Provider 独立 WebClient（独立连接池、baseUrl、认证）、256KB 缓冲、HTTP/2 优先 HTTP/1.1 兜底；过滤器链：并发限流 → 429/5xx 指数退避重试 → 网络类错误固定间隔重试 |
| `ProviderRateLimiter` | 全局并发信号量（不按 QPS） |
| `TokenUsageParser` | 按协议（openai / anthropic / ollama）解析 usage + 成本估算 |
| `TokenPricingConfig` | `llm.pricing` 配置类（元 / 百万 tokens，含峰谷双价） |
| `pricing/` | `PeakPeriodPolicy`、`PeakPeriodProperties`、`HolidayCalendar`（峰谷时段 + 节假日） |
| `ModelCapabilityConfig` / `ModelCapabilityRules` | 推理模型判定、输出上限、视觉规则（yml 只是覆盖层） |
| `LLMErrorFormatter` | 底层异常 → 用户友好错误（官方错误码表 + 上下文超长特判 + 网络类兜底），产出 `task_error` SSE 事件 |
| `ToolCallSequenceSanitizer` | 工具调用序列清洗（assistant tool_calls ↔ tool 消息配对） |
| `LlmEndpointHealthChecker` / `LlmEndpointHealthRegistry` / `HealthyAddressResolverGroup` | 端点健康检查与 DNS 地址兜底解析 |

## 3. 对外接口（`/api/llm-providers`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `` | 所有已启用 Provider 列表 |
| GET | `/templates` | 全部内置模板的能力档案（新建 Provider 时预览/下拉） |
| GET | `/capabilities` | 批量能力（前端一次预热） |
| GET | `/{code}/capabilities` | 单个 Provider 能力（含凭证就绪判定，能精确到「缺 secretKey」） |
| GET | `/{id}` | 单个 Provider 详情 |
| POST | `` | 创建 Provider |
| PUT | `/{id}` | 更新 Provider |
| DELETE | `/{id}` | 删除 Provider |
| GET | `/{code}/balance` | 查询 Provider 余额（前端进入聊天页及每次对话结束后调用） |
| GET | `/{code}/models` | 用已保存配置拉取模型列表 |
| POST | `/models/probe` | 按未保存的配置试拉模型列表 |

## 4. 核心流程

### 4.1 初始化与路由（`LLMClientManager`）

- `@PostConstruct` 扫描 `llm_provider`（启用的）→ 按 `ProviderRegistry` 的 `adapterType` **查表**创建适配器（不再有 switch）；
- 路由：`agentConfigId → providerId → Provider → LLMClient`；API Key 解析顺序：Provider 自身 → `sys_config` 兜底 → 配置文件；Agent 未绑定 Provider 用默认 Provider；
- 热刷新 `refreshClients` 先 `webClientManager.evictAll()`——baseUrl / apiKey / 认证头变化必须重建 WebClient。

### 4.2 模板选型总表（`requestTemplate` → 适配器）

| 模板 | 适配器 | 适用 | 不要用于 |
|---|---|---|---|
| `deepseek` | `DeepSeekClient` | DeepSeek 官方（thinking.type / reasoning_effort 原生语义） | 方舟上的 DeepSeek、中转站 |
| `volcengine` / `ark` / `doubao` | `VolcengineArkClient` | 火山方舟（豆包及托管模型） | DeepSeek 官方、第三方兼容中转 |
| `bailian` / `qwen` / `dashscope` / `tongyi` | `BailianClient` | 阿里云百炼（含其托管的第三方模型） | DeepSeek 官方、火山方舟、其它兼容服务 |
| `gpt` / `gpt-official` / `chatgpt` | `GptClient` | OpenAI 官方 GPT / o 系列（`max_completion_tokens` + `reasoning_effort` 全档位 + `stream_options`） | 第三方兼容服务（它们常不支持这些参数） |
| `openai` | `OpenAIClient` | **公共契约**：Azure / OpenRouter / 中转站 / vLLM / LM Studio / One-API 等 | 需要 `reasoning_effort` 档位的 OpenAI 官方 |
| `anthropic` | `AnthropicClient` | **公共契约**：Anthropic 官方 / Claude 中转 / 各家 `/anthropic` 兼容层 | OpenAI Chat Completions 协议的服务 |
| `ollama` | `OllamaClient` | 本机/内网 Ollama（`/api/chat`），离线与数据不出网 | 云端 OpenAI 兼容 API |
| `mimo` / `xiaomi-mimo` | `MiMoClient` | 小米 MiMo 开放平台 v2.5 系列（多模态） | 其它兼容服务 |
| `minimax` / `minimax-cn` / `minimax-intl` | `MiniMaxClient` | MiniMax OpenAI 兼容端点（M3 / M2.x） | MiniMax 的 `/anthropic` 端点 |
| `mistral` | （`ProviderRegistry` 内模板） | Mistral 系列 | — |
| `custom` | `OpenAIClient`（最小兼容模式） | 未知网关兜底 | 能匹配具体模板时优先具体模板 |

### 4.3 新增 Provider 的 SOP（`LLMClient` 类头 A/B/C/D 四组清单）

**A 必写（不做跑不通）**
1. `XxxClient extends AbstractLLMClient`（不建议直接实现接口，基类已包办发送/超时/SSE/错误提取）；
2. 实现 `buildThinkingParams(String)`（唯一 abstract）——入参只会是归一化后的 5 档（none / low / medium / high / max）或空串（auto），**不要比较原始字符串**；
3. 实现 3 个响应解析方法（流式正文增量、流式思考增量、非流式正文）；
4. 工具调用增量必须转成 OpenAI 的 `choices[].delta.tool_calls`（`index / id / function.arguments`）结构，且 `assistant.tool_calls` 与 `role=tool` 严格一一配对——否则「能聊天、一调工具就断」；
5. 在 `ProviderRegistry` 登记档案（`template` / `aliases` / `adapterType` / `auth`）——**这是唯一的注册点**：不要再改 `LLMClientManager.createClient` 或 `LLMWebClientManager` 的认证头逻辑；解析一律走 `ProviderRegistry.resolveFor(requestTemplate, code, baseUrl)`（支持前缀匹配，不要自己写查找）。

**B 能力开关（漏了不报错，只会静默缺功能）**

| # | 能力 | 怎么开 | 漏掉的症状 |
|---|---|---|---|
| B1 | 流式 usage（成本） | `getUsageProtocol()` + `requiresStreamUsageOption()` + `llm.pricing.models` | 成本看板金额全空 |
| B2 | `reasoning_content` 回传 | `requiresReasoningPadding()` | thinking 模型第二轮 400 |
| B3 | 必需请求头 | `getRequestHeaders()`（如 `anthropic-version`） | 400 / 401 |
| B4 | 端点路径 | `getChatEndpoint()` | 404 |
| B5 | 图片识别 | `ProviderRegistry.vision` 声明 + 适配器块协议转换（`image_url` ↔ `image/source` 等） | 发图 400 / 图片被静默丢弃 |
| B6 | 文件上传（Files API） | 实现 `FilesApiClient` + 档案 `filesApi` 声明；未声明自动降级「本地存储 + base64 内联」 | 大文件只能用 inline base64 |
| B7 | 联网搜索 | 档案 `search` 声明平台类型 + 对应 ApiClient | 联网只剩通用抓取 |
| B8 | 余额查询 | 档案 `balance` 声明平台类型 + 必要时加 BillingClient | 余额按钮「不支持余额查询」 |
| B9 | 输出上限 / 推理模型判定 | `llm.model-capabilities` + `extraConfig.maxTokens` | 输出被截断、推理模型被塞 temperature 遭拒 |

**C 唯一真相源**：视觉 / Files API / 联网 / 余额 / 计费模式 / 适配器选型 / 认证头——全部只在 `ProviderRegistry` 声明一处，其余位置是消费者。
**D 前端与测试**：v3 前端的模板下拉与能力徽章已跟随后端（`/templates`、`/capabilities`），新增模板无需改前端；旧版 `frontend/` 是废弃副本，不要扩展。

### 4.4 能力档案与能力接口

- 11 个内置模板：deepseek、volcengine、bailian、gpt、openai、anthropic、ollama、mimo、minimax、mistral、custom；
- `ProviderRegistry.selfCheck()` 检查别名冲突与适配器覆盖（`ProviderRegistrySelfCheck` 测试调用）；`PROFILES` 顺序参与前缀匹配，不能乱排；
- 前端只做展示：能力结论全部来自后端（`/capabilities`、`/templates`、`/{code}/capabilities`），前端 `provider-capability.ts` 只在后端不可达时离线兜底。

### 4.5 用量与计费（`TokenUsageParser` + `TokenPricingConfig`）

- 三种 usage 协议由适配器 `getUsageProtocol()` 声明：`openai`（最后一个 chunk 的 usage）、`anthropic`（`message_start` + `message_delta` 两处）、`ollama`（NDJSON `done=true` 行，**不估算成本**）；
- 单价配置：`llm.pricing.models.<模型>`（元 / 百万 tokens；`cache-hit-input` / `cache-miss-input` / `output`，Anthropic 另有 `cache-write-input`；支持前缀匹配）；
- **未配置单价的模型不做估算**（`resolve()` 返回 null → `cost_estimate` 落 NULL，前端隐藏金额）——不回退默认价；
- 峰谷定价（DeepSeek 官方独有）：`llm.pricing.peak-period`，时区显式 `Asia/Shanghai`，高峰窗口 `09:00-12:00`、`14:00-18:00`（周一至周五、非法定节假日），空闲价为高峰 50%；节假日表 `classpath:holidays/cn-holidays.json` 离线兜底 + 每日 03:00 异步刷新，**计费主链路绝不联网**；`enabled=false` 是紧急回滚开关；
- 套餐制（`pricingMode`）不算金额。

### 4.6 限流与重试（`LLMWebClientManager` + `ProviderRateLimiter`）

- 全局并发信号量：`llm.rate-limit.max-concurrency`（默认 500）、`max-wait-ms`（默认 5000，占满超时报「Provider 繁忙」且不再重试）；
- 429/5xx：指数退避重试（`max-attempts` 3，`base-delay-ms` 1000，`max-delay-ms` 10000）；**流式安全**：只在响应头阶段重试，不重放流式数据；
- 网络类错误（DNS / 拒绝连接 / 超时）：固定间隔重试（`network-max-retries` 3 × `network-interval-ms` 5000）；
- 每 Provider 独立连接池（maxIdle 40s / maxLife 5min）、256KB 内存缓冲（容纳大 tool_calls JSON）、HTTP/2 优先 + HTTP/1.1 兜底。

### 4.7 错误格式化（`LLMErrorFormatter`）

按 DeepSeek 官方错误码表转换（400 / 401 / 402 / 422 / 429 / 500 / 503）+ 400 上下文超长特判 + 网络类异常兜底 → `FriendlyError(title, message, status, errorKey, retryable, raw)` → 发 `task_error` SSE 事件，同时写入 `agent_task.error_message`（供刷新后「任务中断 / 一键继续」）。

### 4.8 余额与模型列表

- `GET /{code}/balance`：按 `ProviderRegistry.balance` 查表分派（DeepSeek 余额、火山/阿里云账单、MiniMax 套餐、MiMo Cookie 等）；
- `GET /{code}/models`（已保存配置）/ `POST /models/probe`（未保存配置）。

## 5. 配置（`application.yml` → `llm.*`）

| 键 | 说明 |
|---|---|
| `retry.*` | 429/5xx 指数退避（`max-attempts=3` / `base-delay-ms=1000` / `max-delay-ms=10000`）+ 网络类固定重试（`network-max-retries=3` / `network-interval-ms=5000`） |
| `rate-limit.*` | `enabled` / `max-concurrency=500` / `max-wait-ms=5000`（全局并发信号量） |
| `pricing.peak-period.*` | 峰谷开关 / `zone` / `peak-multiplier` / `windows` / `holiday.*`（AUTO / BUILTIN_CN / REMOTE / CONFIG_ONLY / NONE） |
| `pricing.models.*` | 各模型单价（空 = 只统计 token 不显示金额） |
| `model-capabilities.*` | `reasoning-model-prefixes`、`effort-none-supported-prefixes`、`effort-minimal-supported-prefixes`、输出上限、视觉规则覆盖（默认来自 `ProviderRegistry`） |

## 6. 依赖与协作

- 允许依赖（`llm` 行）：`ops`、`platform`（最单薄的依赖面）。
- 被依赖：`chat` / `agent`（对话与子 Agent）、`cost`（用量与定价）、`asset`（视觉能力）、`knowledge`（经验总结）、`workspace`、`tool` 等——全部经 `LLMClientManager`、`ProviderConfigService`、`TokenUsageParser` 等门面或组件。
- 表：`llm_provider`（本域）；`llm_token_usage` 属 cost 域。

## 7. 测试

| 测试 | 关注点 |
|---|---|
| `llm/profile/ProviderRegistrySelfCheck` | 档案完整性、别名不冲突、适配器覆盖 |
| `llm/profile/AuthHeaderEquivalenceTest`、`BalanceDispatchEquivalenceTest`、`ProviderResolveConsistencyTest` | 认证头、余额分派、档案解析一致性 |
| `llm/support/AdapterVisionMatrixTest`、`BailianAdapterTest`、`GptAdapterTest`、`MiniMaxAdapterTest`、`VolcengineAdapterTest` | 各适配器块协议与思考/参数行为 |
| `llm/support/TokenUsageMultiProtocolTest`、`ReasoningPaddingTest`、`PricingModeGuardTest`、`DeepSeekToolsApiClientTest` | 多协议用量、reasoning 回传、套餐制不估价、工具 API |
| `llm/support/pricing/PeakPricingTest` | 峰谷定价与节假日 |
| `llm/service/ProviderCapabilityServiceTest`、`llm/service/impl/ModelListServiceImplTest`、`ProviderBalanceServiceImplTest` | 能力接口、模型列表、余额 |
| `llm/mapper/ProviderConfigMapperXmlTest` | Mapper XML 与接口一致 |

## 8. 改动注意

- **新增 / 修改任何 Provider 能力，只改 `ProviderRegistry` 一处**；消费方一律 `resolveFor(...)`，别再自己写「template 为空用 code」的查找。
- 别在 `LLMClientManager` 或 `LLMWebClientManager` 里恢复 switch 分派。
- 成本：未配置单价就返回 null（不估算），不得回退默认价；峰谷节假日走离线兜底，计费主链路不联网。
- 流式安全：重试只允许在响应头阶段，不能重放流式数据。
- `LLMClient` 类头里的两处表述已过时，改这个文件时可顺手清掉：①「同步更新 `docs/LLM_PROVIDER_SYSTEM.md` 第 9.1 节」——该文档已删除；②「本项目用 main 方法 + 手写 check，pom 无 junit 依赖」——现在已有 JUnit 5 `@Test` 与 `SelfCheckSuiteTest`。

## 9. 一次性短文本补全门面（`LlmQuickAskService`，第二版）

桌宠说话（`POST /api/pet/chat`）走这个门面 —— **唯一语义**：一次性、非流式、无工具、无会话上下文的短文本补全。别往里塞流式 / 工具循环 / 会话相关内容。

| 类 | 位置 | 职责 |
|---|---|---|
| `LlmQuickAskService` / `LlmQuickAskServiceImpl` | `llm/service/`、`llm/service/impl/` | 解析 provider → 建请求体 → `blockingChat` → 取正文 → 解析 usage；**不抛异常**（任何失败 `success=false` + `error` 枚举） |
| `QuickAskCommand` | `llm/model/dto/` | `{systemPrompt, history[], userText, maxTokens, timeoutMs, temperature}` |
| `QuickAskResultVO` | `llm/model/vo/` | `{success, content, error, provider, model, usage, elapsedMs}` |
| `QuickAskUsageVO` | `llm/model/vo/` | llm 域的用量 / 计价快照 DTO（**跨域解耦点**） |

要点：

- **provider 解析用真实 API**：`getFirstProviderCode()` 判「有没有配 provider」（**不要用 `getFirstClient()`** —— 一个 provider 都没配时它会造一个兜底 DeepSeek 客户端，拿它判存在性会得出错误结论）→ `getDefaultModel(code)` → `resolveClientByCode(code)`。
- **状态机**：无 provider / 无默认模型 → `NO_PROVIDER`；`blockingChat` 抛异常 → `TIMEOUT`（类名或 message 含 timeout）或 `UPSTREAM_ERROR`；正文为空 → `EMPTY_REPLY`；`userText` 空 → `BAD_REQUEST`。**一律不外抛**。
- **不带工具**：`buildRequestBody(messages, model, temperature, "non-thinking", false, null)` 的 `tools` 恒 `null`；另外写 `max_tokens`。
- **依存约束（红线）**：**本域的新类不得 import `cost.*`** —— 依赖矩阵里 `llm` 行只有 `ops + platform`，而 R6 按 import 的全限定名域前缀判、不区分子包。取用量字段这一步下沉到**已被 allowlist 豁免的** `TokenUsageParser.toQuickAskUsage(...)`（在已豁免文件上新增方法，**不新增豁免条目**），由它内部调既有 `toEntity(...)` 后把字段拷进同域 DTO。
- **谁记账**：门面只回 usage 快照，**记账在 chat 域**（`PetChatServiceImpl` 经 `TokenUsageService.recordUsage` 落 `llm_token_usage`，`conversationId=null`、`turnId='pet:chat'|'pet:proactive'`）—— `chat→cost` 在矩阵内，`llm→cost` 不在。
- **测试**：`LlmQuickAskServiceImplTest`（无 provider / 超时 / 上游异常不外抛 / `max_tokens` 写入 / 请求体无 `tools` / usage 快照）。
