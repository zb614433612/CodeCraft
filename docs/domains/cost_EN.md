> 🌐 中文版：[🇨🇳 COST](./cost.md)

# cost domain — usage and cost statistics

> Version: v5.2.3 ｜ Updated: 2026-12-21
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `cost` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

cost is the **LLM cost statistics domain**: it reads `llm_token_usage` (one real usage row per request), aggregates usage and money by time range / conversation, derives cache hit rate and three-part cost breakdowns, and exposes a facade so chat / conversation can "record a usage row / fetch the latest one / delete a batch".

## 2. Package layout (only 10 classes in this domain)

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `TokenUsageController` | `/api/token-usage/**` (summary, by model, by conversation, detail, by turn, pricing context) |
| `service` | `TokenUsageService` (facade) | single entry for queries, writes and cleanup |
| `service/impl` | `TokenUsageServiceImpl` | aggregation, derived metrics, cost breakdown |
| `mapper` | `LlmTokenUsageMapper` | SQL in `resources/mapper/cost/LlmTokenUsageMapper.xml` |
| `model/entity` | `LlmTokenUsage` | one real usage row per request |
| `model/vo` | `TokenUsageSummaryVO`, `TokenUsageGroupVO`, `TokenUsageTurnVO`, `TokenUsagePeriodBreakdownVO`, `TokenPricingContextVO` | dashboard views |

## 3. HTTP API (`/api/token-usage`)

| Method | Path | Notes |
|---|---|---|
| GET | `/summary` | Summary (`range=today\|7d\|30d\|all`, or `conversationId`), incl. cache hit rate and three-part cost breakdown |
| GET | `/by-model` | Group by model, ordered by cost descending |
| GET | `/by-conversation` | Group by conversation (top N, default 10), with conversation names |
| GET | `/detail` | Per-request usage rows of a conversation |
| GET | `/turns` | Usage merged by turn for a conversation (one prompt fans out into several requests in the tool loop) |
| GET | `/pricing-context` | Pricing context of a provider (unit prices, peak/off-peak spec, pricing mode) |

## 4. Key definitions

### 4.1 Writes and cleanup (called through the facade)

| Method | Caller | Notes |
|---|---|---|
| `recordUsage(LlmTokenUsage)` | chat | normal path with `turn_id` |
| `recordUsageWithoutTurn(LlmTokenUsage)` | chat | degraded path for old schemas without `turn_id` |
| `latestUsage(conversationId)` | chat | latest request's usage (for forwarding real context size to the frontend) |
| `deleteByConversationId(conversationId)` | conversation | cascade cleanup on conversation delete, returns deleted rows |

> These methods must stay on the facade: chat / conversation used to inject this domain's mapper directly, piercing into the data access layer.

### 4.2 Cost definition (since v3.1.1)

- `costEstimate` is the accumulated value computed **at write time using the model's price then**;
- a model **without a configured price writes `NULL`** (SUM ignores it) and counts as unpriced: `pricedRequestCount == 0 && requestCount > 0` means "none of these requests has a price", and the frontend must show `—` rather than ¥0 (never let "unknown" read as "free");
- the derived three-part breakdown (hit / miss / output) is an **approximation** with reference prices — only for observing cost structure, not meant to match any bill; hidden when `breakdownAvailable=false`;
- peak/off-peak: `pricingPeriod` is stored with each row; the breakdown splits by period prices and shows the current period (from llm's `PeakPeriodPolicy`);
- prices, peak policy and pricing mode all belong to the **llm domain** (`TokenPricingConfig` / `ProviderRegistry` / `TokenUsageParser`); cost holds no price configuration.

### 4.3 Entity fields (`LlmTokenUsage`)

`conversationId`, `turnId`, `messageId`, `iteration`, `provider`, `model`, `promptTokens`, `completionTokens`, `totalTokens`, `cacheHitTokens`, `cacheMissTokens`, `reasoningTokens`, `costEstimate`, `pricingPeriod`, `pricingVersion`, `unitPriceSnapshot`, `createdAt`.

### 4.4 Per-turn aggregation

One prompt produces multiple requests inside the tool loop (one usage row per request) — `turnUsage(conversationId)` merges them by `turnId` into "how much this turn cost", used to spot turn inflation.

## 5. Table

| Table | Notes |
|---|---|
| `llm_token_usage` | one real usage row per request; linked to `conversation_message` via `message_id` / `turn_id` (conversation deletion calls the facade for cascade cleanup) |

## 6. Dependencies and collaboration

- Allowed dependencies (`cost` row): `conversation`, `llm`, `platform`.
- Reads: `ConversationService` (conversation names), llm domain (`TokenPricingConfig`, `TokenUsageParser`, `ProviderRegistry`, `PeakPeriodPolicy`).
- Consumers: `chat` (writing rows, latest usage), `conversation` (cascade delete), `ops` (dashboards / inspection). Cross-domain access goes through `TokenUsageService`.

## 7. Tests

| Test | Focus |
|---|---|
| `cost/mapper/LlmTokenUsageMapperXmlTest` | mapper XML vs interface consistency |
| `cost/service/impl/TokenUsageServiceImplTest` | aggregation and derived metrics |

## 8. Change notes

- `costEstimate` NULL is not zero: never treat it as "free";
- the derived three-part cost is an approximation for structure only — never use it for money conclusions;
- price and peak configuration lives in llm only — do not duplicate a price table here;
- schema changes go into `schema.sql` and the entity, and keep the legacy path (`recordUsageWithoutTurn`) in mind;
- other domains must not inject `LlmTokenUsageMapper` directly (guard R2).
