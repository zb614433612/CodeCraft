> 🌐 English Version：[🇬🇧 COST_EN](./cost_EN.md)

# cost 域 — 用量与成本统计

> 版本：v5.1.5 ｜ 更新：2026-12-18
> 上级：[架构全景](../ARCHITECTURE.md) ｜ 依赖矩阵见代码 `ModuleDependencyMatrix`（`cost` 行）

---

## 1. 一句话

cost 是 **LLM 成本统计域**：以 `llm_token_usage`（每轮请求一条真实 usage）为数据源，按时间范围 / 会话维度聚合用量与费用，补齐缓存命中率、三段费用拆分等派生指标，同时给 chat / conversation 提供「记一笔用量 / 取最近一笔 / 删一批」的门面。

## 2. 包结构（本域只有 10 个类）

| 包 | 主要类 | 职责 |
|---|---|---|
| `controller` | `TokenUsageController` | `/api/token-usage/**`（汇总、按模型、按会话、明细、按轮、计价上下文） |
| `service` | `TokenUsageService`（对外门面） | 查询与写入/清理的统一入口 |
| `service/impl` | `TokenUsageServiceImpl` | 聚合、派生指标、费用结构拆分 |
| `mapper` | `LlmTokenUsageMapper` | SQL 在 `resources/mapper/cost/LlmTokenUsageMapper.xml` |
| `model/entity` | `LlmTokenUsage` | 每轮请求的真实用量记录 |
| `model/vo` | `TokenUsageSummaryVO`、`TokenUsageGroupVO`、`TokenUsageTurnVO`、`TokenUsagePeriodBreakdownVO`、`TokenPricingContextVO` | 看板视图 |

## 3. 对外接口（`/api/token-usage`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/summary` | 汇总（`range=today\|7d\|30d\|all`，或传 `conversationId`），含缓存命中率与三段费用拆分 |
| GET | `/by-model` | 按模型分组，按费用倒序 |
| GET | `/by-conversation` | 按会话分组（Top N，默认 10），附会话名 |
| GET | `/detail` | 指定会话的用量明细（逐条请求） |
| GET | `/turns` | 指定会话按「轮」归并的用量（一次提问在工具循环里拆成多次请求） |
| GET | `/pricing-context` | 指定平台的计价上下文（单价、峰谷规格、计价模式） |

## 4. 核心口径

### 4.1 写入与清理（供其他域经门面调用）

| 方法 | 调用方 | 说明 |
|---|---|---|
| `recordUsage(LlmTokenUsage)` | chat | 带 `turn_id` 的正常通道 |
| `recordUsageWithoutTurn(LlmTokenUsage)` | chat | 老库缺 `turn_id` 列的降级通道 |
| `latestUsage(conversationId)` | chat | 最近一次请求的用量（向前端透传真实上下文大小） |
| `deleteByConversationId(conversationId)` | conversation | 删除会话时级联清理，返回删除条数 |

> 这些方法必须收口在门面上：chat / conversation 原先直接注入本域 Mapper，跨域穿透到了数据访问层。

### 4.2 费用口径（v3.1.1 起）

- `costEstimate` 是**落库时按该模型当时单价**算出的累加值；
- 模型**没配单价 → 落 `NULL`**（SUM 自动忽略）并计入未计价请求：`pricedRequestCount == 0 && requestCount > 0` 表示「这批请求都没配单价」，前端应显示 `—` 而不是 ¥0（把「不知道」误读成「免费」）；
- 派生费用拆分（hit / miss / output 三段）用参照单价**近似计算**，只用于观察成本结构占比、与账单无一致义务；`breakdownAvailable=false` 时隐藏；
- 峰谷：`pricingPeriod` 随记录落库，费用结构按各时段单价拆分并展示当前时段（来自 llm 域的 `PeakPeriodPolicy`）；
- 单价、峰谷、计价模式全部来自 **llm 域**（`TokenPricingConfig` / `ProviderRegistry` / `TokenUsageParser`），cost 域不持有价格配置。

### 4.3 实体字段（`LlmTokenUsage`）

`conversationId`、`turnId`、`messageId`、`iteration`、`provider`、`model`、`promptTokens`、`completionTokens`、`totalTokens`、`cacheHitTokens`、`cacheMissTokens`、`reasoningTokens`、`costEstimate`、`pricingPeriod`、`pricingVersion`、`unitPriceSnapshot`、`createdAt`。

### 4.4 按轮聚合

一次提问在工具循环里会产生多条请求（每轮一条 usage）——`turnUsage(conversationId)` 按 `turnId` 归并成「这一轮花了多少」，用于定位轮次膨胀。

## 5. 数据表

| 表 | 说明 |
|---|---|
| `llm_token_usage` | 每轮请求一条真实 usage；与 `conversation_message` 通过 `message_id`/`turn_id` 关联（会话删除时由 conversation 域调门面级联清理） |

## 6. 依赖与协作

- 允许依赖（`cost` 行）：`conversation`、`llm`、`platform`。
- 读取：`ConversationService`（按会话补会话名）、llm 域（`TokenPricingConfig`、`TokenUsageParser`、`ProviderRegistry`、`PeakPeriodPolicy`）。
- 被依赖：`chat`（落库与最近用量）、`conversation`（删除级联）、`ops`（看板/巡检）。跨域必须走 `TokenUsageService`。

## 7. 测试

| 测试 | 关注点 |
|---|---|
| `cost/mapper/LlmTokenUsageMapperXmlTest` | Mapper XML 与接口一致性 |
| `cost/service/impl/TokenUsageServiceImplTest` | 聚合口径与派生指标 |

## 8. 改动注意

- `costEstimate` 为 `NULL` 不等于 0：前端/统计层不得把它当「免费」；
- 派生三段费用只是近似结构占比，不能拿来下金额结论；
- 价格与峰谷配置只改 llm 域，cost 域不要复制一份单价表；
- 新增字段时同步 `schema.sql` 与实体，并考虑老库降级通道（`recordUsageWithoutTurn`）；
- 其他域不得直接注入 `LlmTokenUsageMapper`（守卫 R2）。
