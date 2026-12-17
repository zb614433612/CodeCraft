> 🌐 中文版：[🇨🇳 RELEASE_CHECKLIST](./RELEASE_CHECKLIST.md)

# Release Checklist

> The full pipeline from code to users. Applies to v5.1.3+.
> Build / run / test steps live in [BUILD_AND_RUN_EN.md](../BUILD_AND_RUN_EN.md); this file covers **releasing** only.

---

## 0. Two paths

| Path | How | Result |
|---|---|---|
| **Automatic (recommended)** | Push a `v*` tag, or run `workflow_dispatch` with a version | `.github/workflows/release.yml` builds three platforms and creates the GitHub Release |
| **Manual (local)** | `scripts\build.bat [version]` (Windows) / `./scripts/build.sh [version]` (macOS·Linux) | version sync → Maven → jlink → electron-builder; artifacts in `electron/release/` |

---

## 1. Pre-release checklist

- [ ] `<version>` in `pom.xml` bumped to the target version
- [ ] Run `scripts/sync-version.bat` / `bash scripts/sync-version.sh` — it updates: `electron/package.json` (`version` and the `extraResources` `code-craft-<version>.jar` path), top-level `version` in `electron/package-lock.json`, and `frontend-v3/package.json` + its lock file
- [ ] Update `CodeCraftMcpServer.SERVER_VERSION` manually (the sync script does not touch Java constants)
- [ ] `app.version` in `application.yml` still uses the `@project.version@` placeholder (**never hard-code a number**, otherwise the Version & Updates page drifts from the actual jar version)
- [ ] `CHANGELOG.md` has the section for this version (heading form `## [x.y.z]`; CI extracts it for the release notes, falling back to a CHANGELOG link if missing)
- [ ] `git status` is clean; no secrets committed (`.env` and `application-local.yml` are gitignored — do not force-add them)
- [ ] `mvn test` passes locally (the module boundary guard is strict by default and also runs in CI)

---

## 2. Build

### 2.1 One-click script (local)

```bat
scripts\build.bat [version]      :: Windows
```
```bash
./scripts/build.sh [version]     # macOS / Linux
```

Order of operations: resolve version (defaults to `pom.xml`) → sync versions → `mvn clean package -DskipTests` → trim `electron/jre` with `jlink` (skipped when present and matching the platform) → (macOS) generate `icon.icns` from `icon.png` → `cd electron && npm install` → `npm run dist:win|dist:mac|dist:linux`.

> Note: the one-click script skips tests (`-DskipTests`); CI does not.

### 2.2 Manual steps

```bash
# 1) sync versions (reads pom.xml when no argument is given)
bash scripts/sync-version.sh 5.0.1

# 2) build the backend jar (includes the frontend; output target/code-craft-5.0.1.jar)
mvn clean package -B

# 3) trim the bundled JRE (first build, platform switch, or JDK change)
#    Windows: %JAVA_HOME%\bin\jlink.exe ; macOS/Linux: $JAVA_HOME/bin/jlink
jlink --add-modules java.base,java.logging,java.sql,java.xml,java.naming,jdk.naming.dns,java.management,java.instrument,java.security.jgss,java.net.http,jdk.unsupported,java.scripting,java.compiler,java.desktop,jdk.crypto.cryptoki,jdk.security.auth,java.transaction.xa,java.rmi,java.management.rmi,jdk.localedata \
      --include-locales=zh,en \
      --strip-debug --compress 2 --no-header-files --no-man-pages \
      --output electron/jre

# 4) package Electron
cd electron
npm install
npm run dist:win        # or dist:mac / dist:linux
```

### 2.3 CI release

- Trigger: push a tag like `v*`, or run `workflow_dispatch` and provide the version (without `v`).
- Three platform jobs in parallel: `windows-latest`; `macos-26-intel` (x64) + `macos-latest` (arm64); `ubuntu-latest`.
- Each job: `scripts/sync-version.sh <version>` → `mvn clean package -B` (**all tests included**) → jlink → electron-builder → upload artifacts.
- `create-release` gathers everything into a GitHub Release (non-draft) and uses the extracted `CHANGELOG.md` section as release notes.
- On failure, test reports and the electron-builder log are uploaded as artifacts.

---

## 3. Artifacts and platform notes

### 3.1 Artifact names

| Platform | Artifact |
|---|---|
| Windows | `CodeCraft Setup <version>.exe` (NSIS) |
| macOS | `CodeCraft-<version>-x64.dmg` / `CodeCraft-<version>-arm64.dmg` |
| Linux | `CodeCraft-<version>.AppImage` / `.deb` |

`electron/update-utils.js` matches update assets by file name: Windows picks the `.exe` containing `Setup` (architecture suffix preferred), macOS the `.dmg` (preferring `-x64` / `-arm64`), Linux `.AppImage` / `.deb` — so **do not rename artifacts**.

### 3.2 Platform notes

- macOS x64 and arm64 must each `jlink` and package **on a matching-architecture machine** (the JRE arch follows the build host; mixing them breaks startup).
- Before packaging for another platform, delete the old `electron/jre` and re-trim (`build.sh` detects a binary-format mismatch and re-trims automatically).
- **Never remove** `build.npmRebuild=false` from `electron/package.json`: `node-pty` ships prebuilds; removing it triggers a node-gyp rebuild and fails the build.
- `base` in `frontend-v3/vite.config.ts` must stay `'./'` (Electron loads via `file://`; absolute paths 404 everywhere).
- Windows packaging needs `electron/icon.ico` (multi-size ico).

---

## 4. Post-release verification

- [ ] The GitHub Release page is accessible and all assets are downloadable (exe / two dmgs / AppImage / deb)
- [ ] After installing and launching: both **client version** and **backend version** in desktop "Settings → Version & Updates" (`/about`) show this release
- [ ] `GET /api/system/version` (after login) returns a `version` matching `pom.xml`, and `buildTime` is not the `@maven.build.timestamp@` literal
- [ ] Desktop "Check for updates" finds the new release (notes + installer)
- [ ] Opening `/about` in a browser shows only the read-only version card + manual-download hint, with no console errors
- [ ] `/v3/` loads, login works, and one chat message returns a normal AI reply
- [ ] Version badges in `README.md` / `README_EN.md` updated (they are hand-written)

---

## 5. Hard requirements for auto-update

The client (`electron/update-manager.js`) reads `https://api.github.com/repos/<repo>/releases/latest`, therefore:

- The release must be a **normal release** (drafts / prereleases are not returned by `/releases/latest`);
- Artifacts must be attached to **that release's assets** (repo files alone do not work);
- Asset names must match `electron/update-utils.js` (see 3.1);
- Tag form: `vX.Y.Z`;
- Users on old versions must manually upgrade once to a build that includes auto-update (v2.0.3+).

> When re-releasing the same version, CI removes the legacy-named macOS dmg asset so users cannot download a stale package.

---

## 6. Versioning (SemVer)

`major.minor.patch`:

| Change type | Version bump | Example |
|---|---|---|
| Bug fix | patch +1 | 1.0.5 → 1.0.6 |
| New feature (backward compatible) | minor +1 | 1.0.5 → 1.1.0 |
| Breaking change | major +1 | 1.0.5 → 2.0.0 |

---

## 7. Common packaging issues

| Symptom | Fix |
|---|---|
| `jlink` reports module not found | `JAVA_HOME` must point to a JDK (not a JRE), version ≥ 17 |
| Electron download times out | Set the mirror: `set ELECTRON_MIRROR=https://npmmirror.com/mirrors/electron/` |
| `nsis-resources` download fails | Download manually into `%LOCALAPPDATA%\electron-builder\Cache\nsis-resources\` |
| macOS packaging reports no permission | Enable developer mode: System Settings → Privacy & Security → Developer Options |
| Windows installer lacks an icon | Make sure `electron/icon.ico` exists (256×256 multi-size ico) |
