> 🌐 中文版：[🇨🇳 GIT](./git.md)

# git domain — Git operations

> Version: v5.2.1 ｜ Updated: 2026-12-20
> Parent: [Architecture panorama](../ARCHITECTURE_EN.md) ｜ Matrix: `git` row of `ModuleDependencyMatrix` (code)

---

## 1. In one sentence

The git domain wraps **git repository operations** as services: workspace (status / diff / add / commit / log), branches and remote sync, irreversible-operation guards (reset / revert / restore), stash, tags and token credentials. Every command goes through `GitCommandExecutor`, so the frontend Git panel and the AI `git` tool share one definition of truth. **No mapper, no DB tables.**

## 2. Package layout

| Package | Key classes | Responsibility |
|---|---|---|
| `controller` | `GitController` | `/api/git/**` (35 endpoints) |
| `service` | `GitWorkspaceService`, `GitHistoryService`, `GitBranchService`, `GitStashService`, `GitTagService`, `GitRemoteService`, `GitAuthService` | seven facades grouped by operation |
| `service/impl` | seven implementations | argument validation, output parsing, error rewrites |
| `support` | `GitCommandExecutor` (single git executor), `GitAuthStore` (encrypted token store), `GitResults` (`{success, output, error}` wrapper) | infrastructure |

## 3. HTTP API (`/api/git`, 35 endpoints)

### 3.1 Workspace and commits

| Method | Path | Notes |
|---|---|---|
| GET | `/status` | Repo status: is repo, current branch, changed files, has token, remotes |
| GET | `/diff?file=&staged=` | File diff, **always against HEAD** (`git diff [--cached] HEAD -- file`) |
| POST | `/add` | Stage files (`all=true` → `git add -A`) |
| POST | `/commit` | Commit (**fails when the index is empty**, no empty commits) |
| GET | `/log?maxCount=` | Commit history (`git log --oneline -n`) |
| POST | `/init` | Init repo (optionally sets remote and saves token) |
| POST | `/unstage` | Unstage (keeps working tree changes); `all=true` unstages everything |
| POST | `/restore` | Discard unstaged changes (`file` or `all=true`) |
| GET | `/show?file=` | File content at HEAD (`git show HEAD:file`) |
| POST | `/restore-hunks` | Restore selected diff hunks (`git apply --reverse`) |

### 3.2 Remote sync

| Method | Path | Notes |
|---|---|---|
| POST | `/pull` | Pull and merge (injects stored token) |
| POST | `/fetch` | Fetch without merging (optional `prune`) |
| POST | `/push` | Push (`-u` / `--force`); rejected push returns an actionable "pull first" hint |
| GET | `/remotes` | `git remote -v` |
| POST | `/remote` | `git remote add` if absent, `git remote set-url` if present |
| DELETE | `/remote` | `git remote remove` (local config only) |

### 3.3 Branches and history

| Method | Path | Notes |
|---|---|---|
| GET | `/branches` | Local + remote branches (with `hasLocal`) + current branch |
| POST | `/branch/checkout-remote` | Checkout remote branch: switch if local exists, else create a tracking branch |
| POST | `/branch/switch` | Switch branch (`git switch`) |
| POST | `/branch/create` | Create (`switch=true` creates and switches) |
| POST | `/branch/delete` | Delete (`force=true` → `-D`) |
| POST | `/merge` | Merge into current branch (optional `--no-ff` + message); conflicts rewritten into actionable hints |
| POST | `/reset` | Reset: `soft` / `mixed` / `hard`; **`hard` requires `confirm=true`** |
| POST | `/revert` | Revert a commit (optional `no_commit`) |

### 3.4 Stash / tags / credentials

| Method | Path | Notes |
|---|---|---|
| POST / GET / POST / POST | `/stash`, `/stash`, `/stash/pop`, `/stash/drop` | stash push / list / pop / drop (optional `stash@{n}`) |
| GET / POST / DELETE / POST | `/tags`, `/tag`, `/tag`, `/tag/push` | tag list / create (`-a -m`) / delete (`git tag -d`) / push (no name → `--tags`) |
| POST / GET / DELETE | `/auth` | Save / check (`hasToken`) / clear Git token |

## 4. Key flows

### 4.1 Unified execution (`GitCommandExecutor`)

| Rule | Reason |
|---|---|
| `ProcessBuilder` with an **argument array** (no shell) | Avoids shell injection; names still need validation because git may parse them as options (see 4.3) |
| 60-second timeout | Prevents hung commands |
| `GIT_PAGER=cat`, `PAGER=cat` | No pager, so the process cannot block |
| **Do not merge stderr** (`redirectErrorStream=false`) | autocrlf warnings and the like must not pollute business output |
| **Inject `HOME`** | `ProcessBuilder` does not inherit the parent environment → `~/.gitconfig` is missing → `core.autocrlf` is lost and `git diff` marks all 786 files as modified |
| Check `.git` existence for non-`init` commands | Fail early with "not a git repo" |
| Token injection | `executeWithAuth` / `executeWithStoredAuth` read the stored token (used by pull / push etc.) |

### 4.2 Credential storage (`GitAuthStore` / `GitAuthService`)

- Written to `<projectRoot>/.git/git-auth.json` after encryption: **AES/GCM** (12-byte IV, 128-bit tag);
- Key comes from env var `ZB_AGENT_GIT_AUTH_SECRET` first, falling back to the built-in default key (backwards compatible);
- **Migration**: legacy AES/ECB ciphertext is detected on read and migrated to GCM automatically;
- The API exposes only `saveToken` / `hasToken` / `clearToken` — **the token is never echoed**.

### 4.3 Guards for dangerous operations

| Rule | Notes |
|---|---|
| `reset --hard` requires `confirm=true` | Otherwise rejected |
| `restore` (`restoreFile`) discards unstaged changes | Requires an explicit `file` or `all=true` |
| `unstage` ≠ `restore` | unstage only removes from the index while keeping working changes; never mix them |
| **Branch / remote names starting with `-` are rejected** | Otherwise they are parsed as options (`--force` / `--orphan` injection) |
| Conflict rewriting | merge / revert / rejected push rewrite raw git output into actionable hints (e.g. "pull first") |

### 4.4 Result wrapper (`GitResults`)

Uniform `{success, output, error}`: failures also carry `error` (= output); "command not executed" errors (argument validation) use `GitResults.error(message)`. Controller and services share this wrapper so failure fields never drift.

### 4.5 Relation to the tool domain

The AI `git` tool (`GitTool`, six-in-one) and the frontend Git panel share this domain's services; the merged legacy tools (`GitQueryTool`, `GitSubmitTool`, `GitBranchTool`, `GitStashTool`, `GitTagTool`, `GitRemoteTool`) became `InternalTool` and are no longer registered in `ToolRegistry`.

## 5. Configuration

No `application.yml` section; the credential key comes from env var `ZB_AGENT_GIT_AUTH_SECRET`; repo-level proxy etc. live in `.git/config` and are not managed by this domain.

## 6. Dependencies and collaboration

- Allowed dependencies (`git` row): `workspace`, `ops`, `platform`.
- Consumers: `tool` (the `git` tool), `workspace`, `ops`.
- No mapper, no tables; does not depend on conversation / agent / chat.

## 7. Tests

| Test | Focus |
|---|---|
| `git/service/impl/GitWorkspaceServiceImplTest` | status / diff / add / commit / log |
| `git/service/impl/GitBranchServiceImplTest` | branch operations and name validation (`-` prefix rejected) |
| `git/service/impl/GitHistoryServiceImplTest` | reset (confirm gate) / revert / restore / hunks |
| `git/service/impl/GitStashServiceImplTest`, `GitTagServiceImplTest`, `GitRemoteServiceImplTest`, `GitAuthServiceImplTest` | stash, tags, remotes, credentials |

## 8. Change notes

- All git invocations must go through `GitCommandExecutor` (never shell-string commands or the `command` tool);
- `HOME` injection, `GIT_PAGER`, and `redirectErrorStream=false` all come from real incidents — do not "simplify" them away;
- names starting with `-` must be rejected (option injection);
- keep the confirmation gates for `--hard` and `restore`;
- do not break the GCM / ECB migration, and never echo tokens in any API;
- use `GitResults` uniformly — no ad-hoc field names in individual methods.
