> 🌐 中文版：[🇨🇳 FAQ](./FAQ.md)

# Frequently Asked Questions (FAQ)

> Written against the current code (v5.1.8).
> Full build / run / test / packaging steps: [BUILD_AND_RUN_EN.md](../BUILD_AND_RUN_EN.md). Release process: [RELEASE_CHECKLIST_EN.md](./RELEASE_CHECKLIST_EN.md).

---

## 1. Startup and sign-in

### Q1: "Port 8084 already in use" / the backend fails to start

```bash
# Windows
netstat -ano | findstr 8084

# macOS / Linux
lsof -i :8084
```

- Most common cause: a previous CodeCraft did not exit cleanly, so a leftover `java` process (command line contains `codecraft.jar`) still holds the port and the H2 file lock. Fully quit CodeCraft (close all windows and make sure the process is gone), end that java process, then retry.
- On desktop startup failure the error dialog includes the tail of the backend log. Full output lives in `<userData>/runtime/logs/backend-console.log` (Windows: `%APPDATA%\codecraft-desktop\runtime\logs\backend-console.log`) — it records the Java path, JAR path, working directory and raw stdout/stderr.
- The backend log proper is `logs/app.log` (rolling, kept 7 days / 200 MB cap).

### Q2: Why is 8084 reachable only on this machine, not from the LAN?

`server.address` in `application.yml` is pinned to `127.0.0.1`: the backend only serves the local Electron shell and a local browser, by design.
If you really need LAN access (phone debugging / cross-machine use), switch it back to `0.0.0.0` **and tighten the auth layer at the same time** — don't change the bind address alone.

### Q3: What is the default account? How do I change it?

No account is pre-created any more: the first launch opens the onboarding guide where you set the local admin username and password (stored as MD5). There is no password recovery — use "Reset all data" to return to the guide and set a new one.

**Q: Why does the onboarding guide show up again after reinstalling? Why does it keep appearing?**
A: The completion state is kept in a **local install marker** (not on the server), so reinstalling or resetting all data brings the guide back; the account/model steps are skipped automatically when already configured (landing step O1, A1/A2 are dropped from the snapshot). If you quit the guide halfway (neither "Enter CodeCraft" nor "Skip"), the next launch resumes from the first unmet mandatory step.

### Q4: Operations return 401 / "session expired"

Login tokens live 7200 seconds (2 hours), verification codes 60 seconds — both enforced by the caches in `TokenStore`. Sign in again; the frontend redirects to the login page when expired.

### Q5: Startup is slow / seems stuck on first launch

- The first start runs the 100+ DDL statements in `schema.sql`; each H2 fsync is expensive, and `WRITE_DELAY=2000` already batches them. Tens of seconds on slow disks (HDD, antivirus-scanned drives) is normal.
- The desktop shell waits up to 300 seconds for the backend and **keeps extending while the backend is still producing output**; only "no output for a long time + port unresponsive" counts as failure. After ~60 s the splash screen shows a "first start may be slow" hint.
- If there really is no output: check `backend-console.log` — if it only contains the startup header, java never launched (verify the bundled JRE exists and matches the platform architecture).

### Q6: H2 lock errors / `Database may be already in use`

Two processes are using the same DB file (usually a leftover process after a forced kill). Fix:

```bash
# 1) make sure no CodeCraft / java(codecraft.jar) process is running
# 2) delete the lock file and restart
del data\codecraft.lock.db      # Windows
rm  data\codecraft.lock.db      # macOS / Linux
```

---

## 2. Models and conversations

### Q7: Messages get no reply / spinner forever

- Most likely the **provider API key is missing or invalid**: keys are not in config files — they are stored in the local DB (`sys_config` / `llm_provider`) and entered on the "Providers" page.
- Make sure the provider is enabled and the model name is right; look for `401 Unauthorized` in `logs/app.log`.
- 429 / 5xx / network blips are retried with exponential backoff per `llm.retry` (3 attempts by default).

### Q8: What thinking modes exist?

Four levels mapped to `reasoning_effort`: `non-thinking` (off), `thinking_low`, `thinking` (default), `thinking_max`. Configured by `deepseek.thinking-mode`.

### Q9: What happens when the context gets too long?

Nothing is dropped silently. Compaction (`deepseek.compaction`): warn at 70%, compact at 85%, only alert at 95%; the latest 2 turns are protected, and async pre-compaction runs in the background after a request completes.
The global context cap defaults to 1,000,000 tokens and can be overridden per provider (`provider-max-context-tokens`).

### Q10: Tool output got truncated — what happens next?

`ToolResultBudget` truncates **once, before persistence**: keep the head, drop the tail, append the remaining character count. The full text is stored in `tool_result_raw`, and the model pages it back with `read_tool_result(result_id, offset, limit)` instead of re-running the tool.
Per-tool budgets live under `tool.result-budget.tools` in `application.yml` (e.g. `file_explorer: 120000`, `command: 20000`).

### Q11: The AI keeps calling the same tool in a loop

`ToolLoopManager` has built-in repeat detection (same tool + same arguments across consecutive rounds) and terminates the loop with a reason. You can also stop it manually.

---

## 3. Tools and permissions

### Q12: Why do approval dialogs keep popping up? What gets blocked?

Three layers declared via the `@ToolPermission` annotation:

| Scenario | Condition |
|---|---|
| Data impact | `affectsData=true` tools prompt before execution in manual mode |
| Path escape | `isPathSensitive=true` and the path is outside the project root — prompts in manual mode |
| High risk | `highRisk=true` tools prompt even in **auto** mode |

To reduce prompts: switch to auto mode (high-risk still prompts), or choose "allow for this turn" in the dialog.

### Q13: A new tool is invisible to the model / calls get rejected

Check two things:

1. The class implements `Tool` and is annotated `@Component` (`ToolInitializer` registers every `Tool` bean at startup);
2. **The tool name is added to the matching group under `deepseek.tool-groups` in `application.yml`** — otherwise it is neither declared to the model nor allowed by the whitelist, with no error at all.

Tools with an `action` parameter also need the required-params / action tables in `ToolExecutor` updated; verify with `node scripts/run-selfchecks.cjs ToolMetadataConsistency`.

### Q14: Can AI edits be rolled back? Where are snapshots?

Yes. Every tool annotated `modifiesFiles=true` (`file_writer`, `word_edit`, `excel_edit`, …) creates a code snapshot before writing. Snapshots live in `snapshots/` with an index at `.snapshots_index.json`; restore per file from the snapshot page.
Quota: above 500 MB the oldest snapshots are deleted until usage drops under 300 MB.

### Q15: Can deleted files be recovered?

- Files inside the project: deleted directly (single files are covered by snapshots); project root, `.git` / `node_modules` / `target` and other protected directories are refused; very large directory deletions ask for confirmation first.
- Files outside the project: moved to the system trash by default (recoverable); if trashing fails, the deletion is **refused** — never downgraded to permanent delete.
- Disk roots, the home directory and system directories are always refused.

---

## 4. P2P collaboration

### Q16: P2P won't connect / the QR code does nothing

1. Make sure the P2P port (default 9527, `p2p.port`) is not blocked by the firewall on either side;
2. Both sides must be able to reach each other (P2P connects over IPv6 directly — same LAN, or both with IPv6, works best);
3. Alternatively paste a manual connection string: `p2p://<address>:9527?peerId=<id>&fp=<cert fingerprint>` (see `ConnectionStringUtil`);
4. Certificates live in `data/p2p/certs`; search the log for `[P2P]`.

### Q17: A remote P2P agent call is rejected / no response

- P2P connections go through connection authentication (challenge-signature + a pending-confirmation queue); the peer must confirm first;
- Revoking an authorization takes effect locally and immediately — the peer must re-authorize (record back to `active`).

---

## 5. Data, backup and versions

### Q18: Where is the data? How do I back it up / migrate?

Data paths are relative to the java process working directory (project root in dev, `<userData>/runtime` when packaged — on Windows `%APPDATA%\codecraft-desktop\runtime`):

| Content | Location |
|---|---|
| Database | `data/codecraft.mv.db` (H2 file DB) |
| Logs | `logs/` (app.log); desktop also `runtime/logs/backend-console.log` |
| Snapshots | `snapshots/` |
| P2P certs | `data/p2p/certs` |
| Runtime files | `runtime/` (e.g. the browser-bridge handshake file) |

- The "Data" page exports / imports JSON backups (single file up to 500 MB, matching the 500 MB multipart limit).
- The desktop app backs the DB up to `<userData>/backups` before upgrading; upgrades only replace program files, never the data dir.
- "Data → Reset all data" wipes business data — use with care.

### Q19: How do I check my version? Why does "Check for updates" do nothing in a browser?

- Desktop: "Settings → Version & Updates" (`/about`); browser: `http://127.0.0.1:8084/v3/#/about`; API: `GET /api/system/version`.
- The UI **deliberately shows client version (installer) and backend version (jar) separately** — if they differ you probably swapped the jar without reinstalling the client.
- Auto-update relies on the Electron main process; a plain browser has no such bridge, so the page degrades to a read-only version card telling you to download from GitHub Releases.

---

## 6. Build and packaging

### Q20: `mvn clean package` fails

Check in order:

1. `JAVA_HOME` points to a **JDK 17+** (not a JRE — packaging needs `jlink`);
2. Frontend type errors: run `cd frontend-v3 && npm run typecheck` (the Maven build runs typecheck before build);
3. Network issues downloading node (`frontend-maven-plugin` downloads node v22.14.0 into `./node/`).

Shortcut for local work:

```bash
mvn clean package -DskipTests -DskipFrontend=true   # backend only
```

Note: `-DskipFrontend=true` leaves no `/v3/` assets in the artifact (404 on access) — for local debugging only.

### Q21: Electron packaging times out on the network

```bash
set ELECTRON_MIRROR=https://npmmirror.com/mirrors/electron/   # Windows
export ELECTRON_MIRROR=https://npmmirror.com/mirrors/electron/ # macOS / Linux
```

The CI packaging step sets the same mirror. If `nsis-resources` fails to download, fetch it manually into `%LOCALAPPDATA%\electron-builder\Cache\nsis-resources\`.

### Q22: `/v3/` returns 404 or a blank page after packaging

- Was the build run with `-DskipFrontend=true` (so `v3-static` was never generated)?
- Was `base` in `frontend-v3/vite.config.ts` changed to an absolute path (it must stay `'./'` — Electron loads via `file://`)?
- If startup fails after packaging, read `backend-console.log`: a common cause is a bundled JRE with the wrong architecture (x64 vs arm64).

### Q23: The module boundary test fails in `mvn test`

Read `target/module-boundary-report.txt` and fix the reported imports (rules R1~R6; the matrix data source is the code `ModuleDependencyMatrix`).
For a quick unblock use `-Dmodule.boundary.strict=false` (report mode), but **never add entries to `ModuleBoundaryAllowlist`** (shrink-only).

---

## 7. Miscellaneous

### Q24: On macOS, closing the window then reopening gives a blank page?

This has been handled: on macOS **closing the window is not quitting** — app and backend keep running in the background (the Dock dot is expected); clicking the Dock icon reopens the window instantly. To really quit use `Cmd+Q` (or Dock → Quit), otherwise a java process may linger on port 8084. A single-instance lock also prevents double-launching the app.

### Q25: Can I change the backend port?

Yes, but not recommended:

- Packaged: override with the `SERVER_PORT` environment variable (read by the Electron main process);
- Dev: Electron reads `server.port` from `application.yml` too;
- But the Vite dev proxy defaults to `127.0.0.1:8084` (override with `CC_BACKEND=http://host:port`), and docs/scripts all assume 8084.

### Q26: How do I see the AI's reasoning process?

Expand the "thinking process" panel on a chat message in the UI; sub-agent reasoning is available in the sub-agent panel.
