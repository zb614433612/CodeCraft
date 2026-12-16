> 🌐 中文版：[🇨🇳 WORKSPACE](./workspace.md)

# workspace domain — workspace (files · snapshots · search · build · completion)

> Version: v5.1.1 ｜ Updated: 2026-12-17
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `workspace` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The workspace domain manages the user's **project workspace**: file tree and IO, path resolution and search, **per-turn code snapshots and rollback** (stored on the filesystem, no DB), a javac-AST symbol index, project build / run / terminal exec, editor inline completion (FIM), code formatting, and filesystem operations (copy / move / recycle bin).

> This domain has **no mapper and no DB tables**: snapshots and trash live on the filesystem, the index lives in memory.

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `ProjectController`, `ProjectFsController`, `ProjectBuildController`, `SnapshotController`, `CodeCompletionController` | `/api/project`, `/api/project/fs`, `/api/snapshots`, `/api/code` |
| `service` | `ProjectService`, `SnapshotService`, `CodeIndexService`, `ProjectBuildService`, `FimService`, `CodeFormatService` | six facades |
| `service/impl` | the six implementations (`SnapshotServiceImpl` 1031 lines, `ProjectServiceImpl` ~35KB are the heavyweights) | — |
| `support` | `JavaSourceIndexer` (javac-AST inverted index), `TrashService` (system recycle bin), `RunningProcessManager` (background process + 5000-line output buffer) | infrastructure |
| `model` | entity: `CodeIndex`; dto: `FileInspectDto`, `FileStatDto`; vo: `ProjectTreeNode`, `DirectoryEntry`, `TextMatchVO`, `DefinitionVO` | — |

## 3. HTTP API

### 3.1 `/api/project` (`ProjectController`)

`GET /tree` (file tree with `depth`), `/drives`, `/children` (level navigation), `/inspect` (binary guard), `/read`, `/raw` (raw bytes for image/PDF preview), `/stat` (single stat), `/resolve` (short-path resolution), `/search` (fuzzy file/path), `/search-text` (project-wide text search), `/definition` (Ctrl+click jump), `/symbols` (symbol table); `POST /write`, `POST /format` (Java only for now).

### 3.2 `/api/project/fs` (`ProjectFsController`)

`POST /copy`, `/move`, `/delete`, `/restore`, `/rename`, `/mkdir`, `/touch`.

- `delete` **moves into `.codecraft/trash/` and returns a `trashId`**, undoable via `/restore`;
- `move` degrades to copy + delete across drives;
- `copy` copies directories recursively; `restore` moves content back by `trashId`.

### 3.3 `/api/project` (`ProjectBuildController`)

`POST /build`, `POST /run`, `POST /stop`, `GET /run/status`, `GET /run/output?tail=`, `POST /exec` (terminal entry, 30s default timeout).

### 3.4 `/api/snapshots` (`SnapshotController`)

`GET /list`, `GET /preview` (rollback preview: restore / delete), `POST /rollback`, `GET /session-changes`, `POST /rollback-file`, `POST /rollback-session`, `GET /file-content`.

### 3.5 `/api/code`

`POST /complete` (inline completion).

## 4. Key flows

### 4.1 Code snapshots (`SnapshotService`)

- **Storage**: filesystem `snapshots/<snapshotId>/snapshot.json` + `files/` with a global `.snapshots_index.json` (`totalSize` + entries); no database;
- **Granularity**: a snapshot is created **before** each file modification; **multiple edits in the same `turnId` reuse one snapshot** (`turnIdToSnapshotId`);
- **Quota**: `MAX_SNAPSHOT_SIZE = 500MB`, trimmed down to `TARGET_SNAPSHOT_SIZE = 300MB` (oldest first);
- **Path safety**: metadata records `projectRoot`; any relativized path starting with `..` is treated as an outside-root file (same-drive different-directory `relativize` yields `../../x`, which would escape `files/`); outside-root files rely on `absolutePath`, `relativePath` is display-only;
- **Empty snapshots**: tool fails without changing content → `discardSnapshotIfUnchanged` drops it (no "changed this file" entries without a diff); changed line counts are filled asynchronously by `computeDiffStats`;
- **Rollback**: `previewRollback` (per file `restore` or `delete`; `wasNewFile=true` means delete) → `rollback(snapshotId)` / `rollbackFile(sessionId, relativePath)` / `rollbackSession(sessionId)` / `getSnapshotFileContent(...)`;
- **List enrichment**: `GET /list` returns snapshots ascending and backfills each turn's user prompt (via the conversation facade `getUserPromptMapByTurnIds`);
- **Data classes** (`SnapshotSummary`, `SnapshotMetadata`, `FileEntry`, `RollbackPreview`, nine in total) live on the interface — they are part of the contract so callers never touch the impl package.

### 4.2 Project file service (`ProjectService`)

| Capability | Notes |
|---|---|
| `inspectFile` | Binary guard before reading: existence / size / text-readable / category / message |
| `resolveFilePath` | Resolves a prefix-less short path by suffix match (exact first, max 50, shared exclusion rules) |
| `searchFiles` | Fuzzy file-name / relative-path match; ordering: exact > prefix > contains > path-only; limit 1~300; keyword capped at 200 chars |
| `searchText` | Project-wide line search (case-insensitive); skips build output / deps / IDE dirs; skips files > 2MB or binary extensions; limit 1~500, default 200 |
| `statFile` | One stat only (exists / size / mtime) for editor polling |
| `searchDefinition` | Queries the in-memory inverted index via `CodeIndexService`; no directory walk |

### 4.3 Code index (`CodeIndexService`)

- Builds a **javac AST** inverted index (symbol → files) powering "go to definition" and symbol search;
- Lazy-loaded and cached per project root; callers call `invalidate(rootPath)` after file changes; rebuilt on next access;
- `warmUp()` asynchronously preheats the current project index after startup (non-blocking);
- JDK / third-party symbols are not indexed → empty list.

### 4.4 Build and run (`ProjectBuildService` + `RunningProcessManager`)

- Auto-selects commands by project type (Maven / npm / Gradle); `build` has a timeout cap and **terminates the whole process tree** on timeout (a hung command otherwise holds threads and requests forever);
- `run`: starts in the background (Windows `cmd /c`, others `sh -c`), keeps up to 5000 output lines, `getOutput(tail)` returns the tail;
- `stop`: kills the whole process tree; `getStatus` returns running / pid / elapsed;
- `exec`: runs an arbitrary command in a working directory (terminal entry), 30s default timeout.

### 4.5 Inline completion (`FimService`)

- Builds a Fill-In-Middle request from prefix / suffix (long inputs are windowed: prefix tail, suffix head);
- **Validation**: "prefix + completion + suffix" must splice back to the original; invalid completions are dropped (prevents misplaced text at the cursor);
- Cache hits skip the model call; unmet conditions return an empty result with a `reason` (`disabled` / `failed` / `empty`), never throw.

### 4.6 Code formatting (`CodeFormatService`)

`supports(path)` by extension; `formatJava(content)` formats Java only and **returns the original text on parse failure without throwing** (formatting must never block saving); `selfCheck()` only logs at startup.

### 4.7 Recycle bin (`TrashService`)

Recoverable fallback for out-of-project deletion: uses the desktop recycle bin (`Desktop.moveToTrash`), returning `MOVED` / `UNSUPPORTED` / `FAILED`; **failures never degrade to permanent deletion** — out-of-project files are outside snapshot coverage. Never throws; every exception is caught.

## 5. Configuration

No dedicated `application.yml` section: snapshot quota (500MB / 300MB) and directory name (`snapshots/`) are code constants; the trash directory `.codecraft/trash/` is a filesystem convention; deletion protection and `use-trash` live in tool's `delete-file.*`.

## 6. Dependencies and collaboration

- Allowed dependencies (`workspace` row): `conversation`, `llm`, `tool`, `git`, `datasource`, `knowledge`, `ops`, `platform`.
- Facades: `SnapshotService` (tool creates / discards / stats snapshots), `ProjectService`, `CodeIndexService`, `ProjectBuildService`, `FimService`, `CodeFormatService`.
- Consumers: `tool` (file tools, snapshots, project info), `chat`, `git` (workspace), `asset`, `knowledge`, `ops`, etc.

## 7. Tests

| Test | Focus |
|---|---|
| `workspace/service/SnapshotDirGuardTest` | snapshot directory escape guard |
| `workspace/service/impl/ProjectSearchTest` | file name / text search |
| `workspace/service/CodeIndexSmokeTest` | symbol index smoke test |
| `workspace/service/FormatSmokeTest` | Java formatting |
| `workspace/service/FimServiceBaseUrlTest` | FIM endpoint assembly |

## 8. Change notes

- Snapshot paths: splicing a `relativize` result into `files/` escapes (anything starting with `..` must be treated as outside-root) — read `SnapshotDirGuardTest` before changing this;
- snapshots are "created before edit, discarded when unchanged"; the `restore` / `delete` semantics of rollback preview must not flip;
- keep the two text-search gates (2MB, binary extensions) and directory exclusions — without them large repos take seconds;
- don't flatten the recycle-bin tri-state into a boolean; failures must never permanently delete;
- build / run timeouts must kill the whole process tree;
- keep the FIM splice-back validation; formatting failures must return the original content, not throw.
