> 🌐 中文版：[🇨🇳 LLM](./llm.md)

# llm domain — LLM provider integration

> Version: v5.2.0 ｜ Updated: 2026-12-20
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `llm` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The llm domain is the **unified integration layer for all model platforms**: provider CRUD, protocol adapters (multiple templates), capability profiles (`ProviderRegistry` is the single source of truth), usage parsing and cost estimation, balance queries, model-list probing, error formatting and rate limiting / retries.

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `LLMProviderController`, `ProviderBalanceController`, `ProviderModelListController` | all `/api/llm-providers` endpoints |
| `service` | `ProviderConfigService`, `ProviderCapabilityService`, `ProviderBalanceService`, `ModelListService` | config CRUD, capability answers, balance, model list |
| `service/impl` | implementations of the four interfaces | — |
| `mapper` | `ProviderConfigMapper` | SQL: `resources/mapper/llm/ProviderConfigMapper.xml`, table `llm_provider` |
| `model` | entity: `ProviderConfig`; dto: `ModelListProbeRequest`; vo: `ProviderCapabilityVO`, `ProviderBalanceVO` | — |
| `profile` | `ProviderRegistry` (**single lookup entry for capability profiles, 11 built-in templates**), `ProviderProfile` (profile fields: `template` / `aliases` / `adapterType` / `auth` / `vision` / `search` / `balance` / `filesApi` / `pricingMode` / `display` / `peakPricing` …) | pure static lookup (no beans, no network) |
| `support` | adapters and infrastructure (see table below) | adapters / routing / transport / usage / pricing / rate-limit / health / errors |

### support package cheatsheet

| Class | Responsibility |
|---|---|
| `LLMClient` | unified interface + the **A/B/C/D checklist for adding a provider** (SOP) |
| `AbstractLLMClient` | base class: request skeleton, stream/blocking send, timeouts, SSE frame parsing, error-body extraction, auth headers; subclasses implement 1 abstract method (`buildThinkingParams`) and override 8 hooks as needed |
| Adapters | `DeepSeekClient`, `VolcengineArkClient`, `BailianClient`, `GptClient`, `OpenAIClient`, `AnthropicClient`, `OllamaClient`, `MiMoClient`, `MiniMaxClient` |
| Platform API clients | `MiniMaxCodingPlanClient`, `BailianToolsApiClient`, `DeepSeekToolsApiClient`, `VolcengineSearchApiClient`, `AliyunBillingClient`, `VolcengineBillingClient` |
| `LLMClientManager` | provider registration (scans `llm_provider` at startup), routing (agentConfigId → providerId → Provider → LLMClient), API key resolution (provider own → `sys_config` fallback → config file), default fallback, hot refresh; the **template selection table** lives in the class header |
| `LLMWebClientManager` | one WebClient per provider (own connection pool, baseUrl, auth), 256KB buffer, HTTP/2 preferred with HTTP/1.1 fallback; filter chain: concurrency limit → 429/5xx exponential backoff → fixed-interval network retry |
| `ProviderRateLimiter` | global concurrency semaphore (not QPS based) |
| `TokenUsageParser` | parses usage by protocol (openai / anthropic / ollama) and estimates cost |
| `TokenPricingConfig` | `llm.pricing` configuration (CNY per million tokens, incl. peak/off-peak) |
| `pricing/` | `PeakPeriodPolicy`, `PeakPeriodProperties`, `HolidayCalendar` (peak windows + holidays) |
| `ModelCapabilityConfig` / `ModelCapabilityRules` | reasoning-model detection, output caps, vision rules (YAML is only an override layer) |
| `LLMErrorFormatter` | low-level exceptions → user-friendly errors (official error-code table + context-length special case + network fallback), emits the `task_error` SSE event |
| `ToolCallSequenceSanitizer` | tool-call sequence clean-up (assistant tool_calls ↔ tool messages pairing) |
| `LlmEndpointHealthChecker` / `LlmEndpointHealthRegistry` / `HealthyAddressResolverGroup` | endpoint health checks and DNS fallback resolution |

## 3. HTTP API (`/api/llm-providers`)

| Method | Path | Notes |
|---|---|---|
| GET | `` | All enabled providers |
| GET | `/templates` | Capability profiles of all built-in templates (preview / dropdown when creating) |
| GET | `/capabilities` | Bulk capabilities (warm-up for the frontend) |
| GET | `/{code}/capabilities` | Single provider capability (incl. credential readiness, can pinpoint "missing secretKey") |
| GET | `/{id}` | Single provider detail |
| POST | `` | Create provider |
| PUT | `/{id}` | Update provider |
| DELETE | `/{id}` | Delete provider |
| GET | `/{code}/balance` | Query provider balance (called on entering the chat page and after each turn) |
| GET | `/{code}/models` | Fetch model list using saved config |
| POST | `/models/probe` | Probe model list with unsaved config |

## 4. Key flows

### 4.1 Initialisation and routing (`LLMClientManager`)

- `@PostConstruct` scans `llm_provider` (enabled rows) → creates adapters **by table lookup** on `ProviderRegistry.adapterType` (no more switch);
- Routing: `agentConfigId → providerId → Provider → LLMClient`; API key order: provider own → `sys_config` → config file; agents without a provider use the default provider;
- Hot refresh `refreshClients` calls `webClientManager.evictAll()` first — changed baseUrl / apiKey / auth header must rebuild the WebClient.

### 4.2 Template selection table (`requestTemplate` → adapter)

| Template | Adapter | Use for | Do not use for |
|---|---|---|---|
| `deepseek` | `DeepSeekClient` | DeepSeek official (thinking.type / reasoning_effort native semantics) | DeepSeek on Ark, relay stations |
| `volcengine` / `ark` / `doubao` | `VolcengineArkClient` | Volcengine Ark (Doubao and hosted models) | DeepSeek official, third-party relays |
| `bailian` / `qwen` / `dashscope` / `tongyi` | `BailianClient` | Alibaba Cloud Bailian (incl. third-party models it hosts) | DeepSeek official, Ark, other compatible services |
| `gpt` / `gpt-official` / `chatgpt` | `GptClient` | OpenAI official GPT / o series (`max_completion_tokens` + full `reasoning_effort` tiers + `stream_options`) | third-party compatible services |
| `openai` | `OpenAIClient` | **common contract**: Azure / OpenRouter / relays / vLLM / LM Studio / One-API etc. | OpenAI official needing `reasoning_effort` tiers |
| `anthropic` | `AnthropicClient` | **common contract**: Anthropic official / Claude relays / vendors' `/anthropic` layers | OpenAI Chat Completions services |
| `ollama` | `OllamaClient` | local / intranet Ollama (`/api/chat`), offline | cloud OpenAI-compatible APIs |
| `mimo` / `xiaomi-mimo` | `MiMoClient` | Xiaomi MiMo platform v2.5 series (multimodal) | other compatible services |
| `minimax` / `minimax-cn` / `minimax-intl` | `MiniMaxClient` | MiniMax OpenAI-compatible endpoints (M3 / M2.x) | MiniMax's `/anthropic` endpoint |
| `mistral` | (template in `ProviderRegistry`) | Mistral series | — |
| `custom` | `OpenAIClient` (minimal compat mode) | fallback for unknown gateways | prefer a specific template when one matches |

### 4.3 SOP for a new provider (`LLMClient` class header, groups A/B/C/D)

**A. Required (won't work otherwise)**
1. `XxxClient extends AbstractLLMClient` (don't implement the interface directly — the base handles sends/timeouts/SSE/error bodies);
2. implement `buildThinkingParams(String)` (the only abstract method) — the input is always one of the 5 normalised tiers (none / low / medium / high / max) or empty (auto); **never compare raw strings**;
3. implement 3 response parsers (streaming content delta, streaming reasoning delta, blocking content);
4. convert tool-call deltas into OpenAI's `choices[].delta.tool_calls` (`index / id / function.arguments`) and keep `assistant.tool_calls` strictly paired with `role=tool` — otherwise "chat works, tools break";
5. register a profile in `ProviderRegistry` (`template` / `aliases` / `adapterType` / `auth`) — **the only registration point**: do not touch `LLMClientManager.createClient` or the auth logic in `LLMWebClientManager`; always resolve via `ProviderRegistry.resolveFor(requestTemplate, code, baseUrl)` (prefix matching included — do not hand-roll the lookup).

**B. Capability switches (missing them fails silently)**

| # | Capability | How to enable | Symptom when missing |
|---|---|---|---|
| B1 | streaming usage (cost) | `getUsageProtocol()` + `requiresStreamUsageOption()` + `llm.pricing.models` | cost board shows no money |
| B2 | `reasoning_content` pass-back | `requiresReasoningPadding()` | thinking models 400 from the second turn |
| B3 | required headers | `getRequestHeaders()` (e.g. `anthropic-version`) | 400 / 401 |
| B4 | endpoint path | `getChatEndpoint()` | 404 |
| B5 | vision | `ProviderRegistry.vision` + block protocol conversion (`image_url` ↔ `image/source` …) | image 400 / silently dropped |
| B6 | Files API | implement `FilesApiClient` + declare `filesApi`; undeclared falls back to local storage + inline base64 | large files only inline base64 |
| B7 | web search | declare `search` type in the profile + the matching ApiClient | search falls back to generic scraping |
| B8 | balance | declare `balance` type + add a BillingClient if needed | balance button says "unsupported" |
| B9 | output caps / reasoning detection | `llm.model-capabilities` + `extraConfig.maxTokens` | truncated output, temperature rejected on reasoning models |

**C. Single source of truth**: vision / Files API / web search / balance / pricing mode / adapter selection / auth headers are declared only in `ProviderRegistry`; everywhere else is a consumer.
**D. Frontend & tests**: the v3 frontend's template dropdown and capability badges follow the backend (`/templates`, `/capabilities`) — adding a template needs no frontend change; the legacy `frontend/` is a deprecated copy, don't extend it.

### 4.4 Capability profiles and capability APIs

- 11 built-in templates: deepseek, volcengine, bailian, gpt, openai, anthropic, ollama, mimo, minimax, mistral, custom;
- `ProviderRegistry.selfCheck()` verifies alias conflicts and adapter coverage (called by `ProviderRegistrySelfCheck`); `PROFILES` order matters for prefix matching;
- the frontend only displays: every capability verdict comes from the backend (`/capabilities`, `/templates`, `/{code}/capabilities`); `provider-capability.ts` is only an offline fallback when the backend is unreachable.

### 4.5 Usage and billing (`TokenUsageParser` + `TokenPricingConfig`)

- three usage protocols declared by each adapter's `getUsageProtocol()`: `openai` (usage in the last chunk), `anthropic` (`message_start` + `message_delta`), `ollama` (NDJSON `done=true` line, **no cost estimation**);
- prices: `llm.pricing.models.<model>` (CNY per million tokens; `cache-hit-input` / `cache-miss-input` / `output`, plus `cache-write-input` for Anthropic; prefix matching supported);
- **no price configured → no estimate** (`resolve()` returns null → `cost_estimate` NULL, frontend hides money) — never fall back to a default price;
- peak pricing (DeepSeek official only): `llm.pricing.peak-period`, explicit `Asia/Shanghai` zone, peak windows `09:00-12:00` and `14:00-18:00` (Mon–Fri, excluding CN public holidays), off-peak = 50% of peak; holiday table `classpath:holidays/cn-holidays.json` as offline fallback + async refresh at 03:00 daily — **the billing path never touches the network**; `enabled=false` is the emergency rollback switch;
- subscription plans (`pricingMode`) are not estimated.

### 4.6 Rate limiting and retries (`LLMWebClientManager` + `ProviderRateLimiter`)

- global concurrency semaphore: `llm.rate-limit.max-concurrency` (default 500), `max-wait-ms` (default 5000; on timeout report "Provider busy" and do not retry);
- 429/5xx: exponential backoff (`max-attempts` 3, `base-delay-ms` 1000, `max-delay-ms` 10000); **stream-safe**: retried only at the response-header stage, never replaying streamed data;
- network errors (DNS / refused / timeout): fixed-interval retries (`network-max-retries` 3 × `network-interval-ms` 5000);
- per-provider connection pool (maxIdle 40s / maxLife 5min), 256KB memory buffer (big tool_calls JSON), HTTP/2 preferred + HTTP/1.1 fallback.

### 4.7 Error formatting (`LLMErrorFormatter`)

Maps to the DeepSeek official error-code table (400 / 401 / 402 / 422 / 429 / 500 / 503) + 400 context-length special case + network fallback → `FriendlyError(title, message, status, errorKey, retryable, raw)` → emits the `task_error` SSE event and writes `agent_task.error_message` (for "task interrupted / resume" after refresh).

### 4.8 Balance and model lists

- `GET /{code}/balance`: dispatched by table lookup on `ProviderRegistry.balance` (DeepSeek balance, Volcengine / Aliyun billing, MiniMax plans, MiMo cookie, etc.);
- `GET /{code}/models` (saved config) / `POST /models/probe` (unsaved config).

## 5. Configuration (`application.yml` → `llm.*`)

| Key | Notes |
|---|---|
| `retry.*` | 429/5xx backoff (`max-attempts=3` / `base-delay-ms=1000` / `max-delay-ms=10000`) + network fixed retries (`network-max-retries=3` / `network-interval-ms=5000`) |
| `rate-limit.*` | `enabled` / `max-concurrency=500` / `max-wait-ms=5000` (global concurrency semaphore) |
| `pricing.peak-period.*` | peak switch / `zone` / `peak-multiplier` / `windows` / `holiday.*` (AUTO / BUILTIN_CN / REMOTE / CONFIG_ONLY / NONE) |
| `pricing.models.*` | per-model prices (empty = tokens only, no money shown) |
| `model-capabilities.*` | `reasoning-model-prefixes`, `effort-none-supported-prefixes`, `effort-minimal-supported-prefixes`, output caps, vision-rule overrides (defaults come from `ProviderRegistry`) |

## 6. Dependencies and collaboration

- Allowed dependencies (`llm` row): `ops`, `platform` (the narrowest dependency surface).
- Consumers: `chat` / `agent` (chat and sub-agents), `cost` (usage & pricing), `asset` (vision), `knowledge` (lesson summaries), `workspace`, `tool`, etc. — all via `LLMClientManager`, `ProviderConfigService`, `TokenUsageParser` and friends.
- Tables: `llm_provider` (this domain); `llm_token_usage` belongs to cost.

## 7. Tests

| Test | Focus |
|---|---|
| `llm/profile/ProviderRegistrySelfCheck` | profile completeness, alias conflicts, adapter coverage |
| `llm/profile/AuthHeaderEquivalenceTest`, `BalanceDispatchEquivalenceTest`, `ProviderResolveConsistencyTest` | auth headers, balance dispatch, profile resolution consistency |
| `llm/support/AdapterVisionMatrixTest`, `BailianAdapterTest`, `GptAdapterTest`, `MiniMaxAdapterTest`, `VolcengineAdapterTest` | adapter block protocol and thinking/parameter behaviour |
| `llm/support/TokenUsageMultiProtocolTest`, `ReasoningPaddingTest`, `PricingModeGuardTest`, `DeepSeekToolsApiClientTest` | multi-protocol usage, reasoning pass-back, plan-mode pricing guard, tools API |
| `llm/support/pricing/PeakPricingTest` | peak pricing and holidays |
| `llm/service/ProviderCapabilityServiceTest`, `llm/service/impl/ModelListServiceImplTest`, `ProviderBalanceServiceImplTest` | capability APIs, model list, balance |
| `llm/mapper/ProviderConfigMapperXmlTest` | mapper XML vs interface |

## 8. Change notes

- **Add or change any provider capability in `ProviderRegistry` only**; consumers always call `resolveFor(...)` instead of hand-rolling "template falls back to code".
- Never reintroduce switch-based dispatch in `LLMClientManager` or `LLMWebClientManager`.
- Cost: no configured price → return null (no estimate); never fall back to a default price; peak/holiday data is offline-first, the billing path never goes online.
- Stream safety: retries only at the response-header stage; never replay streamed data.

## 9. One-shot short-text facade (`LlmQuickAskService`, v2)

Desktop-pet speech (`POST /api/pet/chat`) goes through this facade — **its only semantics**: one-shot, non-streaming, tool-free, conversation-less short-text completion. Do not push streaming / tool loops / conversation context into it.

| Class | Location | Responsibility |
|---|---|---|
| `LlmQuickAskService` / `LlmQuickAskServiceImpl` | `llm/service/`, `llm/service/impl/` | resolve provider → build body → `blockingChat` → extract text → parse usage; **never throws** (any failure is `success=false` + an `error` enum) |
| `QuickAskCommand` | `llm/model/dto/` | `{systemPrompt, history[], userText, maxTokens, timeoutMs, temperature}` |
| `QuickAskResultVO` | `llm/model/vo/` | `{success, content, error, provider, model, usage, elapsedMs}` |
| `QuickAskUsageVO` | `llm/model/vo/` | usage / pricing snapshot DTO **owned by the llm domain** (the cross-domain decoupling point) |

Must-know points:

- **Provider resolution uses the real API**: `getFirstProviderCode()` decides "is any provider configured" (**never `getFirstClient()`** — with zero providers it fabricates a fallback DeepSeek client, so it cannot detect absence) → `getDefaultModel(code)` → `resolveClientByCode(code)`.
- **State machine**: no provider / no default model → `NO_PROVIDER`; `blockingChat` throws → `TIMEOUT` (class name or message contains "timeout") or `UPSTREAM_ERROR`; empty content → `EMPTY_REPLY`; empty `userText` → `BAD_REQUEST`. **Nothing is thrown outwards.**
- **No tools**: `buildRequestBody(messages, model, temperature, "non-thinking", false, null)` keeps `tools` as `null`; `max_tokens` is written explicitly.
- **Dependency red line**: **new classes in this domain must not import `cost.*`** — the `llm` row of the dependency matrix only allows `ops + platform`, and R6 judges by the domain prefix of every import (no sub-package exemption). Reading usage fields is pushed down into the **already allowlisted** `TokenUsageParser.toQuickAskUsage(...)` (a new method on an exempt file, so **no new allowlist entry**); it calls the existing `toEntity(...)` and copies fields into the same-domain DTO.
- **Who records usage**: the facade only returns the snapshot; **recording happens in the chat domain** (`PetChatServiceImpl` → `TokenUsageService.recordUsage`, `conversationId=null`, `turnId='pet:chat'|'pet:proactive'`) because `chat→cost` is in the matrix while `llm→cost` is not.
- **Tests**: `LlmQuickAskServiceImplTest`.
- Two stale statements in the `LLMClient` class header can be cleaned up when touching that file: ① "also update `docs/LLM_PROVIDER_SYSTEM.md` §9.1" — that doc is deleted; ② "this project uses main() + hand-written checks, pom has no junit dependency" — JUnit 5 `@Test` and `SelfCheckSuiteTest` exist now.
