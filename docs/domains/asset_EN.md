> 🌐 中文版：[🇨🇳 ASSET](./asset.md)

# asset domain — file assets (upload · cloud/local dual write · references · vision injection)

> Version: v5.5.2 ｜ Updated: 2026-12-30
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `asset` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The asset domain manages the user's **file assets**: a local copy on disk (`data/file-assets/`, configurable) plus optional upload of images to the provider's Files API (cloud); it maintains asset ↔ conversation/message references and cleans up when references drop to zero, and converts image assets into LLM vision content blocks injected into the last user message.

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `FileAssetController` | `/api/files/**` (upload, list, detail, rename, delete, capability, cloud list/delete, preview) |
| `service` | `FileAssetService` (facade) | upload / query / delete / references / preview |
| `service/impl` | `FileAssetServiceImpl` (1191 lines) | dual-write flow, reference-zero cascade, orphan compensation |
| `mapper` | `FileAssetMapper`, `FileReferenceMapper` | SQL in two XMLs under `resources/mapper/asset/` |
| `model` | entity: `FileAsset`, `FileReference`; dto: `FileObject`, `FilePage`, `FileUploadRequest`; vo: `FileAssetVO`, `FilePageVO`, `CloudFileVO`, `CloudFileListVO`, `CloudFileDeleteResultVO` | — |
| `support` | `FileAssetStore` (local copies, escape guard), `FileVisionService` (vision injection), `FilesApiClient` / `AbstractFilesApiClient` / `FilesApiClientManager` / `FilesApiException`, `support/impl/DeepSeekFilesApiClient`, `AnthropicFilesApiClient` | storage, cloud client, vision injection |

## 3. HTTP API (`/api/files`)

| Method | Path | Notes |
|---|---|---|
| POST | `/api/files` | multipart upload (**≤ 64MB**): images (JPEG/PNG/GIF/WebP) → local copy + cloud Files API; documents (pdf/word/excel/text/code) → local storage only |
| GET | `/api/files` | All files of the current user (cross-conversation, including unreferenced), cursor paging + filters; `withRefs=true` adds references |
| GET | `/api/files/page` | Page-number paging (page / pageSize) + total and storage usage |
| GET | `/api/files/{id}` | Single asset (with references, for history display) |
| PATCH | `/api/files/{id}` | Rename (display name only) |
| DELETE | `/api/files/{id}` | Delete: remote Files API (404 counts as success) → references + row + local copy |
| GET | `/api/files/supported` | Files API capability query (given or default provider) |
| GET | `/api/files/cloud` | Cloud file listing compared with local rows ("registered" / "cloud-only") |
| DELETE | `/api/files/cloud/{fileId}` | Delete cloud file (idempotent: 404 = already gone); cascades local rows with same provider+fileId |
| GET | `/api/files/{id}/preview` | Stream the local copy (images), owner only |

## 4. Key flows

### 4.1 Upload (dual write and compensation)

Flow: **local copy first → remote Files API upload (permanent, no `expires_after`) → insert row**; any failure triggers compensating cleanup.

- Images: `storage_type = cloud` (cloud + local copy);
- Documents: `storage_type = local` (local only — Files API does not parse documents; the `DOC_EXTENSIONS` whitelist matches the `Parser` support so `chat_attachment` can parse them);
- Limits: single file **≤ 64MB** (DeepSeek Files API cap), file / display name ≤ 512, page size ≤ 200;
- Three upload entries: `upload(MultipartFile, ...)`, `uploadLocalBytes(bytes, ...)` (screenshots / paste), `uploadLocalFile(path, ...)` (existing file, no double read into memory).

### 4.2 Local copy storage (`FileAssetStore`)

- Directory `data/file-assets/` (`file-asset.store.dir`), file name `<uuid><ext>`;
- `file_asset.local_path` stores only the file name; the directory is resolved by `FileAssetStore` (record decoupled from storage dir);
- **Escape guard**: after normalisation `resolve(storedName)` must `startsWith(storeDir)`, otherwise null;
- Saving uses **stream copy** (`getInputStream` + `Files.copy`), not `transferTo` (some containers move the temp file, breaking a second read).

### 4.3 Deletion and "reference-zero" cascade

- Single delete: remote delete (404 = success) → references + row + local copy;
- Conversation delete: conversation collects `referencedAssetIds(conversationId)` → `clearReferences` → `cleanupIfUnreferenced(id)` per affected asset; **the body is deleted only when refs reach zero**;
- **Remote delete failure**: mark `status = orphan`, bump `orphan_retry_count`, and let the scheduled `retryOrphanCleanup` retry (batch of 100, toggleable); consecutive failures above the threshold (default 5) escalate to ERROR and keep the row for manual handling.

### 4.4 References (cross-domain via facade only)

| Method | Caller | Notes |
|---|---|---|
| `linkToMessage(fileAssetIds, userId, conversationId, messageId)` | chat | create references when sending |
| `referencesByConversation(conversationId)` | chat | rebuild desktop screenshot messages |
| `referencedAssetIds(conversationId)` | conversation | collect asset ids before deleting a conversation |
| `clearReferences(conversationId)` | conversation | clear references of a conversation |

> Other domains **must not inject this domain's mappers** (guard R2).

### 4.5 Files API client (`FilesApiClient`)

- Unified interface: `upload` / `list` / `retrieve` / `delete` (blocking), responses normalised to `FileObject` / `FilePage`, errors thrown as `FilesApiException`; `supportsVision()` defaults to true;
- `AbstractFilesApiClient` provides the base (WebClient call, field normalisation, error mapping);
- `FilesApiClientManager` dispatches by the **`filesApi` declaration in `ProviderRegistry`** (`deepseek` → `DeepSeekFilesApiClient`, `anthropic` → `AnthropicFilesApiClient`); **unsupported templates return null** — no exception, no guessed client — and the caller falls back to local storage; instance cache key = `code::baseUrl`;
- Auth headers / connection pool / rate limiting / 429·5xx retry reuse `LLMWebClientManager`;
- Privacy stance: **never upload to a provider the user did not choose**; no user file ever goes to a third-party cloud disk silently.

### 4.6 Vision injection (`FileVisionService`)

- `buildFileBlocks(fileAssetIds, ...)`: Files API available → `{"type":"file","file_id":"..."}`; otherwise local base64 fallback `{"type":"image_url","image_url":{"url":"data:<mime>;base64,...","detail":"auto"}}`;
- Limits: at most **8 images** per request; base64 fallback total ≤ **32MiB** (estimated with a 1.37 inflation factor); JPEG/PNG/GIF/WebP only;
- `injectBlocksIntoTurnUserMessage(messages, blocks, anchorText)`: injects the blocks into **this turn's** user message (content becomes an array, idempotent); on anchor mismatch it gives up and warns — scanning backwards for "the last user message" hits system continuation / screenshot injection messages, which persist as plain text and never get their blocks rebuilt, breaking the cross-turn prefix;
- `appendVisionWarnings(messages, warnings, anchorText)`: textual hints for invalid / skipped items — **never silently drop an image**; also anchor-scoped and returns whether the rewrite happened, so the caller only syncs the row it actually modified (rewrite and persistence must share one anchor);
- `supportsVisionModel(...)`: model vision check (backend defence, fallback for frontend interception); Caffeine-cached internally;
- **Injection order rule**: the array conversion must happen **after** every string injection (skill / attachment hints / language instruction / detour) — those cast `(String) msg.get("content")`, so converting early causes `ClassCastException`.

### 4.7 Exceptions and transaction semantics

- Controller maps uniformly: `NoSuchElementException` → 404, `IllegalArgumentException` → 400, `IllegalStateException` → 500;
- All responses are sanitised and ownership-checked (`userId`);
- **Methods with remote IO have no `@Transactional`** (remote network calls stay outside transactions; ordering is guaranteed by the call chain).

## 5. Tables

| Table | Key columns |
|---|---|
| `file_asset` | `file_id` (remote id, NULL for local), `provider_code`, `user_id`, `filename`, `display_name`, `mime_type` (magic-number detected), `size`, `local_path` (file name), `storage_type` (cloud / local), `source` (upload / paste), `status` (active / deleted / orphan), `orphan_retry_count`, `expires_at`, `created_at` |
| `file_reference` | `file_asset_id`, `conversation_id`, `message_id`, `created_at` |

- **No DB foreign keys**: remote deletion needs application involvement; cascades are handled explicitly by `FileAssetService`;
- Indexes: `idx_file_asset_user` / `_fid` / `_status`, `idx_file_ref_asset` / `_conv` / `_msg`.

## 6. Configuration

| Key | Notes |
|---|---|
| `file-asset.store.dir` | Local copy directory (default `data/file-assets`) |
| `file-asset.orphan-cleanup.*` | orphan compensation: `enabled`, `interval-ms` (default 30 min), `initial-delay-ms` (default 2 min), `max-retries` (default 5) |

## 7. Dependencies and collaboration

- Allowed dependencies (`asset` row): `llm`, `workspace`, `ops`, `platform` (Files API capability comes from llm's `ProviderRegistry` / `LLMWebClientManager`).
- Consumers: `chat` (upload / references / vision injection), `conversation` (conversation delete cascade), `tool` (`chat_attachment`), `agent`, `workspace`, etc.

## 8. Tests

| Test | Focus |
|---|---|
| `asset/mapper/FileAssetMapperXmlTest` | both mapper XMLs vs interfaces |

(Vision block protocol conversion is covered by `AdapterVisionMatrixTest` in the llm domain.)

## 9. Change notes

- Upload order is "local first → remote → row"; failures must compensate — do not reorder;
- unsupported Files API templates return **null** (no exception, no default client) — that is the privacy stance;
- documents are local-only, images cloud;
- do not move the array conversion earlier in `FileVisionService` (ClassCastException), and keep the warnings for skipped items;
- keep "404 counts as success" and orphan compensation in the delete path;
- local path resolution must keep the `startsWith(storeDir)` escape check.
