> 🌐 中文版：[🇨🇳 BUILD_AND_RUN](./BUILD_AND_RUN.md)

# CodeCraft Build & Run Guide

> For **developers** and anyone who wants to build from source.
> Just want to use it? Grab an installer from [GitHub Releases](https://github.com/zb614433612/CodeCraft/releases) (Windows `.exe` / macOS `.dmg` / Linux `.AppImage`·`.deb`) — a JRE is bundled, no Java install needed.

---

## 1. Requirements

| Item | Version / Notes |
|---|---|
| JDK | 17+ (CI uses Temurin 17; packaging needs `jlink`) |
| Maven | 3.9+ (no `mvnw` wrapper in the repo) |
| Node.js | Not required manually: `mvn package` lets `frontend-maven-plugin` download `node v22.14.0` + `npm 10.9.2` into `./node/` (gitignored). Node 20+ works for standalone frontend work |
| Electron | `npm install` inside `electron/` (`node-pty` ships prebuilds) |

---

## 2. Layout cheat-sheet

| Path | Purpose |
|---|---|
| `src/main/java/com/example/agentdeepseek/` | Backend sources (13 business domains, see `AGENTS.md`) |
| `src/main/resources/application.yml` | All runtime configuration (ports, H2, tool budgets, provider pricing, …) |
| `src/main/resources/schema.sql` | DDL executed on startup (UTF-8) |
| `src/main/resources/mapper/<domain>/*.xml` | MyBatis mappers & SQL (SQL must not be in annotations) |
| `src/main/resources/prompts/` | System prompts (`code_agent_prompt.txt`, …) |
| `src/main/resources/tool/` | Desktop automation / browser script assets (`.ps1`, `snapshot.js`) |
| `src/test/java/` | JUnit 5 tests + `main()` self-checks (driven by `SelfCheckSuiteTest`) |
| `frontend-v3/` | Vue 3 frontend; `npm run build` outputs to `src/main/resources/v3-static/` |
| `electron/` | Electron shell (`main.js`, `preload.js`, `pty-manager.js`, `browser-bridge.js`) + electron-builder config |
| `scripts/` | `build.bat` / `build.sh` (one-click packaging), `sync-version.*`, `pack-v3.bat`, `run-selfchecks.cjs`, … |
| `.github/workflows/release.yml` | Three-platform release pipeline triggered by `v*` tags |
| `data/` `logs/` `snapshots/` `runtime/` | Runtime data (all gitignored) |

---

## 3. Common commands

| Goal | Command |
|---|---|
| Full build (backend + frontend) | `mvn clean package` |
| Backend only (frontend output already present) | `mvn clean package -DskipFrontend=true` |
| Fast package without tests | `mvn clean package -DskipTests` |
| Run tests (guards + self-checks) | `mvn test` (builds frontend first — add `-DskipFrontend=true`) |
| Boundary guard in report mode | `mvn test -Dmodule.boundary.strict=false` |
| Build frontend only | `cd frontend-v3 && npm install && npm run build` |
| Frontend type check | `cd frontend-v3 && npm run typecheck` |
| Frontend dev server | `cd frontend-v3 && npm run dev` |
| Single test class | `mvn test -Dtest=ModuleBoundaryTest -DskipFrontend=true` |

`pom.xml` essentials (read before touching the build):

- **The frontend is part of the Maven build**: `frontend-maven-plugin` runs at `generate-resources` — install node/npm → `npm install` → `npm run typecheck` → `npm run build`, writing directly into `src/main/resources/v3-static/`. `-DskipFrontend=true` skips all four executions. CI only runs `mvn clean package`, so the frontend must be built here or the package serves 404 on `/v3/`.
- **Resource filtering**: `@project.version@` and `@maven.build.timestamp@` in `application.yml` are filled by `spring-boot-starter-parent` resource filtering (`@…@` delimiters); running from an IDE leaves the literal, which the backend tolerates.
- **surefire**: `forkedProcessTimeoutInSeconds=900` (safety net for hung self-check subprocesses); passes `module.boundary.strict` (default `true`) to the test JVM.
- **Artifact**: `target/code-craft-<version>.jar` (currently `5.2.0` → `target/code-craft-5.2.0.jar`).

---

## 4. Running locally

### 4.1 Backend only

```bash
mvn clean package -DskipTests            # first build (includes frontend)
java -jar target/code-craft-5.2.0.jar
```

- Port `127.0.0.1:8084` (`server.address` is loopback-only; do not switch to 0.0.0.0 unless you also tighten auth).
- Open `http://127.0.0.1:8084/` → 302 to `/v3/`; REST prefix `/api`; API docs at `/swagger-ui.html`, `/api-docs`. Without a frontend build `/v3/` returns 404.
- Database: H2 file DB at `./data/codecraft.mv.db` (relative to the java process cwd); `schema.sql` runs on startup (`spring.sql.init.mode=always`, UTF-8 enforced).
- Admin account: **no default account** — the first launch walks through the onboarding guide to create the local admin (`POST /api/onboarding/bootstrap-account`). Completion state is stored in a **local install marker** (Electron `onboarding-pending` / browser `cc-onboarding-seen`), so **reinstalling shows the guide again** (account/model steps are skipped automatically when already configured); resetting all data also returns to the guide.
- Logs: `logs/app.log` (50 MB rolling, 7 days, 200 MB cap; override with `LOG_PATH`).
- `mvn spring-boot:run` also works (it triggers the frontend build too); `java -jar` is the simpler path.

### 4.2 Frontend dev with hot reload

```bash
# terminal 1: backend on 8084
java -jar target/code-craft-5.2.0.jar

# terminal 2: Vite
cd frontend-v3
npm install
npm run dev            # http://localhost:5173
```

`vite.config.ts` proxies `/api` to `http://127.0.0.1:8084`; point it elsewhere with `CC_BACKEND=http://host:8084 npm run dev`.

### 4.3 Desktop development (Electron)

```bash
cd electron
npm install
npm run dev          # DEV_MODE=true: opens DevTools, skips the splash screen
```

- Electron `spawn`s the backend: **in dev mode it picks the newest `code-craft-*.jar` under `target/`**, so run `mvn clean package -DskipTests` first.
- `electron/start.bat` / `electron/start.sh` also launch `npx electron .` after checking that a jar exists.
- Packaged startup sequence: `findJava` (bundled JRE > `JAVA_HOME` > PATH) → `java -version` preflight → spawn jar → poll 8084 until ready (up to 300 s, extended while output keeps coming) → load the page.
- Data dir: project root in dev; packaged `cwd = <userData>/runtime` (Windows `%APPDATA%\codecraft-desktop\runtime`) so upgrades never wipe user data.

### 4.4 Ports and addresses

| Address / port | Purpose |
|---|---|
| `127.0.0.1:8084` | Backend HTTP (loopback only) |
| `5173` | Vite dev server (dev only) |
| `9527` | P2P listening port (`p2p.port`, configurable) |
| `/v3/` | Frontend (`SpaConfig` maps `classpath:/v3-static/`) |
| `/api/**` | REST API (guarded by `TokenAuthenticationFilter`) |
| `/mcp` | MCP server (`codecraft.mcp.server.enabled` defaults to `false`) |

---

## 5. Tests and self-checks

```bash
mvn test -DskipFrontend=true          # fastest: JUnit 5 + guards + self-checks
```

- **JUnit 5 tests**: `*Test` classes executed by surefire.
- **main() self-checks**: many legacy self-check programs (`passed/failed` counters + `System.exit`) are discovered by `SelfCheckSuiteTest` and run in **isolated subprocesses** (180 s per class). `KNOWN_FAILING` currently holds only `CommandToolBackgroundTest` (CI Linux timing difference).
- **Run one self-check manually**:

  ```bash
  mvn -q test-compile -DskipFrontend=true
  mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt -DskipFrontend=true
  node scripts/run-selfchecks.cjs <class filter>
  ```

- **Key guards**: `architecture/ModuleBoundaryTest` (strict by default, report at `target/module-boundary-report.txt`), `SchemaIndexTest`, `ResourceAssetContractTest`, `tool/DefaultToolGroupTest`, per-domain `*MapperXmlTest`.

---

## 6. Packaging & release

### 6.1 One-click scripts

```bat
scripts\build.bat [version]      :: Windows
```
```bash
./scripts/build.sh [version]     # macOS / Linux
```

Steps: ① resolve the version (defaults to `pom.xml`) → `scripts/sync-version.*` updates `electron/package.json`, `frontend-v3/package.json` and lock files (version + jar path) → ② `mvn clean package -DskipTests` → ③ `jlink` trims `electron/jre` (skipped when present and matching the platform) → ④ (macOS) generate `icon.icns` from `icon.png` → ⑤ `cd electron && npm install` → ⑥ `npm run dist:win|dist:mac|dist:linux`.

Artifacts land in `electron/release/`:

- Windows: `CodeCraft Setup <version>.exe` (NSIS, customised via `installer.nsh`)
- macOS: `CodeCraft-<version>-<arch>.dmg` (x64 and arm64 built separately)
- Linux: `CodeCraft-<version>.AppImage` / `.deb`

### 6.2 Manual equivalent

```bash
bash scripts/sync-version.sh 5.0.1
mvn clean package -B
# trim the bundled JRE (module list lives in .github/workflows/release.yml)
jlink --add-modules java.base,java.logging,... --include-locales=zh,en \
      --strip-debug --compress 2 --no-header-files --no-man-pages \
      --output electron/jre
cd electron && npm install && npx electron-builder --win   # or --mac / --linux
```

### 6.3 CI (GitHub Actions)

- `.github/workflows/release.yml` triggers on `v*` tags (or `workflow_dispatch` with a manual version).
- Three platform jobs in parallel: `windows-latest`, `macos-26-intel` (x64) + `macos-latest` (arm64), `ubuntu-latest`; each runs `mvn clean package -B` (**no `-DskipTests`**, full regression) + `sync-version.sh` + jlink + electron-builder.
- `create-release` gathers all artifacts into a GitHub Release and extracts the `## [x.y.z]` section of `CHANGELOG.md` as release notes.

### 6.4 Packaging gotchas (learned the hard way)

- Never remove `build.npmRebuild=false` from `electron/package.json`: `node-pty` ships prebuilds, removing it forces a node-gyp rebuild and breaks the build machine.
- macOS x64 / arm64 must each run `jlink` on a matching-architecture machine (JRE arch follows the build host).
- `base: './'` in `frontend-v3/vite.config.ts` must stay relative — Electron loads via `file://` and absolute paths 404.
- Backend-only change and want to update an installed desktop app: run `scripts/relink-backend.bat` (rebuilds the jar and swaps it into the install directory's `resources\backend\codecraft.jar`, backing up the old one first).
- After a version bump, remember to update `CodeCraftMcpServer.SERVER_VERSION` manually (the script does not touch Java constants).

---

## 7. Troubleshooting

| Symptom | Where to look |
|---|---|
| Port 8084 in use / startup fails | `netstat -ano | findstr 8084`; fully quit any old CodeCraft (including tray) first |
| `/v3/` 404 or white screen after packaging | Was the build run with `-DskipFrontend=true`? Does `v3-static` exist? Was `base` made absolute? |
| Module boundary test fails | Read `target/module-boundary-report.txt` for the offending import; fix the code, never add allowlist entries |
| Self-check fails | `node scripts/run-selfchecks.cjs <Class>` for the full output |
| Desktop startup times out | Check the Electron splash/backend stdout; ensure JRE arch matches the platform and no stale java holds the port |
| Type errors block the build | Run `cd frontend-v3 && npm run typecheck` and fix them (typecheck runs before build) |

---

## 8. Runtime data

| Dir | Contents |
|---|---|
| `data/` | H2 file DB `codecraft.mv.db`, P2P certs `data/p2p/certs`, … |
| `logs/` | `app.log` (logback rolling, see `logback-spring.xml`) |
| `snapshots/` | Code snapshots created before tool edits (rollback source) |
| `runtime/` | Runtime handshake files (e.g. `browser-bridge.json`) |

Config overrides: `application.yml` lives inside the jar; standard Spring overrides work (`--server.port=…`, environment variables, external `application-local.yml`), but core items (port, static resources, frontend paths) should not be changed.
