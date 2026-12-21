> 🌐 中文版：[🇨🇳 KNOWLEDGE](./knowledge.md)

# knowledge domain — lesson base · skill library · project context

> Version: v5.2.4 ｜ Updated: 2026-12-21
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `knowledge` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The knowledge domain owns three "memory and knowledge" blocks:

1. **lesson base** — auto-capture / turn-end review / detour extraction / semantic normalisation → store → three-stage deterministic search + weighted ranking → feedback loop;
2. **skill library** — skill CRUD, per-agent delivery, Agent Skills standard (`SKILL.md`) import/export and asset resources;
3. **project context injection** — compressing `AGENTS.md` / `CLAUDE.md` and the `.codecraft/tasks/` task ledger into compact text for the engine to persist per turn.

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `LessonController`, `SkillController` | `/api/lessons`, `/api/skills` |
| `mapper` | `LessonMapper`, `LessonRuleMapper`, `LessonNormCacheMapper`, `SkillMapper` | SQL in `resources/mapper/knowledge/` |
| `model/entity` | `Lesson`, `LessonRule`, `LessonNormCache`, `Skill` | lesson, rule, normalisation cache, skill |
| `service/lesson` | `LessonRecorder`, `LessonRecordService`(+impl), `LessonSearchService`(+impl), `LessonAdminService`(+impl), `LessonReviewService`, `LessonDetourService`, `LessonNormalizerService`, `LessonRanker`, `DetourSignalDetector`, `DetourBlockParser`, `ErrorCodeDictionary`, `FailureNormalizer`, `QueryAliasExpander` | capture → review / detour → normalise → search & rank → admin |
| `service/projectcontext` | `ProjectContextProvider`, `ProjectContextConfig`, `AgentsDocService`, `TaskLedgerService` | project instructions + task ledger injection |
| `service/skill` | `SkillService`(+impl), `SkillImportService`(+impl), `SkillExportService`(+impl), `SkillAssetService`(+impl) | skill CRUD, import/export, assets |
| `support` | `SkillCatalogBuilder`, `KeywordSplitter`, `LessonMergeSelector`, `LessonParams`, `OsDetector`, `DetourHintCacheStore` | skill catalog text, tokenising, cluster merge, param comparison, OS detection, detour hint cache |

## 3. HTTP API

### 3.1 `/api/lessons`

| Method | Path | Notes |
|---|---|---|
| GET | `` | Paged lesson query |
| GET | `/{id}` | Lesson detail |
| GET | `/stats` | Lesson base stats (growth dashboard) |
| GET | `/clusters` | Duplicate lesson clusters |
| POST | `/merge` | Merge duplicate clusters |
| PUT | `/{id}` | Edit / complete a lesson |
| POST | `/{id}/feedback` | Report verification result (effective / not) |
| DELETE | `/{id}` | Delete a lesson |

### 3.2 `/api/skills`

| Method | Path | Notes |
|---|---|---|
| GET | `` | Skill list |
| POST | `` | Create skill |
| PUT | `/{id}` | Update skill |
| GET | `/{id}/assets` | Skill asset directory (scripts / references / assets listing) |
| POST | `/{id}/export` | Export as a standard `SKILL.md` directory |
| POST | `/import` | Import from a `SKILL.md` directory |
| DELETE | `/{id}` | Delete skill |

## 4. Key flows

### 4.1 Lesson entity (`Lesson`)

- Status: `STATUS_DRAFT=0` / `ACTIVE=1` / `HIDDEN=2`; source: `auto` / `llm` / `manual` / `review`; type: `FAILURE` / `DETOUR`;
- Fields: `projectKey` (`GLOBAL_PROJECT_KEY = "__global__"` for global), `toolName`, `errorCategory`, `errorCode`, `errorSignature`, `symptom`, `rootCause`, `solution`, `paramsJson`, `applicableCond`, `keywords`, `status`, `source`, `hitCount` / `successCount` / `failCount`, `type`, `goal`, `envParams`, `createdAt` / `updatedAt`;
- Auto-captured drafts carry `PLACEHOLDER_SOLUTION` ("auto-captured, solution pending LLM or human").

### 4.2 Four capture channels

| Channel | Class | Trigger | Notes |
|---|---|---|---|
| Auto-capture | `LessonRecorder` | `ToolExecutor` failure hook → `recordAsync` | **ThreadLocal projectKey must be read on the calling thread**; single thread + bounded queue (500) + discard policy, never blocks the main flow; when `errorCode=UNKNOWN` or `category=OTHER` an async LLM semantic normalisation runs |
| Turn review (C2) | `LessonReviewService` | Turn-end scan of tool failure signals (including "friendly hint" failures) | One async LLM review producing root cause / solution / condition / keywords; idempotent `conversationId:turnId` (TTL 2h, cap 2000); merges with an auto-captured draft sharing the fingerprint |
| Detour channel (C3) | `LessonDetourService` | Turn end, alongside C2 | `DetourSignalDetector` scans three signals (A user negation / B LLM self-reported plan switch / C tool sequence) → idempotent → async LLM judges `worthRecord` and extracts `goal / abandonedApproach / abandonReason / adoptedApproach / solution / keywords` → stored as `DETOUR` (deduped by goal fingerprint, separate from FAILURE); config `lesson.detour.*` |
| Semantic normalisation (P0) | `LessonNormalizerService` | When the rule channel misses | Caches `lesson_norm_cache` (key = md5(toolName\|errorText first 512), TTL 7 days); write-back **fills blanks only, never overwrites**; rule self-learning `lesson_rule` (same pattern promoted after ≥2 hits); short codes must follow `SHORT_CODE_RULE` (10 categories + "tool-domain_phenomenon") |

The rule channel `FailureNormalizer` + `ErrorCodeDictionary` normalises failure text via the `lesson.error-dictionary` regex dictionary (tool + pattern → stable code + category); `QueryAliasExpander` expands synonyms.

### 4.3 Search and ranking (`LessonSearchService` + `LessonRanker`)

- **Three-stage deterministic funnel**: hard filters (tool name / normalised error code / type) → param equality → LIKE fuzzy fallback (multi-word OR, 20 candidates re-ranked by word hits);
- **No vector similarity**: the premise is "a parameter value difference means two different lessons" — field weights + in-candidate IDF suffice, with zero extra dependencies;
- Constants: `SEARCH_LIMIT=10`, `RESULT_TOP_K=3`, `FUZZY_SEARCH_LIMIT=20`;
- **Total score** = strong signals (exact error code `w-exact-code=3.0`, param match `w-param=2.0`) + main signal (relevance = field weight × candidate IDF × coverage, `w-relevance=2.5`; field weights: symptom 3.0 / keywords 2.5 / goal 2.0 / root cause 1.5 / solution 1.0) + light corrections (env compatibility `w-env=0.8` — different OS only downgrades, never excludes; historical effectiveness 0.5; freshness 0.3; hit count 0.2; project bonus 0.4); all overridable via `lesson.ranker.*`, `enabled=false` reverts to old ordering;
- **Dual passive hints**: `SOLUTION` (first lesson with a solution) and `HINT` (first draft without one); their lessonIds always differ;
- **Hit tracking**: search hits carry `baselineSuccess / baselineFail` (prevents double counting), drained by the main loop (`drainSearchHits`) into the feedback loop.

### 4.4 Skill library (`SkillService`)

- Fields: `name`, `description`, `toolNames`, `instructions`, `triggerWords`, `confidence`, `usageCount` / `successCount` / `failCount`, `userId`, `agentType`, `agentConfigId`, plus the Agent Skills standard fields `license` / `compatibility` / `metadata`;
- Confidence Bayesian smoothing `confidence = (success + 1) / (usage + 3)`; skills below 0.1 are retired;
- `updateSkill(Long, Skill patch, Long)` is **patch semantics**: only non-null fields are overwritten (editing a licence never wipes the instructions);
- `listActiveSkills(userId, agentType)` / `listActiveByAgentConfigId(agentConfigId)` feed the engine; `SkillCatalogBuilder` builds the skill catalog text for prompts.

### 4.5 Skill import / export (Agent Skills standard)

- **Export** (`SkillExportServiceImpl`): exactly the 6 standard frontmatter keys; project-specific data goes into `metadata` (all values must be strings or strict validators reject it); **frontmatter is serialised with Jackson YAML, never hand-concatenated** (colons / quotes / newlines in description break YAML); exports `SKILL.md` + `scripts/` `references/` `assets/`;
- **Import** (`SkillImportServiceImpl`), four settled rules: ① name prefers `metadata.codecraft.original_name`, else frontmatter `name`; ② duplicates get `(2)`, `(3)` suffixes; ③ trigger words prefer `metadata.codecraft.trigger_words`, else parse back from description's `Use when 用户提到：…`; ④ confidence restored from `metadata.codecraft.confidence` when present, otherwise 0.5;
- **Two safety boundaries**: copy only `scripts / references / assets` + root regular files (**no recursion into other subdirectories**, preventing `node_modules` from being copied when a project folder is chosen by mistake); skip hidden files (`.env`, `.npmrc`, keys);
- Assets are managed by `SkillAssetService`.

### 4.6 Project context injection (`projectcontext`)

`ProjectContextProvider` is a **pure text generator**: never touches message lists, never persists; the injection position is fixed by the caller via DB id order — identical content must land at the same relative position across turns (a moving position invalidates the prefix cache from the break point). Output carries the fingerprint `<!--pc v=1`.

| Source | Implementation | Notes |
|---|---|---|
| Project instructions `AGENTS.md` / `CLAUDE.md` | `AgentsDocService` | **read-only**; predictability over cleverness (no semantic merging; first configured file wins, and the user/model is told the other exists); over budget degrades to a section outline (max 20, skipping `#` inside code fences); 50-entry cache; hints when older than 6 months; read failures return null silently |
| Task ledger `.codecraft/tasks/` | `TaskLedgerService` | Three files: `task_plan.md` (rewritable), `progress.md` / `findings.md` (**append-only**); per-domain dirs `.codecraft/tasks/<domain>/` with `_archive/`; `.session` file maps two operations to one domain; tri-state marks `- [ ]` / `- [-]` / `- [x]` (same length for prefix slicing); **all write failures only log** |

`agentsDocWriteNotice(filePath)` returns a visible reminder when the AI writes an instructions file (reminder, not blocking — the tool cannot distinguish user-requested edits from unauthorized ones, so it makes them visible). Config under `codecraft.project-context.*` (`enabled`, `inject-agents-doc`, `agents-doc-files`, `budget-agents-doc=4000`, `agents-doc-outline-fallback`, `max-file-size`, `inject-task-ledger`, `budget-task-ledger=1200`, `task-archive-days=30`).

## 5. Tables

| Table | Notes |
|---|---|
| `lesson` | Lesson rows (fields in 4.1) |
| `lesson_rule` | Normalisation rules (`text_pattern` → `error_category` + `error_code`; `status` 0 candidate / 1 active; `hit_count` / `match_hit_count`; `source` llm / manual) |
| `lesson_norm_cache` | Semantic normalisation cache (`cache_key` → category / code / root cause / solution) |
| `skill` | Skills (fields in 4.4) |

## 6. Configuration

| Key | Notes |
|---|---|
| `lesson.error-dictionary.*` | Failure text features → stable code + category (with synonym map) |
| `lesson.ranker.*` | Ranking weights (`enabled`, `w-exact-code`, `w-param`, `w-relevance`, `w-env`, `w-effective`, `w-fresh`, `w-hit`, `w-project`, `fresh-scale-days=240`) |
| `lesson.detour.*` | Detour channel switch and signal switches (`enabled`, `signal-a`, ...) |
| `codecraft.project-context.*` | Project context injection (instructions + ledger) |

## 7. Dependencies and collaboration

- Allowed dependencies (`knowledge` row): `llm` (LLM calls for normalisation / review / detour extraction), `tool` (tool metadata), `workspace` (project root / file reads), `ops`, `platform`.
- Consumers: `chat` (lesson retrieval injection, project context injection, skill catalog), `tool` (the `lesson` tool), `agent` (sub-agents inherit project instructions / skills), `ops` (export category), `workspace`, `p2p`, etc.

## 8. Tests

| Test | Focus |
|---|---|
| `knowledge/mapper/KnowledgeMapperXmlTest` | four mapper XMLs vs interfaces |
| `knowledge/service/lesson/impl/LessonRecordServiceImplTest`, `LessonSearchServiceImplTest`, `LessonAdminServiceImplTest` | record / search / admin |
| `knowledge/service/projectcontext/AgentsDocServiceTest`, `AgentsDocDedupeTest`, `TaskLedgerServiceTest` | instructions reading, dedupe, task ledger |
| `knowledge/service/skill/SkillImportServiceTest`, `SkillExportServiceTest`, `SkillAssetServiceTest`, `impl/SkillServiceImplTest` | skill import/export, assets, CRUD |

## 9. Change notes

- All three capture channels are **async + bounded queue + discard policy**; never make them synchronous; `projectKey` must be read on the calling thread;
- never add vectors to lesson search or regress to env-only ranking (each weight in `LessonRanker` corresponds to a past defect);
- normalisation write-back fills blanks only; short codes must follow `SHORT_CODE_RULE` (otherwise fingerprints diverge across channels and one pit becomes two lessons);
- skill export: top-level keys limited to the 6 standard ones, project fields in `metadata` (strings only); import copies standard dirs only and skips hidden files;
- `AgentsDocService` is read-only; task ledger write failures only log; keep the `<!--pc v=1` fingerprint and the "same relative position across turns" rule;
- `LessonDetourService` / `LessonNormalizerService` headers still reference the deleted `docs/LESSON_GROWTH_OPTIMIZATION.md` (§5 / §4.3) — clean up when touching those files.
