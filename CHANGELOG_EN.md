> 🌐 中文版：[🇨🇳 CHANGELOG](./CHANGELOG.md)
# Changelog

This document records all important version changes of the CodeCraft project.

---

## [5.5.5] - 2026-12-31

> **Chat page embedding + slimmer default system prompt + collapsible long user messages: a new `render_page` tool lets the AI embed its own HTML page inside a reply (sandboxed iframe, auto height, reverse calls into the host); `code_agent_prompt.txt` drops five sections that duplicated tool descriptions plus the internal cost memo (335 -> 167 lines); user messages longer than 10 lines collapse by default**

### ✨ New: `render_page` — page embedding in chat

- **A tool, not a prompt convention**: new `render_page` tool (title / html / optional caption), page size capped at 256KB. The page source is written to the local file-asset directory (`data/file-assets/`, `text/html`, source tag `render_page`), registered as a file asset and linked to the conversation; the tool returns a page id and the model writes `![Title](cc-page:<id>)` where the page should appear. All instructions live in the tool description, so **any agent that enables the tool can use it** without relying on the system prompt.
- **Frontend sandbox rendering**: the Markdown image rule recognises the `cc-page:` scheme and renders a placeholder; enabled only for chat content (`renderMarkdown` / `renderMarkdownLight` take `{ pages: true }`, other call sites stay off). The host mounts an srcdoc sandboxed iframe with `sandbox="allow-scripts allow-forms allow-modals allow-popups"` and deliberately **no allow-same-origin**; messages are validated via `event.source === iframe.contentWindow`.
- **Auto height + lazy mount**: an injected script reports content height through a ResizeObserver (clamped 80~420px, internal scroll beyond), with a 2s ready timeout; an IntersectionObserver mounts pages 240px before they enter the viewport, and nothing mounts while streaming (content has to settle first, otherwise the 80ms re-render loop would rebuild the iframe over and over).
- **Toolbar and theme sync**: a top bar offers view source / reload / enlarge; a MutationObserver watches the theme attributes and broadcasts changes to mounted pages, so pages using `--cc-bg / --cc-text / --cc-accent` follow light and dark themes.
- **Reverse calls into the host**: pages can call `window.cc.copy / fillInput / openUrl / send`; the host copies text, fills the composer and focuses it, opens only http(s) URLs, and asks for confirmation before sending a message.
- **Fallback for unreferenced pages**: if the model forgets the reference line, page ids are collected from the tool card and the leftovers render in a fallback area at the end of the message.
- **Asset lifecycle**: deleting a turn collects `cc-page:` ids from that turn with a narrow query, clears the asset references, and cleans up assets whose reference count drops to zero after the transaction commits; deleting a conversation reuses the existing path.
- **Desktop hardening**: the preload script now bails out on non-main frames, so pages inside iframes cannot reach the desktop API.

### 🧹 Slimmer default system prompt (335 -> 167 lines)

- **Five duplicated sections removed**: long-running commands (12 rules), file operations (file_explorer / file_writer / Office), web tools, multi-agent collaboration and agent invocation, browser automation (12 rules) — each was a copy of the matching tool description. Two copies only invite drift, and rules for a tool the agent does not even have were still being sent.
- **The internal cost memo removed**: it held real money figures (cost per loop, savings per truncation) meant for whoever edits this tool layer; per an existing constraint such notes belong in AGENTS.md or code comments, not in the system prompt.
- **What stays**: identity, execution modes, the five-stage workflow, the stuck-escalation guide, general rules, the tool selection table, lesson conventions, MCP notes, and the output/writing rules; the line "announce irreversible actions first" moved into general rules so it is not lost with the browser section.

### 🗂 Style: collapsible long user messages

- **Collapsed beyond 10 lines**: pasted logs or stack traces used to fill the screen; a user bubble now shows the first 10 lines with an expand-all (N lines) / collapse button underneath, and renders no extra UI when the text fits.
- **Line count is measured, not guessed**: `scrollHeight / computed line-height` (1px tolerance), so long single paragraphs wrapped by the browser collapse too; a ResizeObserver re-measures when the window size or sidebar state changes (coalesced to one per frame).
- **Height is not hard-coded**: the collapsed height uses `calc(var(--fs-chat) * var(--lh-chat) * 10)` so font settings cannot show half a line more or less; the last 24px fade out to hint there is more.

### 🧪 Tests

- Backend: new `RenderPageToolTest` (8 cases: parameter checks, size cap, title truncation and escaping, asset registration and linking), `FileAssetServiceImplPageAssetTest` (3: local byte storage, reference clearing, out-of-range rejection), `ConversationMessagePageRefXmlTest` (1: H2 + XMLMapperBuilder for the narrow query), plus one more case in `FileAssetMapperXmlTest` (delete references by asset and conversation) — 4 test classes, 15 cases green.
- Frontend: typecheck clean, production build ok; `render_page` registered in the default tool group and the `ToolMetadataConsistency` check passes.

### 🔢 Version sync

- 5.5.4 -> 5.5.5: 6 code files / 9 occurrences + 36 documentation files / 46 occurrences (script asserts before writing; among the 26 domain docs, `ops` and `ops_EN` carry 2 each); documentation dates stay 2026-12-31 (same-day release); known false-positive sites excluded (third-party versions in pom, dependency entries in lockfiles, `605.1.15` inside Safari UA strings, historical CHANGELOG entries); residual scan for 5.5.4 = 0.

### ⚠️ Upgrade notes

- No database change, no new configuration; **restart the app** — the default tool group gains `render_page`, which an old process does not know yet.
- Pages are written to the local file-asset directory (visible in file management); deleting a conversation or the related turn cleans them up when references drop to zero.
- Pages run in a sandboxed iframe without access to the desktop API; network access and requests are allowed, but data shown inside a page still deserves a trust check.
- In-place install is enough; settings and history are untouched.

---

## [5.5.4] - 2026-12-31

> **Clearer guidance for the image tool multi-image mode: the `n` count wired up in 5.5.3 only produces variants of the same prompt, but the description never stated that boundary, so it could be read as one call producing different images. This release adds an explicit usage note to the tool description and the parameter schema; behaviour and defaults are unchanged**

### 📝 Docs: how to ask for several images

- **Problem**: after 5.5.3 wired up multi-image mode, the description only said `n (output count 1~6, default 1)` without stating the boundary of that count. When a user asked for one orange cat and one blue cat, the model issued two separate calls — which looked like the feature did not work, while in fact two different subjects can only be requested separately. What was missing was the rule in the description.
- **What changed**: the tool description gains a "how to ask for several images" paragraph — for variants of the same prompt pass `n` (2~6) in one call instead of looping; for different images each needs its own call, because `n` repeats one prompt and never swaps the subject. The `n` parameter description carries the same rule.
- **Logic deliberately untouched**: request passthrough, multi-image parsing, per-image saving and the frontend pager were already verified in 5.5.3; this release only edits wording, with no behaviour or default change.

### 🔢 Version sync

- 5.5.3 -> 5.5.4: 6 code files / 9 occurrences + 36 documentation files / 46 occurrences (script asserts before writing; among the 26 domain docs, `ops` and `ops_EN` carry 2 each); documentation dates stay 2026-12-31 (same-day release); known false-positive sites excluded (third-party versions in pom, dependency entries in lockfiles, `605.1.15` inside Safari UA strings, historical CHANGELOG entries); residual scan for 5.5.3 = 0.

### ⚠️ Upgrade notes

- No database change, no new configuration; **restart the app** — the tool description is registered with the tool table at startup, so an old process keeps the old wording.
- Behaviour identical to 5.5.3: variants of one prompt via `n` in a single call; different images each one call and billed separately.
- In-place install is enough; settings and history are untouched.

---

## [5.5.3] - 2026-12-31

> **Multi-image image generation and spec alignment: the image tool now follows the official Bailian Qwen-Image generation and editing API reference (size range and default resolution corrected), exposes the `n` count and the `enable_thinking` switch, and the frontend image card gains pager-style browsing; single-image behaviour is unchanged**

### ✨ New: multiple images per call (n 1~6)

- **Aligned with the official spec**: after checking the Bailian Qwen-Image generation and editing API reference (2026-12-30) we found the tool description was wrong (claimed default about 2048x2048 while the docs say omitted means the model picks a resolution from the prompt), and two parameters were missing: `n` (output count 1~6) and `enable_thinking` (whether to think while rewriting the prompt). Both are wired up now and the wording is corrected; `prompt_extend_mode` is deliberately left out — this tool is called by the AI itself and the prompt has already been polished once, so another rewriting tier adds little.
- **Every image is saved**: previously only the first image of the response was kept, so `n>1` silently dropped the rest. Now each image is downloaded, written to disk (file name carries its index) and registered as a file asset; one failure does not affect the others (reasons listed), and only a total failure reports a download error.
- **Backward-compatible result shape**: the result moved from a single URL to a URL list across all three layers, while keeping a convenience accessor for the first image — callers that only read the first image need no change.
- **Local pre-validation**: `size` is rejected locally unless it falls inside the official range (pixel area 512x512 ~ 2048x2048, aspect ratio 1:8 ~ 8:1), saving a paid request bound to return 400; the area check bounds each side first so huge numbers cannot overflow and slip through.
- **Timeout aligned with the docs**: image request timeout 240s -> 600s (the docs recommend at least 600s for multi-image output; the old value would often time out halfway for n=6 while Credits are still charged).

### 🖼 Frontend: pager-style multi-image card

- **Still one card**: when there are several images a `‹ 1 / 3 ›` pager appears under the picture; switching pages loads only the current image lazily, a new result resets to the first image, and single-image cards are untouched.
- **Parsing stays compatible**: the first image keeps the line-leading key: value form (the card parser reads the first 16 lines), while image 2..n are collected from the `[n] 文件 / 绝对路径 / 资产ID` blocks under the extra-images section.
- **No dead end when the current image is missing**: the pager no longer lives inside the image-available branch — if image 1 was cleaned up or fails to load, both the notice and the pager stay, so one can page to the other images (a real bug caught by self-review).

### 🧪 Tests

- Backend: 3 new cases for the image tool (multi-image saving and numbering, out-of-range `n`, out-of-range size and overflow), plus assertions in the client and facade adapter tests; 24 cases across the three test classes all green, `ModuleBoundaryTest` 0 unexempted violations.
- Frontend: 7 new assertions in the tool-render regression (first image asset, 3-image list, images 2/3 parsing, single image produces no list) — 50 passed / 0 failed; typecheck 0 errors, production build succeeded.

### 🔢 Version sync

- 5.5.2 -> 5.5.3: 6 code files / 9 occurrences + 36 documentation files / 44 occurrences (script asserts before writing; among the 26 domain docs, `ops` carries 2 each); documentation dates synced to 2026-12-31. Known false-positive sites were excluded (third-party versions in pom, dependency entries in lockfiles, `605.1.15` inside Safari UA strings, historical CHANGELOG entries).

### ⚠️ Upgrade notes

- No database change, no new configuration; **restart the app** — the tool parameter table is registered at startup, so an old process still exposes the old parameters.
- Existing single-image records are unaffected; multi-image (n>1) Credits grow with the number of images.
- In-place install is enough; settings and history are untouched.

---

## [5.5.2] - 2026-12-30

> **Context-cache breakage special: make `auto` model re-routing observable, plus three "memory and persistence out of sync" fixes. Investigation started from a 13:35 turn whose cache hit dropped to zero — which proved image messages do not break Qwen's implicit cache, while the real cause is model-level cache isolation after the auto router switches tiers. Two genuine breakage sources found along the way are fixed here as well.**

### 🔍 Context cache observability (new)

- **Actual response model is now persisted**: on Bailian Token Plan the `auto` model lets the platform pick a tier (economy / balanced / performance) by task complexity, and the official docs state that "cache data is isolated per model and never shared" — the request that switches tiers re-prefills the whole prefix as a miss (measured: 540k tokens, 33s to first byte). Previously the log only printed the requested `model=auto`, so "cache pool switched" and "context was rewritten" looked identical and could only be guessed at. Added `llm_token_usage.response_model`; the cost line appends `实际模型=` only when the response differs from the request, plus `图片token=` when images are involved — otherwise nothing extra is logged.
- **Image tokens counted separately**: parses `prompt_tokens_details.image_tokens` and, like the model name, inherits it across frames (the usage frame does not guarantee either field). This separates "the miss is just the new image tokens" from "the miss is a full re-prefill after a pool switch" — a 42 KB JPEG turned out to cost only ~1400 tokens, i.e. images were never the expensive part, re-routing was.
- **Routing visible in the chat UI**: each assistant message's usage line now appends `路由 qwen3.8-flash → …` on demand (more than three collapses to `+N`), with a tooltip explaining per-model cache isolation. The trigger is "response ≠ request" rather than "is the model named auto": it avoids copying the auto list into the cost domain (cross-domain support-class references are forbidden) and naturally covers any "requested A, served B" case. With a pinned model the backend leaves it empty and nothing renders. Remote IPs stay in logs only, never in the UI.
- **Deliberately avoided `GROUP_CONCAT` in per-turn aggregation**: the function name and separator differ across H2 / MySQL / PostgreSQL while this table must run on all three. Instead one extra detail query is made and assembled per turn in the service layer — zero cross-dialect syntax risk.

### 🔧 Fix: interruption notice persisted but never added to memory

- **Root cause**: the "tool arguments incomplete" ⚠️ notice was saved through the ordinary assistant persistence (which does participate in context rebuilding) but was never written back to the in-flight message list — the sequence actually sent this turn did not contain it, while the next turn rebuilt from the database did, pushing the following continuation user message one slot later and misaligning everything from that point. The breakage archive proved it: index 419 changed from user (135 chars) to assistant (32 chars), with the first 419 entries byte-identical.
- **Approach**: routed through the single "add + persist" entry point, ordered before the continuation instruction, with a new de-duplication guard placed **before the per-iteration request copy is created** — following the 12-08 lesson where a flag set too late left the outermost recursion layer without it and persisted two copies per interruption. The existing interruption guard was deliberately not reused: it covers cancelled/aborted partials and has measured justification that should not be altered by a different path.
- **Criterion clarified**: whether "persisted but not in memory" is harmful depends on whether the turn still issues requests after that point. The empty-round notice is also persisted-only, but it lands at the end of an already finished sequence — pure append, naturally consistent — so it is **left unchanged**; the previous wording of the rule would have flagged it as a violation, and that nuance is now written into the comments.

### 🔧 Fix: image injection and warning sync used different anchors

- **Root cause**: both image-block injection and warning text scanned backwards for "the last user message". The tool loop appends system-continuation and screenshot-injection user messages after the real user message, so the backwards scan usually hit those instead — they persist as plain text and never get blocks restored, leaving memory with an image and the database without one, breaking the prefix from that entry onward and making the same image hop between two positions.
- **Approach**: both now locate this turn's user message by its persisted body; on mismatch injection is abandoned with a warning. Anchor reliability was verified point by point: the adapter's message preparation only touches the `latest_reminder` role and never rewrites user bodies, and the trailing-newline trimming during context rebuild applies only to TOOL messages.
- **Abandoned injection is no longer silent**: a visible notice is appended ("this turn's image did not reach the model — resend it or describe it in text") and persisted through the same sync channel. Previously the user assumed the image had been sent while the model only ever saw text.

### 🔧 Fix: image warnings were never persisted in array form (pre-existing breakage)

- **Root cause**: for image-carrying messages the content is already an array at rebuild time, yet the 12-01 "warnings must be synced to the database" fix only covered the String branch — a block appended to the array lived only in memory while the database kept plain text, so the next rebuild could not read it back. In practice that fix never took effect on the main path.
- **Approach**: warnings are now merged into the first text block instead of appending a new one, and a new "extract persistable plain text" helper lets the sync write the full text back from an array (image blocks were never meant to be stored; they are restored from references). Memory and rebuilt state now match byte for byte.
- **Also fixed a content cross-write**: the sync previously read the body from "the last user message" while writing by the passed-in message id; when those were different rows it wrote message A's text into row B — harder to diagnose than a cache miss. It is now anchor-scoped and refuses to write on mismatch.

### 📄 Context dump diagnosability

- The tools line in the dump went from "count=28 (schema not persisted)" to "count + ordered tool-name list + definition hash", and it is annotated directly when the tool set changes between iterations ("this miss stems from a tool-set change, not a rewritten message"). Tool definitions participate in prefix-cache computation as part of the system message, so adding, removing or even reordering a tool invalidates the whole prefix. That is an accepted design trade-off (media tools come and go per Provider, MCP servers connect and disconnect at will) and the behaviour is unchanged — but it must be distinguishable at a glance from bug-induced breakage. The signature is now serialised once per request.

### 🗄 Database changes

- `llm_token_usage` gains `response_model VARCHAR(100)`: added to both the create statement and the migration (H2 `IF NOT EXISTS` plus a MySQL fallback statement). Historical rows stay NULL → the UI simply shows no routing info, other statistics unaffected. **Restart required to run the migration.**

### 🧪 Tests

- New `TokenUsageParserRouteModelTest` (3 cases: usage frame carrying model and image_tokens, cross-frame inheritance, and staying empty rather than failing when neither frame has a model). New `FileVisionServiceAnchorTest` (8 cases: anchor hit, mismatch gives up, idempotency, warnings follow the same anchor, warnings report failure on mismatch, array form merges into the first text block, plain-text extraction, and a closed-loop assertion that the warning survives a DB round-trip).
- `LlmTokenUsageMapperXmlTest` gained the new column in its inline DDL and asserts it is writable and readable, that the degraded insert intentionally omits it, and that routing details are filtered by both turn id and non-null model.
- 20 targeted tests green; `ModuleBoundaryTest` reports 0 unexempted violations; frontend typecheck clean and build passes; the 12-17 image-block copy regression (2 cases) still holds.

### 🔢 Version bump

- 5.5.1 → 5.5.2: 6 code files / 9 occurrences + 36 documentation files / 46 occurrences (script asserts before writing; among the 26 domain docs, `ops` carries 2 each); documentation dates synced to 2026-12-30. Known false-positive sites were excluded (third-party versions in pom, dependency entries in lockfiles, `605.1.15` inside Safari UA strings, historical CHANGELOG entries).

### ⚠️ Upgrade notes

- Download and install 5.5.2, then **restart the app** (there is a database migration; an in-place install is enough — settings and history are untouched).
- No new configuration items. The routing segment in the chat usage line only appears when an auto-routing tier actually switches; with a pinned model the display is identical to before.
- The tools line format in context dumps changed; existing dump files are unaffected (only the last 3 turns are kept anyway).

---

## [5.5.1] - 2026-12-29

> **Fixes for the 5.5.0 media generation and chat display: complete the default tool group, remove the duplicated /api/v1 in Bailian media endpoints, show images/videos with their original aspect ratio, open generated images in a zoomable lightbox, and drop the redundant launching text on the splash screen**

### 🛠 Fixes

- **Image/video tools invisible to the model**: the agent edit page builds the "all tools" view from the 28 tools in `/api/tools` (so they look checked) and saves an empty list; at runtime an empty list falls back to the static default tool group in `application.yml`, which only listed 26 tools and missed `image_generate` / `video_generate` → the model never received their declarations. Fix: append both tools to the end of the default tool group (existing order and prefix-cache behaviour preserved), aligning it with the 28 public tools; non-Bailian Providers still get them removed at request time.
- **Bailian media API returned 404**: `resolveApiV1Base` already outputs `https://host/api/v1`, while the image/video/task path constants each carried `/api/v1` again, producing `/api/v1/api/v1/...`. Fix: make the path constants relative to `/api/v1` (`/services/...` and `/tasks/`), centralize endpoint assembly in helper methods, and add assertions over five baseUrl shapes (`compatible-mode/v1`, trailing slash, `/api/v1`, `/v1`, bare host) so `/api/v1` appears exactly once.
- **Stretched images/videos in chat**: the tool card `.cc-tr` is a column flex container whose default `align-items: stretch` stretches media to the container width; combined with `max-height` this clamps the height and breaks the aspect ratio. Fix: use `align-self: flex-start` + `width/height: auto` for both images and videos, keeping only `max-width` / `max-height` limits with `object-fit: contain` so they scale proportionally.
- **Extra splash-screen text**: hide the old static "启动中…" line during normal startup (only the progress bar and stage message remain); it is shown as "启动失败" only on failure (it was not added by the auto-restart feature).

### ✨ Added

- **Click a generated image to view the original**: images in tool result cards now open the global image lightbox (`ImageLightbox`), supporting zoom-in/zoom-out buttons, mouse-wheel zoom, drag to pan, double-click or `1:1` reset, ESC to close and download original; the cursor shows a zoom-in hint.

### 🧪 Tests

- Added/adjusted regressions: `DefaultToolGroupTest` locks both media tools into the default tool group; `BailianMediaClientTest` locks the three media endpoints to contain `/api/v1` exactly once for each baseUrl shape; `BailianMediaSupportTest` and `MediaGenerateToolsTest` pass; frontend typecheck and build passed during local verification and the release was verified by the user locally.
- Fixed the intermittent Linux failure in the `ProxyResolverTest` cache case: when the fake server is blocked in accept, closing the listening fd may leave the port connectable briefly; the test now uses a definitely-unbound free port to verify re-detection after invalidate (3 consecutive local runs passed).

### 🔢 Version sync

- 5.5.0 → 5.5.1: code side 6 files / 9 places + docs side 36 files / 46 places (header dates stay **2026-12-29**); false positives avoided (pom only the project version on line 13, lockfiles only the first 15 lines, Safari UA and third-party dependency versions untouched); residual check: 5.5.0 only remains in historical CHANGELOG entries.
- Also restored the missing top separator line above the 5.5.0 CHANGELOG entry.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- Download and install the 5.5.1 package and restart the app (backend config/media endpoints, frontend styling and interactions, and the Electron splash screen are all updated).
- In-place install is fine; settings / onboarding state / data are unaffected; no new configuration keys.
- Agents whose tool list is "all tools (empty)" do not need to be re-saved; after installing 5.5.1, new sessions on a Bailian Provider will see the image/video generation tools. If an agent uses fine-grained authorization with an explicit list that omits them, tick them on the agent edit page and save.
- Media generation is only available when the current Provider is Alibaba Bailian (including Token Plan and the Qianwen AI platform mirror) and is billed in Credits.

---

## [5.5.0] - 2026-12-29

> **Bailian image/video generation plus automatic vision-capability detection with fallback, Bailian auto smart-routing support, and automatic desktop backend crash restart: two Bailian-only generation tools (fixed best image/video models, Credits labelling, chat image pass-through, in-body progress card and streaming video player); unsupported-image errors now strip images and retry once and feed the detected result back into the capability panel; auto model strips unsupported parameters automatically; also fixes the cramped status bar layout**

### 🎨 Image / video generation (Bailian extension APIs)

- New image generation tool (fixed qwen-image-3.0-pro: text-to-image plus image-to-image editing) and video generation tool (fixed happywan: text/image/video/audio reference, edit/extend, audio output); model selection is intentionally not exposed.
- Optional parameters: image size, negative prompt, prompt extend, watermark, seed; video resolution (480P/720P/1080P/4K), aspect ratio (16:9/9:16/1:1/4:3/3:4/21:9/adaptive), duration (-1 or 2–45 s), audio on/off, reference task type (auto/reference/edit/extend), max wait seconds; async tasks can be queried later by task ID.
- Image input is always converted to a Base64 data URI: images uploaded in chat are read from the local copy via the file_asset_id in the context [图片引用] marker (with an automatic fallback when exactly one image was sent this turn); URL/local paths are also accepted. Verified that both image editing and video first-frame accept data URIs directly — no image host required.
- Available only when the current Provider is Alibaba Bailian, with two gates: the request-preparation phase removes the tools from the tool list (schema invisible to the model and excluded from the authorization whitelist), the tool-set refresh path filters them too, and each tool checks again at execution start; detection relies only on official hosts (aliyuncs.com and the qianwenaiapi.com mirror) plus a valid API key, not on template names.
- Credits billing is labelled separately in the tool description, result text, frontend card and tool registry (Credits per call, not token-based).
- Async video flow: poll the task after submit; async parameter-validation failures bubble up the upstream message; timeouts return the task ID; result URLs expire in 24 hours so files are downloaded immediately into the workspace .codecraft/generated-media/.
- Generation progress: the tool execution context gains a progress callback; image (drawing/saving) and video (submitting/queued/generating every 10 s/downloading) emit ephemeral conversation events; a new in-body media card shows a skeleton, stage text and elapsed seconds, then swaps in place to the real resource card when done.
- Video streaming playback: a ticket endpoint (authenticated, absolute paths only, mp4/webm only, 2-hour TTL) and a stream endpoint (Range support: 200/206/416, random access + 64 KB buffer, no full-file load); the frontend video card uses a native player with seeking.
- Deleted-resource display: images try the file-asset preview first and fall back to the absolute path in the tool output; if both fail the card shows "图片资源不可用（文件不存在或已被删除）"; missing videos or player errors show "视频资源不可用"; aborted/unauthorized tasks show cancelled/no-result notices instead of an empty card.
- Domain boundary: the tool domain never touches the llm domain directly — it goes through the asset-domain facade to the llm-domain facade (no new module-boundary exemptions).

### 👁 Automatic vision-capability detection and fallback

- Removed the pre-send hard block; new vision fallback support recognises upstream "images not supported" errors (message list, 400/415/422 status codes, fallback regexes and negative guards so size/format errors are not misclassified), strips image blocks (image_url / Anthropic image / Ollama images) and retries once.
- Both the no-tool chat path and the tool loop wire in the fallback retry; context compaction requests also strip images and retry once.
- Detection results are cached by Provider|model: the capability API shows the warning "已自动探测到默认模型不支持图像理解，发图会自动按纯文本发送" first; the frontend refreshes capabilities after each turn and the hint now reads "发图时会自动探测，不支持则按纯文本发送".
- The Bailian auto model is added to the vision allowlist (verified image understanding on Token Plan).

### 🤖 Bailian auto smart-routing support

- The auto model rejects temperature / top_p / stop / presence_penalty / thinking_budget (400 when sent), so they are stripped both at request build time and in the pre-send fallback; tools / tool_choice / enable_thinking / reasoning_effort are kept (verified working, not removed by mistake).
- The frontend model picker disables the thinking-mode dropdown for the auto model and shows "自动 · 由平台自动选择".

### 🖥 Electron: automatic backend crash restart

- When the backend process exits unexpectedly after becoming ready (not an intentional stop, not app quit, not dev mode): rebuild the splash window (progress and message reset to "本地服务意外退出，正在自动重启…"), destroy the main window and restart the backend; the browser bridge and pet window are kept during recovery, and a crash during recovery is queued rather than lost.
- Closing the window, Cmd+Q and stopping the backend before an in-place update never trigger a restart; an externally reused backend has no exit event and is not auto-recovered.

### 🎨 Style fix

- The run status bar no longer squeezes status text, rate, supplement button or round diff into vertical columns when narrow: status text is single-line ellipsis (full text in title), right-side badges and buttons are non-shrinking and nowrap.

### 🧪 Tests

- 8 new test classes: Bailian auto parameter stripping, auto vision allowlist, vision fallback support (message list/status codes/regexes/negative guards/dual index cache), Bailian media detection and endpoint derivation, media client request body and parsing, media generation tools (success/pending/failure/param validation/progress reporting), media facade adaptation, media stream Range and tickets; plus expanded login-whitelist boundary assertions.
- Related regressions: module-boundary guard 0 violations, chat main flow, tool definition injection, tool detail tests pass; frontend typecheck and build pass.

### 🔢 Version sync

- 5.3.0 → 5.5.0: code side 6 files / 9 places + docs side 36 files / 46 places (header dates → 2026-12-29); false positives avoided (pom only the project version on line 13, lockfiles only the first 15 lines, Safari UA and third-party dependency versions untouched); residual check: 5.3.0 only remains in historical CHANGELOG entries.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- Download and install the 5.5.0 package and restart the app (backend gains new endpoints, tools and events; frontend assets are rebuilt).
- In-place install is fine; settings / onboarding state / data are unaffected; no new configuration keys.
- The image/video generation tools appear only when the current Provider is Alibaba Bailian (including Token Plan and the Qianwen AI platform mirror) and are billed in Credits; auto mode runs them directly, manual mode asks for approval before generating.
- No manual parameter cleanup is needed for the Bailian auto model (the client strips them); if an image is sent to a non-vision model, images are stripped and retried once and the capability panel notes it.
- Generated files are saved under the workspace .codecraft/generated-media/; if deleted, the historical message card shows a resource-unavailable notice.

---

## [5.3.0] - 2026-12-28

> **A big desktop-automation overhaul plus the task-checklist reminder: window rectangles unified to the DWM visible-area frame (kills the 7–8 px systematic offset), capture baseline tightened to 5 minutes, machine-computed element-list coordinates skip the crosshair pre-check, window-enumeration failure now refuses instead of passing through; also fixes the long-lived PowerShell session swallowing DPI awareness on a second Add-Type, background posting being off under high DPI, and the chat table's permanent right-side fade**

### 🧭 Desktop location: three-step locate route + element-list coordinates skip the pre-check

- **Model-visible locate route**: the desktop tool description gains a 【定位路线】 section with a forced order — ① semantic actions (no coordinates) → ② element-list coordinates (machine-computed, more accurate than eyeballing) → ③ grid fallback; 【标准流程】 points at it and the old main path sentence is gone. Description length 1809 → 2209 (+22.1%); the length budget constant was raised from +20% to +25% (assertions kept, the reason recorded in the constant).
- **New coordinate-coverage rule**: a normalized coordinate counts as covered when it falls inside an element's centre neighbourhood (±2 normalized units ≈ ±0.2%) or anywhere inside a ≤50 px small element — covered coordinates skip the crosshair pre-check. Invariant: **the exemption evidence must never be older than the coordinate baseline** (snapshot timestamp ≥ baseline timestamp); stale snapshots from an earlier capture are never accepted; out-of-range / invalid / empty input falls back to the original pre-check.
- **Pre-check gate**: `pendingVerifyPoints` now takes ctx directly instead of a separate hasBaseline flag (so it can never disagree with the baseline); covered coordinates are skipped, no-baseline still returns early; the gate and the authorization exemption share one snapshot accessor (both places must judge from the same data, otherwise authorization and execution diverge).
- **Timing invariant**: one capture takes one timestamp, and ctx's timestamp is taken **before** the element snapshot is written → snapshot ≥ ctx always holds, so only the current capture's list is honoured; refreshing the baseline for a pre-check image **reuses the original capturedAtEpochMs** (stamping `now` would invalidate every other coordinate of the same list → one pre-check round per click).
- **TTL aligned**: capture baseline 30 min → **5 min** (same value as the "5 minutes" in the model-visible text); element snapshot stays at 30 min (the baseline expires first, so old snapshots can never be accepted); crosshair verification stays at 3 min.

### 📐 Window rectangles unified to the DWM visible area (dwm / rect)

- **Root cause**: `win-list` used GetWindowRect while UIA element rects use the DWM visible area — 7–8 px difference per side, worse under high DPI, so the window baseline and the element coordinates lived in different spaces.
- `win-list.ps1` now uses DWMWA_EXTENDED_FRAME_BOUNDS (attr 9, skipped for minimized windows), falls back to GetWindowRect, and reports `frame=dwm|rect` to mark which one was used.
- `win-capture.ps1` paints the full window then crops to the visible area (`$enableCrop` is a plain script constant: not a param, not read from the environment), runs the black-frame check **again after cropping**, and reports `frame` plus `diag` (diagnostics only, never part of any decision).
- `DesktopWindow` / `CaptureContext` gain a `frame` field + `frameKind()` (blank/unknown = rect) + compatibility constructors with the old arities; both the enumerator and the per-window capture parse it.
- **Baseline check**: tolerance 8 px → **1 px** (DWM rounding jitters by ±1 px; the old value hid frame-boundary differences); a frame mismatch is MOVED even when the numbers happen to be identical (and the self-contradictory numeric comparison line is omitted); the DPI-change wording is kept intact and not swallowed by the frame branch.
- **Enumeration failure no longer passes through**: new UNAVAILABLE status with a 【窗口基准校验失败】 message (reason → why it refuses → three exits: re-enumerate / re-capture / use full-screen), error summary flattened to one line and truncated to 120 chars; refusing does not consume the baseline.
- `ScreenCaptureTool` requires the per-window image and the window list to use the same frame (otherwise it falls back to the screen-rect capture and says why).

### 🖥 Monitor geometry from a new source (no more AWT)

- Added `win-display.ps1` (EnumDisplayMonitors + GetMonitorInfo, DPI aware, completely silent on stdout) and `DesktopDisplayCatalog` (60 s cache; launching PowerShell costs ~300–500 ms, so a capture's multiple call sites run the script once).
- Three-level fallback: script unavailable → Toolkit primary screen (whole block wrapped in try/catch so headless environments don't blow up) → 1920×1080; the virtual-screen union is never null.
- `ScreenCaptureTool` / `DesktopControlTool` no longer query GraphicsEnvironment for screen rectangles or monitor counts.

### 🩹 Script robustness in a long-lived PowerShell session

- **Root cause**: uia-worker is a long-lived PowerShell session and re-runs the scripts; a second Add-Type for an already-loaded type throws and the outer catch swallowed it — `win-list` then also skipped `SetProcessDpiAwareness(2)`, so from the second call on the process silently stayed DPI-unaware (logical pixels, no longer the screenshot space).
- Fix: `uia-act` / `uia-dump` / `win-focus` / `win-list` / `win-post` / `win-capture` now all check whether the type already exists before calling Add-Type.
- `win-post.ps1` gained DPI awareness and scales posted coordinates for DPI UNAWARE receivers (only when the window is unaware and dpi > 96; at 100% scaling it is an exact identity); the JSON output gains a `scale` field (purely additive).

### 🗒 Task-checklist reminder (advisory, never blocks)

- New `TaskProgressGuard`: every 3 advancing tool calls reminder to create a checklist (K) when none exists, every 6 calls a reminder to tick items (M) when an unfinished checklist exists; a successful progress update resets M; an all-completed checklist resets K = M = 0 and clears the residual list; 10 minutes of silence resets counters; idempotent per tool_call_id (LRU 256); per-session state expires after 30 minutes with a 60 s throttled lazy sweep (no new timers, no new threads).
- The reminder is appended **after** the tool-result size budget trimming (so it survives when a long result is trimmed); the executor records the session's authorization result to decide whether the K branch applies; a missing dependency is skipped silently (optional enhancement, never affects execution).
- `TaskManagerTool`'s description ends with the opening rule (product-final wording, character-for-character); `application.yml` gains `codecraft.task-progress.guard.*` (k-threshold / m-threshold / idle-reset-minutes / push-tools, all with defaults).

### 🛠 Fixes

- **Permanent right-side fade on chat / document-preview tables**: the mask-image on the table was always active, so when a table was wider than the container the rightmost 8% of the text faded out letter by letter → the mask is removed, horizontal scrolling stays, and the scrollbar is thin with a stronger border colour to signal "there is more". Both the chat body and the document preview share this style.
- **NPE when the task-context registry is absent**: the desktop control's "has active task context" and "is cancelled" helpers did not null-check (a constructor call or a test without that dependency crashed the whole execution) → they now return false, treating a missing registry as no active context and no cancellation signal.

### 🧪 Tests

- 4 new test classes: monitor geometry, coordinate coverage, capture-context timing, task-checklist reminder.
- Extended: locate route and description length budget, capture-baseline TTL assertion, window tolerance 1 px / frame mismatch / verification unavailable / compatibility constructors, pre-check pass and block, authorization exemption, refusal on enumeration failure, no NPE with a null registry, script pure-ASCII plus win-display / win-post / DWM contracts.

### 🔢 Version sync

- 5.2.9 → 5.3.0: code side, 7 files / 10 places + docs side, 36 files / 46 places (header dates stay **2026-12-28**); excluded coincidental matches (`pom.xml` only line 13, lockfiles only the first 15 lines, the Safari UA and third-party dependency versions untouched); leftover check: 5.2.9 remains only in historical CHANGELOG entries.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.3.0 installer** and restart the app (desktop tool backend + PowerShell scripts + model-visible descriptions all changed).
- Overwrite install is fine; settings / onboarding state / data are untouched.
- Behaviour changes: capture baseline validity 30 min → **5 min** (re-capture after that); window rectangle tolerance 8 px → **1 px**; when window enumeration fails, window-scoped coordinate actions are refused with a 【窗口基准校验失败】 message instead of passing through.
- Config: new `codecraft.task-progress.guard` (defaults k-threshold=3 / m-threshold=6 / idle-reset-minutes=10 and 8 tools in push-tools); works without configuring anything. To disable the reminder, raise the thresholds or set push-tools to an empty list.
- The checklist reminder appends one line to the tail of tool results (once per 3 / 6 advancing calls) and never affects tool execution.

---

## [5.2.9] - 2026-12-28

> **Context compaction rewritten as a single call that reuses the main conversation's request prefix — from 11 serial batches (measured: batch 5/11 at 339 s) to one call that hits the prompt cache; also fixes the guard compaction of the no-tools path not taking effect in the same turn, and aligns the two cards on the appearance page**

### ⚡ Context compaction: one call, reusing the main conversation's request prefix

- **Why the old one was slow**: 150k-char batches, each carrying the cumulative summary, strictly one after another (measured: batch 5/11 at 339 s). Every batch was a standalone single-user prompt unrelated to the main conversation prefix → zero cache hits; and 11 batches each wrote 3,000 chars → ten-plus minutes in total.
- **The new one**: send the main conversation's own request body (same model, same system, same tools, same messages) as-is and only append one compaction instruction at the very end of the message sequence. The common prefix is the entire main prompt → near-full prompt-cache hits; output drops from 11 summaries to 1; time drops to tens of seconds.
- **Prefix consistency**: the outbound body is built in the same order as the main send path — strip `_` internal fields → `OutboundMessageNormalizer.reorder` → `ToolCallSequenceSanitizer` → `ensureReasoningContent`; the only addition is the trailing instruction. When the tail is user/assistant (without tool_calls) and the protocol is not strict-alternation (Anthropic), a new user message is appended (original prefix untouched, 100% hit); otherwise (tail is tool / assistant with tool_calls / Anthropic) the instruction is appended to the last message's content (message count and roles unchanged, loss limited to the last message).
- **Compaction input is trimmed to before the compaction boundary** (before the protectRounds-th real user turn from the tail): the protected turns and the fresh user message (never sent to the API yet) never enter the compaction input — fewer uncached input tokens, summary range aligned with the watermark, and the double-user case is gone.
- **Failure policy**: retry the same request 3 times (1 + 3 attempts, backoff 1.5 s / 3 s / 6 s); auth/balance errors fail fast; the final reason is shown in the context panel. No batch fallback (splitting would destroy the cached prefix).
- **Config**: removed `compaction.batch-size` and `compaction.model` (compaction must use the main model to hit the cache); added `compaction.summary-max-tokens: 8000` (prompt guidance + request `max_tokens` hard limit) and `compaction.timeout-seconds: 180`.
- **Cleanup**: removed resume-progress (`pendingProgress` + scheduled cleanup), `splitBatches`, halving retries, oversized-summary merging and the old single-batch prompt; `CompactionRuntimeStatus.batch/totalBatches` is always 0 (the UI already only shows batches when total > 0).
- **Manual compaction** reuses the latest main-request snapshot (LRU 64) for the same prefix; without a snapshot it reports the reason instead of rebuilding the context.

### 🛠 Fixes

- **No-tools (pure chat) path: guard compaction did not take effect in the same turn**: that branch built its outbound body (requestBody / preparedBody) before subscribing, while the guard compaction (guardPrelude) runs on subscribe and mutates the original `apiRequest` message list; `stripInternalMessageFields` had already swapped in a copied list → the compaction result never reached the body, so that turn still sent the pre-compaction context. Fix: wrap "build body + send" in `Flux.defer` (after guardPrelude), matching the tools branch; the prefix fingerprint check that lived on `guardPrelude.doOnComplete` moved into the defer as well (still after compaction); the request-start timestamp is more accurate too.

### ✨ Appearance page layout

- Theme card spans two rows (`grid-row: 1 / span 2` + `align-self: stretch`) and the window card is pinned to the right column (`grid-column: 2`): left column theme, right column font + window stacked and aligned — no more lonely window card on the lower-left with empty space on the right; the narrow single-column breakpoint resets grid-row / grid-column to auto.

### 🔢 Version sync

- 5.2.8 → 5.2.9: code side, 7 files / 10 places (including the new clientInfo version in `ops/acp/client/AcpClientHandshake`) + docs side, 36 files / 46 places (header dates → **2026-12-28**); leftover check: 5.2.8 remains only in historical CHANGELOG entries.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.9 installer** and restart the app (backend compaction + frontend styling both changed).
- Overwrite install is fine; settings / onboarding state / data are untouched.
- Config changes: added `compaction.summary-max-tokens` (default 8000) and `compaction.timeout-seconds` (default 180) — both have defaults; removed `compaction.batch-size` / `compaction.model`.
- Compaction is now one large request with 3 retries; on tightly rate-limited plans you may see 压缩失败（请求限流/超时）with the reason shown in the context panel after 3 retries.

---

## [5.2.8] - 2026-12-21

> **Four fixes + a simpler watch mode: screenshots no longer push the pet below other windows, watch only keeps start (pick a target) / stop, the approval card closes as soon as the watch approves it, and chat bubble / input transitions are smoother**
> On a real DingTalk screenshot (Ctrl+Shift+A) the overlay clears the topmost flag of every other window and keeps suppressing it; watch is now started/stopped only from the pet context menu, with no watch card shown on the pet; the chat ask_user card also dismisses after a watch auto-approval.

### 🛠 Fixes

- **Pet covered by windows after a DingTalk screenshot (Ctrl+Shift+A)**: the screenshot overlay clears `WS_EX_TOPMOST` of other topmost windows first and keeps suppressing it for the whole capture — any `setAlwaysOnTop(true)` is immediately pushed back; the old 4 s watchdog also only looked every 4 s (and called blindly), so it could stay covered for up to 4 s after the overlay closed. Fix: `reassertTopmost` checks `isAlwaysOnTop()` first (Electron 33 reads the real OS `WS_EX_TOPMOST`) and only sets when actually lost; watchdog 4 s → 1 s; new `browser-window-focus` hook re-asserts immediately on regaining focus.
- **Chat approval card stays after the watch auto-approves**: answering only cleared the backend pending queue; the chat card was only cleared by the user clicking a button or by the end of the turn. Fix: after the answer settles, broadcast a new SSE event `ask_user_answered` (with the uuid); the chat page clears the matching card by `pendingUuidMap` (uuid mismatch ignored, so a new round card is not hit).
- **Undismissable watch-expired notice**: that notice was the expired state of the watch card, now removed together with the card.
- **Clicking the pet did nothing while watching** (found in the pre-release review): after deleting the card, `onWinUp` still kept the card-on-screen early return (`cardVisible` is still true while watching) → part taps / double-click-to-open-input were all dead while watching. The guard is removed; also fixed a small race between the input fade-out and reopening (`inputGen` token).

### ✨ Simpler watch interaction

- The pet window no longer shows a watch card (`PetWatchCard.vue` deleted): no watch state, grace, expiry or report info at all (this also fixes the undismissable watch-expired notice).
- Watch keeps only two actions, both in the context menu:
  - 开始值守 (start) → the menu content becomes a target list of running conversations → pick one and it starts → short bubble 开始值守了;
  - 结束值守 (stop, enabled while watching) → short bubble 值守已结束;
  - a spoken watch intent starts watching every running conversation directly (no confirm card any more);
  - a successful auto-approval → a short bubble 已自动批准：<tool> for 4 s (failures are silent).
- `/pet` page: section ⑤ loses the input/send/clear/try buttons and keeps only the switches + model source/model select + the last 20 chat records (read-only); section ⑥ loses scope/duration/start/stop/pause/resume/report and the status badge, keeping only the watch records table.

### 🎨 Chat transition polish

- Bubble layer: a new bubble remounts and replays the entry animation (no more abrupt text swap); on expiry it fades out for 140 ms before removal.
- Input box: fades in on open, fades out for 120 ms before unmount.

### 🔢 Version sync

- 5.2.7 → 5.2.8: code side, 7 files / 10 places + docs side, 36 files / 46 places (`pom.xml` line 13 only; lockfiles first 15 lines only; version header dates stay **2026-12-21**); leftover check: 5.2.7 remains only in historical CHANGELOG entries.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.8 installer** and restart the app (main process + backend + frontend all changed).
- Overwrite install is fine; settings / onboarding state / data are untouched.
- Watch start/stop moved to the pet context menu; the `/pet` page only shows records.

---

## [5.2.7] - 2026-12-21

> **Four fixes: the avatar missing after a reinstall (the onboarding login never fetched the profile), mp4 dynamic background self-healing on stalls, keeping the pet on top, and the watch-mode entry / state snapshot**
> The avatar only comes from the profile endpoint, which the reinstall onboarding login path forgot to call; the background video's failed play() was silently swallowed and stalls went unnoticed; the pet's topmost flag can be dropped by window operations. All three are defensive fills — the normal paths behave the same.

### 🛠 Fixes

- **Avatar not shown after a reinstall (while the profile panel still shows the original)**: the avatar only exists in `GET /api/user/profile` (`/user/login` does not return it). On reinstall the installer rewrites the onboarding marker, so onboarding runs again; its admin login (A1s) and the auto-login after account creation (A1) only did login + store write and **forgot the profile fetch the normal login page does** → the sidebar / chat bubble avatar was empty and fell back to the first character of the nickname, while the profile panel requests `/user/profile` itself and still showed the avatar. Fix: `useOnboardingSession.login()` and `useOnboardingBootstrap.submitAccount()` now `await ensureIdentity(true)` after a successful login (same path as the login page); `App.vue` adds one more safety net on mount — if there is an identity but no avatar, `refreshProfile()` once.
- **mp4 dynamic background gets stuck (needs a restart)**: the old code only paused/played on `visibilitychange`, and a rejected `play()` (minimize/restore races produce an AbortError) was swallowed so it never played again; additionally, an mp4 decode/fetch hiccup freezes the picture while the element still thinks it is playing (`currentTime` stops advancing) and nothing recovers it. New `composables/useBackgroundVideo.ts` (wired into `AppShell`): pause when hidden / resume when visible, retry 300 ms after a rejected `play()`, and a 2 s sweep (visible but paused → resume; two ticks without progress → reload the source, at most once every 8 s).
- **The pet can be covered by any window**: on Windows the topmost flag (WS_EX_TOPMOST) can be wiped by window operations (show/hide, overlay enter/exit, walk positioning, …), after which any normal window covers the pet; the old code only set topmost at window creation and on settings changes. Fix: `electron/pet-manager.js` gains `reassertTopmost()` — re-asserts topmost after every show (visibility restore / fullscreen exit / renderer ready) plus a low-frequency 4 s watchdog; it does nothing when the always-on-top setting is off.
- **Watch mode unusable / the 结束值守 menu item is always grey**: watch state lives in the main process and `pet:watchState` is only pushed on changes — a freshly opened pet window (or /pet page) has no snapshot, so the menu's 结束值守 and the panel badge always treat it as not watching; meanwhile the /pet page's scope list (running conversations) was fetched once in onMounted and never refreshed, so if nothing was running at page open the 开始值守 button stayed disabled forever; and the context menu had no way to start a watch (only typing the right phrase in the input box did). Fixes: ① `usePetWatch.bind()` fetches an initial snapshot via the existing read-only watchReport IPC; ② the /pet panel refreshes scopes every 5 s and prunes ended selections; ③ a new 开始值守 item in the context menu (disabled while watching) reusing the same confirm-card flow; ④ a failed scope fetch no longer reports as no running tasks.

### 🔢 Version sync

- 5.2.6 → 5.2.7: code side, 7 files / 10 places + docs side, 36 files / 46 places (`pom.xml` line 13 only; lockfiles first 15 lines only; version header dates stay **2026-12-21**); leftover check: 5.2.6 remains only in historical CHANGELOG entries.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.7 installer** and restart the app (the main-process changes ship inside the installer).
- Overwrite install is fine; settings / onboarding state / data are untouched.
- If the avatar still shows the nickname initial after installing, restart the app once (the `App.vue` safety net fetches the profile automatically).
- An mp4 dynamic background that stalls will now recover within a few seconds — no more restarts needed.

---

## [5.2.6] - 2026-12-21

> **The real culprit behind the pet freezing for good after one click: Vue ref proxies are never `===` to the raw object, so the one-shot action recycle check had never worked**
> The recycle check added in 5.2.4/5.2.5 was written as `activeTap.value === picked` — but Vue's ref wraps objects in a reactive proxy (Proxy) when assigned, so comparing with the raw object passed in is always false. The timer did fire on time (proven by instrumentation: SET 1210 → FIRE), but the comparison failed → activeTap never resets → the heartbeat always considers itself blocked → idle auto-move / walking / proactive lines all stop.

### 🛠 Fixes

- **The one-shot action recycle check never matched (pet freezes for good after one click / one reply)**: both `usePetStage.startOneShotTap` and `usePetWindow.playTap` wrote `if (activeTap.value === picked / tap) activeTap.value = null`. Vue's `ref` wraps assigned objects in a reactive proxy, so `activeTap.value` reads back a Proxy which is never `===` to the raw object — the timer fired but the `if` never ran, leaving `activeTap` non-null forever and `behavior.getBlocked()` always true. **The code now captures the stored value right after assignment (`const mine = activeTap.value`) and compares against `mine`.**
- This explains all three observed actions: ① clicking the pet → stuck (this bug); ② saying something (the talk action `playTalkAction` shares the same start path, proactive lines too) → stuck the same way; ③ opening the `/pet` page is harmless by itself — the pet was already stuck by then.

### 🔬 How it was found (measured data)

- Real app on 5.2.5: no `[pet] chat` line in the log for 30 minutes after install (proactive lines blocked); pixel diff on a static background: 18 s with 0 change; clicking plays the tap video (visibility / video pipeline are fine — it is blocked) but idle never returns in the following 15 s.
- Isolated harness (real window options + fake IPC): simulating a click leaves the `<video>` src stuck on `tapXX.webm` (activeTap not cleared) and idle never returns for 22 s — reproduced reliably.
- Instrumenting `setTimeout / clearTimeout`: `SET ms=1210` is followed by `FIRE ms=1210` (the timer is fine) → the failure is inside the comparison in the callback.

### ✅ Verified after the fix

- Harness rerun: right after the click the src returns to the idle video, and idle auto-moves resume at A8 / A14 / A20 (about every 6 s)
- `vue-tsc` 0 error; `vite build` succeeded (v3-static rebuilt, bundle hash `pet-H1MP4pnS.js` → `pet-CSXfUVvc.js`)

### 🔢 Version sync

- 5.2.5 → 5.2.6: code side, 7 files / 10 places (`pom.xml` **line 13 only** — the Apache POI `poi-ooxml` dependency version happens to be 5.2.5 as well; excluded by line targeting and left untouched; `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `electron/package.json` (version plus `code-craft-5.2.6.jar`), `electron/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 46 places (`README` / `README_EN` badges 2 each, `BUILD_AND_RUN` 4 each, `docs/ARCHITECTURE` / `FAQ` / `RELEASE_CHECKLIST` 1 each, 26 files under `docs/domains` 1 each with an extra `SERVER_VERSION` example in `ops`), version header dates stay **2026-12-21**; leftover check: 5.2.5 remains only in historical CHANGELOG entries, the POI dependency version, the historical note in the `usePetStage` comment and `.factorypath` (not in git).

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.6 installer** (the desktop app runs the bundled jar / asar) and restart the app afterwards.
- No settings changes needed; the pet settings file is unaffected.
- After installing, click the pet once and watch: it should start moving on its own again within 6~7 s, and walk a short distance every 60~120 s.

---

## [5.2.5] - 2026-12-21

> **The real root causes of the desktop pet auto actions stopping for good a while after launch (reduced-motion latch / walk edge busy-loop / drag state not reset)**
> v5.2.4's one-shot action timer only fixed the "plays once and never recycled" class; this release closes the other three ways the 1 s heartbeat could be killed for good, plus a walk watchdog.

### 🛠 Fixes

- **The reduced-motion preference was latched forever**: the 1 s heartbeat in `usePetBehavior` read `if (reduced || isReduced()) { reduced = true; return }` — once a single tick saw the system `prefers-reduced-motion` as true, `reduced` stayed true forever and every following tick returned right there: the idle auto-move (S-10), walking (S-9) and proactive lines **all died permanently**. The picture component reads that preference **dynamically**, so a manual click animation still played — hence "works right after launch, then never moves by itself again". It is now evaluated **per tick**, no latch.
- **Walking into a screen edge spins in place for 20 s (hit at the default position every time)**: the default anchor sits against the right screen edge (here x=1692, width 228, screen 1920); `walkTick`'s edge branch only flipped the direction and **did not clamp the position back into the walkable range** → the next tick hit the same edge again → every 16 ms it pushed `turn` again and `walk.remaining` never decreased, until the 20 s `WALK_MAX_MS` timeout; during those 20 s the renderer's `walking=true` blocked the idle auto-move and proactive lines (and wasted 1250 walkState IPC messages). The edge branch now **clamps the position before turning** and takes one step in the new direction right away; a zero-width range finishes the walk immediately.
- **`toIdle()` did not reset the drag state**: if the pet was hidden / avatar switched / scale changed mid-drag (all of which go through `toIdle()`), `pointerup` might never arrive → `dragging` stayed true forever → `isBusy()` in the heartbeat always true → auto actions blocked. `toIdle()` now also clears `dragging` and the drag heartbeat timer.

### 🚨 Hardening

- Walk watchdog: if `walking` is still true 25 s after it started without a terminal state from the main process (which always arrives within 20 s), it self-clears so a lost event can never block the pet forever.

### 🔢 Version sync

- 5.2.4 → 5.2.5: code side, 7 files / 10 places (`pom.xml`, `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `electron/package.json` (version plus `code-craft-5.2.5.jar`), `electron/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 46 places (`README` / `README_EN` badges 2 each, `BUILD_AND_RUN` 4 each, `docs/ARCHITECTURE` / `FAQ` / `RELEASE_CHECKLIST` 1 each, 26 files under `docs/domains` 1 each with an extra `SERVER_VERSION` example in `ops`), version header dates stay **2026-12-21**; leftover check: the old numbers remain only in historical CHANGELOG entries and 4 legacy static assets (unrelated strings).

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.5 installer** (the desktop app runs the bundled jar / asar) and restart the app afterwards.
- No setting changes needed; the pet settings file is unaffected.
- After installing, watch for 1~3 minutes: the pet should move every 6~7 s while idle and walk a short distance every 60~120 s.

---

## [5.2.4] - 2026-12-21

> **Two desktop pet fixes: a selectable chat model (multiple providers no longer limited to the first one) + auto actions getting stuck and stopping (one-shot actions were never recycled)**
> Everything since v5.2.3 comes from the working tree (no intermediate commits).

### 🛠 Fixes

- **Pet chat could only use the first provider, and stopped working entirely when that one was out of credit / unavailable**: the `/pet` page "跟我说话" section gains two dropdowns — **model source / model** (reads the enabled providers and their model lists, defaults to "自动（第一个可用）"; switching the source clears the model to avoid a cross-provider mismatch; when the list cannot be loaded it only shows a hint and never blocks chat). The choice is stored in the pet local settings `petLlmProvider` / `petLlmModel` (empty = auto) and the main process sends `provider` / `model` in the `POST /api/pet/chat` request body. The backend quick-ask resolution order is now: **use the requested provider only if it is currently enabled (present in the config cache)**, otherwise fall back to the first available provider — and **the model falls back with it** (sending provider A's model name to provider B's gateway returns 400); an empty model uses that provider's default model.
- **Pet auto actions got stuck and then stopped working**: body-part clicks (`playPartAction`) and talk animations (`playTalkAction`) start a one-shot tap segment (`loop=false`), but **nothing ever cleared `activeTap` back to null after it finished** — `frameState` stayed pinned to the tap segment and `behavior.getBlocked()` / `stageBusy` stayed true, so the idle tick (S-10), the 60~120 s walk (S-9) and proactive lines were all blocked (the pet never moved again after one click or one reply; only dragging / switching avatar / hiding restored it). Both paths now go through `startOneShotTap`: **recycled on a timer equal to the segment's real duration (`durationMs`), only clearing the action that is still current** (so a later action is never wrongly cleared); entering a walk also clears the old timer.
- **The legacy tap path's recycle timer could clear a later action**: `usePetWindow.playTap()`'s 1200 ms timer used to clear the action state unconditionally, cutting off a body-part action started 300 ms later by about 0.3 s — it now only clears its own entry.

### 🔢 Version sync

- 5.2.3 → 5.2.4: code side, 7 files / 10 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.2.4.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 46 places (`README` / `README_EN` badges 2 each, `BUILD_AND_RUN` 4 each, `docs/ARCHITECTURE` / `FAQ` / `RELEASE_CHECKLIST` 1 each, 26 files under `docs/domains` 1 each with an extra `SERVER_VERSION` example in `ops`), version header dates stay **2026-12-21**; the leftover check confirms old version numbers remain only in historical CHANGELOG entries.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.4 installer** (the desktop app runs the jar bundled inside the installer) and restart the app afterwards.
- The pet settings file gains `petLlmProvider` / `petLlmModel` automatically (default empty = auto: first available provider); no manual action needed and existing settings are preserved.
- If the pet cannot talk, pick a provider / model with available balance in the `/pet` page "跟我说话" section and retry.

---

## [5.2.3] - 2026-12-21

> **Desktop pet interaction and chat follow-up fixes (REQ-20261220-003): delayed body-part ruling / watch intents in the chat box / readable failure reasons**
> Everything since v5.2.2 comes from the working tree (no intermediate commits).

### 🛠 Fixes

- **Double-clicking to open the input box still showed a body-part line and animation**: body-part clicks now use a two-stage "delayed ruling" — stage A decides synchronously (hit the part + double-click check) and parks the click; **only after 300 ms without a second click does stage B run (play the part animation + show that part's line)**; a second click (double click) cancels the parked item and opens the input box (no line, no animation). Parked items are cleared at six moments (double-click hit / entering drag / menu open / input box open / pet hidden / component unmount); **while the watch card is on screen, clicking the pet returns early** (no bubble, no animation, no interaction report, no input box).
- **The `/pet` chat box and the pet input box ignored "watch" intents**: typing "结束值守" or "汇报一下" was sent to the model as normal chat. `intentOf` now recognises `watchStop` / `report` and handles them **directly without calling the LLM**: replies "现在没在值守" when not watching; stopping watch goes through the single stop path; reports are assembled with the same template as the pet bubble (shared `pet-report`); in the pet window, when the watch instance is not attached yet, a single read-only query is used as a fallback.
- **Pet chat failures showed only a preset line with no reason**: new `utils/pet-report.ts` maps a failure reason to one readable sentence (≤40 chars, no technical words) appended conditionally after the preset line (`IN_FLIGHT` / `COOLDOWN` / `EMPTY` / `TEXT_TOO_LONG` / `NO_API` append nothing — unchanged behaviour); failure / report rows in the `/pet` chat box now render as local rows that survive refreshes.
- **Insufficient balance (402) was treated as an upstream error**: the backend quick-ask path now inspects the exception chain (up to 8 levels, with a Set to guard cycles) for 402 / insufficient balance and normalises it to `INSUFFICIENT_BALANCE` (before the timeout check); the pet chat endpoint's failure-code whitelist lets that code through — so the frontend can show "账户余额不足，去『模型配置』充一下值".
- Probes (read-only, acceptance only): the pet window gains bubble log / tap playback log / input-box open counter (`__petDebug.bubbleLog / tapLog / inputOpenCount`), without changing any business path.

### 🔢 Version sync

- 5.2.2 → 5.2.3: code side, 7 files / 10 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.2.3.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 42 lines (46 version tokens), with every version header date updated to **2026-12-21**; the leftover check confirms old version numbers remain only in historical CHANGELOG entries and dependency/legal texts.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.3 installer** (the desktop app runs the jar bundled inside the installer) and restart the app afterwards.

---

## [5.2.2] - 2026-12-20

> **Sign-in state handling for the pet's approval watch (REQ-20261220-002): token sync, self-clear on 401 and failure hints**
> Everything since v5.2.1 comes from the working tree (no intermediate commits).

### 🛠 Fixes

- **The pet's "approval watch" failed or failed silently after the token expired / account switched**: full-chain sign-in state sync for the pet was added —
  - **the main window is the authoritative pusher** (`App.vue`): on startup, successful login / account switch, logout / 401 revocation (`onAuthCleared` pushes empty immediately) and when the window becomes visible / focused, it idempotently pushes the current token to the pet main process;
  - `http-client` gains `readStoredTokenFresh()` (same rules as `getStoredToken`: `codecraft.token` → legacy `user` key fallback → revoked flag, bypassing the module memory cache; when localStorage is unavailable it falls back to the existing rules) plus an `onAuthCleared` subscription (fired **after** the revoked flag is written);
  - **the pet window only backfills** (`PetWindowApp`): it now uses `readStoredTokenFresh()` (no more raw localStorage reads); it pushes only when non-empty and never pushes/clears on empty (empty is pushed by the main window as the authority); it also backfills on `visibilitychange` / `focus`;
  - **uniform AUTH interception for `pet` IPC** (`getPetApi()` in `utils/pet.ts`): when any pet API returns `code === 'AUTH'` (the main process got a real 401/403) the renderer clears the token itself and pushes empty (without navigating to the login page or interrupting the main window); the wrapper copies keys onto a plain object (no Proxy — contextBridge objects are frozen and a `get` trap would violate Proxy invariants), and a WeakMap cache keeps object identity stable;
  - **main process `pet-api.js`**: with no token it **sends no HTTP at all** and returns `{ ok:false, code:'NO_TOKEN' }`; `setAuthToken` logs a single `[pet] auth hasToken=<true|false>` line only when the boolean changes (never the token value / length).
- **Watch panel operations failed without any hint**: ending / pausing / resuming / fetching the report on the `/pet` watch panel now show a readable error; rejecting from the pet window now raises a hint bubble instead of being dropped silently.

### 🔢 Version sync

- 5.2.1 → 5.2.2: code side, 7 files / 10 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.2.2.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 42 lines (46 version tokens), with every version header date staying at **2026-12-20**; the leftover check confirms old version numbers remain only in historical CHANGELOG entries and dependency/legal texts.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.2 installer** (the desktop app runs the jar bundled inside the installer) and restart the app afterwards.

---

## [5.2.1] - 2026-12-20

> **Desktop pet v2 follow-up fixes (REQ-20261220-001): wrapped long bubbles / two always-grey context-menu items / proactive hourly quota and interaction activity reports**
> Everything since v5.2.0 comes from the working tree (no intermediate commits).

### 🛠 Fixes

- **Long bubbles were clipped / did not fit on one line**: added a wrapped-bubble branch — when a single line does not fit in 148 px (measured with a canvas via `bubbleNeedsWrap`) the bubble switches to `.pw-bubble--wrap` (content-sized width 120–220, height no longer locked to 32 px, up to 4 lines); `part-line / reply / proactive` anchor to the bottom with a top-edge clamp, the watch report bubble keeps its previous anchoring; bubble geometry (position and hit rect) now uses measured `offsetWidth/offsetHeight`, and the first-time hint bubble and the bubble layer are split into two independent sources so neither clears the other's measured box.
- **Context-menu items “跟我说话…” and “结束值守” were always greyed out**: the parent never passed `llmEnabled` / `watching` to the menu (Vue defaults missing Boolean props to false) and the disable checks were too loose; values are now passed explicitly and checked strictly with `=== true`; both items also got their dispatch actions (close the menu first, then run: `talk` → open the input box, `watchStop` → the single watch-stop path).
- **Proactive lines “at most 6 per hour” had degraded to “at most 6 per day”**: the hour key was missing the hour (only the date); it is now `YYYYMMDDHH`; the limit is exposed by the main process (`proactiveMaxPerHour`) and the `/pet` page disables “试说一句” with a “这一小时说够啦” hint once the quota is used up.
- **The pet's proactive stage polled settings once per second idling**: when the toggles are off it now also backs off for 60 s instead of calling the state API every second.
- **Interaction activity reporting completed**: body-part clicks, bubbles entering the queue, input box opening, menu opening and item selection, drag end and successful `/pet` chat sends all report interaction activity (PS-3/PS-4), which the watch and proactive pacing rely on.

### 🧮 Geometry and migration

- Minimum window width is now `max(scale, 228)` (= wrapped bubble max width 220 + 8), top bubble reserve 56 → 100 (4 lines ×18 + 16 px padding = 88, plus 8 px bottom gap = 96 ≤ 100), window height = `scale + 100`;
- When `pet-settings.json` is read, a position saved under the old geometry is migrated once according to `version` (`1 → 2`: x − Δw/2, y − Δh → the pet keeps the same on-screen coordinates, then clamped back into the workArea; idempotent); the default anchor becomes two steps — anchor by pet centre, then clamp into the workArea;
- `npm run check:pet` ⑩ gains same-source assertions: `PET_BUBBLE_MAX_W` matches between main process and frontend, `BUBBLE_RESERVE=100`, `WIN_MIN_W = PET_BUBBLE_MAX_W + 8` (a formula, not a second hard-coded value).

### 📄 Docs

- `docs/ARCHITECTURE.md` / `docs/ARCHITECTURE_EN.md`: pet window geometry and position-migration notes updated to the new values.

### 🔢 Version sync

- 5.2.0 → 5.2.1: code side, 7 files / 10 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.2.1.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 42 lines (46 version tokens), with every version header date staying at **2026-12-20**; the leftover check confirms old version numbers remain only in historical CHANGELOG entries and lock dependencies.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- The pet settings file gains a geometry version field (migrated automatically from 1 to 2, no position jump), nothing to do by hand;
- **Re-download and install the 5.2.1 installer** (the desktop app runs the jar bundled inside the installer) and restart the app afterwards.

---

## [5.2.0] - 2026-12-20

> **Desktop pet v2 (REQ-20261219-001): real frame animation + five body parts + LLM talk + approval watch**
> Everything since v5.1.8 comes from the working tree (no intermediate commits).

### 🐾 New: Desktop pet v2 (`/pet` v2, REQ-20261219-001)

- **Real frame animation (S-9)**: the 5 avatars switch to **VP9-alpha transparent webm** frame animation (13 segments per set: `idle` / `walk` / `drag` + `tap01..tap10`; **65 segments** in total, ≤13 MB); **blinking / arm swing / foot tap all live inside the `idle` frames** (no more CSS transforms faking it); every 60–120 s it walks a short trip (60 px/s, bounces off screen edges without teleporting, returns exactly to its origin without touching the saved position).
- **Idle rhythm (S-10)**: still (`idle` first frame, paused) → 4–6 s later play one `idle` segment → back to still; a walk counts as one move; `/pet` cards still loop.
- **Five body parts**: head / face / body / hand / foot each react with their own move and line (2 candidate taps per part); double-click the pet or use the context menu to type directly on it.
- **Talk with your own model**: new `POST /api/pet/chat` (uses the configured provider — no new key, no tools, 8 s hard timeout). Missing provider / timeout / errors all **silently fall back to preset lines**; cost goes into token usage stats (`conversation_id` stays empty, so task-side stats are untouched); also **proactive short lines** (every 5–10 min while idle, can be turned off, quota-limited) and talking-triggered motion.
- **Approval watch**: tell the pet “我离开一下，有「会话名」任务在跑，需要授权请帮我确认一下” (or start it on `/pet`) → pending approvals of in-scope sessions get auto-approved; **bubble first, submit later** (3 s grace window with a “reject this one” button), **every auto-approval is audited** (`userData/pet-watch-audit.json`, visible on `/pet`); only answers `askType=permission` approvals of in-scope, own sessions (**external ACP approval cards are never answered**); hiding / fullscreen yielding stops it immediately; a 5-minute timeout still counts as not approved.
- **Electron new modules**: `pet-api.js` (single HTTP egress), `pet-watch.js` (watch engine), `pet-talk.js`; `preload.js` gains 23 channels (44 in total); `pet-manager.js` / `package.json` updated.
- **Backend**: chat domain gains `PetController` (`/api/pet/*`), `PetChatService`, `PetApprovalQueryService`; llm domain gains `LlmQuickAskService` (quick ask); `PendingQuestionStore` gains pending-approval listing; `ToolLoopManager` hook; `TokenUsageParser` adds quick-ask usage parsing; `SubAgentApproval*` adapted.
- **Frontend**: new `PetAvatarMedia` / `PetChatPanel` / `PetWatchPanel` / `PetPendingTable`, `usePetStage` / `usePetBehavior` / `usePetPart` / `usePetTalk` / `usePetWatch`, etc.; `pet-avatar.css` / `pet-window.css` / `app.css` updated; `check:pet` static checks grow to 14 items.
- **Assets**: 65 webm segments (≤13 MB) bundled; **4 avatar sets change source** (CrossPet → `linyucion/dsh-pet-ai-sisters`, MIT); **credits and licenses become per-set**: 大肥鱼 CC BY-NC-SA 4.0 (**non-commercial**), GPT / Claude / 豆包 / Gemini MIT (full LICENSE text + Co-Creator section shipped).

### 🛠 Fixes

- **Walking backwards / facing the wrong way** (BUG2-09): sources face different directions (大肥鱼 faces left) → mirror with `scaleX(-1)` by direction; the return leg and edge bounce flip too.
- **Speech bubble starts on the chest then jumps to the head** (BUG2-21): `activeTap` read as a reactive proxy, so the `tapOwner` WeakMap lookup always missed → bbox fell back to 0 → wrong bubble position; now unwraps `__v_raw` before lookup and never returns a 0 bboxBase.
- **Avatar size differs between idle / tap / walk** (BUG2-22): the source assets themselves differ (worst: `dafeiyu/walk` is 63% of idle) → 18 segments fixed (in-canvas scale/translate + two segments swapped), `idle` untouched.

### ✅ Tests

- `mvn test` **799 tests, 0 failures** (5 new JUnit classes); frontend `vue-tsc` 0 errors; `npm run check:pet` 14 items pass (exit 0).
- 156 test cases, 12 on-device rounds; **20/20 defects closed** (acceptance AC1–AC13, 13/13 passed).

### 📄 Docs

- `README.md` / `README_EN.md` pet section expanded to v2; `THIRD-PARTY-ASSETS.md` / `THIRD-PARTY-ASSETS_EN.md` switched to per-set licenses; `docs/domains/chat{,_EN}.md`, `llm{,_EN}.md`, `docs/ARCHITECTURE{,_EN}.md`, `frontend-v3/README.md` updated; new bundled license text `02-设计图/素材/LICENSE-dsh-pet-ai-sisters.txt`.

### 🔢 Version sync

- 5.1.8 → 5.2.0: code side, 7 files / 10 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.2.0.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 42 lines (46 version tokens), with every version header date updated to **2026-12-20**; the leftover check confirms old version numbers remain only in historical CHANGELOG entries.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- **Re-download and install the 5.2.0 installer** (the desktop app runs the jar bundled inside the installer, so installing over an old version in place does not bring in the new code); restart the app afterwards.
- Pet asset licenses are **per set**: 大肥鱼 CC BY-NC-SA 4.0 (non-commercial — replace before any commercial release); the other 4 sets are MIT (keep attribution and the full LICENSE text).
- This release changes both `v3-static` and the Electron side, so the client must be repackaged.

---

## [5.1.8] - 2026-12-19

> **Desktop pet (`/pet`) + delegation-status fix for the global agent activity snapshot + background-mask clarity fix**:
> Everything since v5.1.6 comes from the working tree (no intermediate commits); there is no v5.1.7 tag in the repo, so this release goes straight from 5.1.6 to 5.1.8.
> ⚠️ **This version was republished once** (same version number v5.1.8): after the first publish the “background opacity slider only affected the image itself while the outer page masks were hard-coded, so the background looked foggy” fix was added and re-released under the same version number.

### 🐾 New: Desktop pet (`/pet`, REQ-20261218-001)

- **Pet floating window** (a dedicated Electron window): transparent, frameless, not in the taskbar, never steals focus (`focusable:false`, only ever `showInactive()`); **only the pet body is clickable, the rest of the window is click-through** (hit testing lives in the main process, 100 ms cursor polling; click-through stays off while dragging); drag to move with position remembered, right-click menu (switch avatar / choose avatar… / hide / close / open main window), three sizes (120/160/200) and opacity 40–100%; **auto-hide while a fullscreen app is active works on Windows only** (macOS / Linux degrade to “never auto-hide”, assertable through the state API); closing the main window destroys the pet window synchronously so the app exits with no leftover process.
- **5 built-in chibi AI avatars**: 大肥鱼 / GPT / Claude / 豆包 / Gemini, all bundled offline (31 webp images, 480/360 tier, ~1.45 MB total); states = idle (`st1`) + drag (`st3`) + a **click action pool `tap[]`** (5 for 大肥鱼 and 4 for each of the other four, shuffle-bag so no back-to-back repeats, reset on avatar switch) plus 7 distinct CSS animations.
- **`/pet` page**: five avatar cards, a status bar, display settings, interaction notes and a credit footer; three entry points: sidebar “More → System config → Pet”, the Settings hub, and the pet context menu “Choose avatar…” (navigates by route event under Electron).
- **Zero backend change, zero database tables**: settings live **locally** in `userData/pet-settings.json` (8 fields, atomic writes) with no REST endpoints; `/pet` in a browser degrades to a read-only notice without errors.
- **Second frontend entry**: `pet-window.html` + `src/pet-window.ts` (Vite `rollupOptions.input = { main, pet }`, emitted to the same `v3-static/` root and served at `/v3/pet-window.html`; it does not load `tokens.css` / `app.css`, only `pet-avatar.css` + `pet-window.css`).
- **Packaging**: `electron/package.json` `build.files` now includes `pet-manager.js` and `pet-fullscreen-probe.ps1` (missing either means “works in dev, breaks once packaged”).
- **Asset licensing**: all 5 avatars are **unofficial** Q-style fan art under **CC BY-NC-SA 4.0** (**not** covered by the repository MIT license — file-level carve-out); new `THIRD-PARTY-ASSETS.md` / `THIRD-PARTY-ASSETS_EN.md`, with the verbatim notice in the `/pet` footer.
- Static guard: new `npm run check:pet` (12 checks: ASCII-only ps1, 5×3 assets present, size/pixel budgets, no external links, pet window must not load tokens/app, `build.files` contains the new files, shared constants identical, …).

### 🛠 Fixes

- **The agent picker kept showing “delegated by 项目经理 · 34m” long after the delegated agent had finished**: a delegation record's terminal state was only written back when the caller polled or awaited (in-memory registry); if the caller dispatched asynchronously and stopped polling, or the caller's task was interrupted / its conversation ended, the record stayed at INVOKED / RUNNING forever (the registry never TTL-cleans active records) and the global activity snapshot `/api/agent-activity` kept treating it as “delegated and running”. Now **the snapshot reconciles non-terminal internal delegation records against the target session's actual task row** (terminal state is also persisted; such rows disappear after the 1-minute window); external ACP delegations have no task row and are skipped.
- **The background always looked “foggy” — even at maximum opacity it stayed unclear**: the slider only changed the background image's own opacity, while the tone-correction veil over the image (60% dark / 32% light) and the page paper, cards, sidebar, title bar and code-view panels were all hard-coded fixed percentages that stacked up and washed the image out. The slider now drives the whole mask chain (`--cc-p-*` / `--cc-veil-*` variables written by AppShell): **50% (default) keeps the old values and the same look**, and at 100% every layer drops to a 25% backing so the background image is clearly visible; lower values make the mask thicker.

### 📄 Docs

- `README.md` / `README_EN.md` gain a “Desktop pet” section (entry points, persistence, platform differences, asset licensing);
- `docs/ARCHITECTURE.md` / `docs/ARCHITECTURE_EN.md` document the pet frontend/backend and Electron implementation points (second entry, single source of truth for avatars, main-process state machine, fullscreen probe, lifecycle constraints, packaging allow-list);
- `frontend-v3/README.md` gains a pet chapter; new `THIRD-PARTY-ASSETS.md` / `THIRD-PARTY-ASSETS_EN.md`.

### 🔢 Version sync

- 5.1.6 → 5.1.8: code side, 7 files / 10 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.1.8.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 42 lines (46 version tokens), with every version header date updated to **2026-12-19**; the leftover check confirms old version numbers remain only in historical CHANGELOG entries.

### 🗄 Database changes

No database schema changes.

### ⚠️ Upgrade notes

- The desktop pet is a new capability: **re-download and install the 5.1.8 installer** (older installers do not include it; the desktop app runs the jar bundled inside the installer, so installing over an old version in place does not bring in the new code). After installing, restart the app;
- No schema changes in this release.

---

## [5.1.6] - 2026-12-18

> **Onboarding rework v2 (additive on top of the original onboarding page) + schedule-task permission level fix**:
> ⚠️ **This version was republished three times** (same version number v5.1.6): after the first publish, three fixes were added in turn — “the Agent-configured working directory was not passed to the tool layer”, “onboarding last step does not navigate (desktop)” and “schedule tasks in the ‘allow high-risk’ level still pop up an approval dialog” — all released again under the same version number.
>
> The previous release rebuilt the onboarding page and dropped its original effects/animations — this release reverts the front-end onboarding page to the pre-5.1.5 baseline (original 4 steps' effects and animations untouched, `frontend-v3/assets/onboarding.css` unmodified) and only **adds** on top: A1 account setup / A1s admin sign-in (conditional) / A2 LLM model setup / a background-image panel in O3 personalization;
> the trigger goes back to "**reinstall always enters onboarding**" (local install marker `installCompleted`): the account / model steps are skipped by real config state, all other steps always show; unfinished onboarding returns on the next launch (resume within the same installation);
> the backend shrinks to **two endpoints** (`GET /api/onboarding/status` pure read, 6 fields + `POST /api/onboarding/bootstrap-account`), **`POST /api/onboarding/complete` removed**; completion lives in **local markers** (3 new Electron IPC handlers + browser localStorage); the two old `sys_config` keys are deprecated (no reads, no writes; zero DDL);
> also fixes the schedule-task "permission level 'allow high-risk' does not stick" bug (the front-end list mapping dropped the field, so the row tag / edit form always fell back to "workspace writable").

### ✨ Onboarding rework (additive on top of the original page)

- **Flow**: `O1 welcome → O2 feature tour (6-card animation) → A1 account setup → (A1s admin sign-in · conditional) → A2 LLM setup → O3 personalization (+ background image) → O4 done`.
- **Revert + add**: `OnboardingView.vue` / `useOnboardingGuide.ts` are back on the original baseline with incremental additions only; the original welcome curtain, feature-tour puzzle stage, personalization reel and completion confetti — plus the original 4 steps' copy — are untouched (`onboarding.css` unmodified).
- **Top step bar removed** (the only explicit change): only `nav.ob-steps` is deleted; the original “跳过引导” button and the thin progress line stay.
- **4 new components**: `components/onboarding/{OnboardingAccountStep,OnboardingLoginStep,OnboardingModelStep,OnboardingBgPanel}.vue` (3 redundant components from the first round removed; `assets/onboarding-v2.css` only adds styles for the new states).
- **A1 account setup** (required; skipped when a usable admin exists): username / password / confirm password / optional avatar (picked locally, sent with the create request); `role=admin` enforced server-side; after creation the existing two-step login (`/api/user/random-code` → `/api/user/login`) signs in automatically.
- **A1s admin sign-in** (conditional): shown when the session is invalid / not signed in; signing in in place replays the interrupted action automatically (ST-9 blocking card).
- **A2 LLM model setup** (required; skipped when configured): platform template buttons (from `GET /api/llm-providers/templates`, 11 templates) + API base URL / API key / model name / default model + a side explanation panel; “model ready” includes the keyless ollama branch.
- **O3 background-image panel**: upload / replace / remove / opacity / blur / preview (reusing `/api/appearance/*`), attached beside the original personalization step; the 3 theme modes + 19 skins + font list stay as they were.
- **“Skip onboarding” cannot skip required steps**: when not ready it jumps to the blocking step (`!accountReady → A1`; `accountReady && !modelReady → A2`); only when both are ready does it really finish onboarding (button stays enabled, no extra hint text).
- **Single template source**: new `frontend-v3/src/utils/provider-templates.ts` (shared by “模型配置 → 新增 Provider” drawer and onboarding A2): backend templates first, offline fallback list aligned with the backend's 11 (legacy alias `qwen` removed); A2 loads them **when entering the step** (a 401 while signed out no longer locks in the fallback).

### 🔁 Trigger rules and state (the core of this release)

- **Whether onboarding shows = local install marker** (`installCompleted`): **a reinstall always enters it** (the installer rewrites the marker); completed and not reinstalled → skipped; unfinished and the app is closed → shown again next launch, resuming within the same installation (`onboardingStarted` two-branch landing: fresh / reinstall / reset → O1, resume → first unsatisfied required step).
- **Whether a step is skipped** depends only on real config state: `accountReady` skips A1, `modelReady` skips A2; `O1/O2/O3/O4` always appear — never skipped as a whole page.
- **Three new Electron IPC handlers**: `onboarding:getState` (read `installCompleted / started`), `onboarding:markStarted` (mark started on entering onboarding), `onboarding:reset` (reset onboarding: rewrite the marker so “reset all data” returns to pending onboarding); exposed in `electron/preload.js` as well.
- **“Reset all data”**: backend clears `sys_config` + `TokenStore.invalidateAll()`, frontend clears both local markers and navigates to `/welcome`.

### 🛠 Backend and endpoint shrink

- `GET /api/onboarding/status` is now a **pure read** returning 6 fields only (`accountReady` / `accountUnavailableReason` / `modelReady` / `loggedIn` / `adminSession` / `sessionSteps`) and no longer writes `sys_config`.
- **`POST /api/onboarding/complete` removed** (together with `OnboardingCompleteVO` and `OnboardingSteps`); the anonymous allow-list keeps its two **leaf paths** (`/api/onboarding/status`, `/api/onboarding/bootstrap-account`).
- Onboarding completion is stored in **local markers**; the old `sys_config` keys `onboarding.status` / `onboarding.completed-at` are **deprecated** (no reads, no writes; zero DDL).
- Kept from the previous release: full removal of the default `admin/123456` credentials, username rename on the profile page (`PUT /api/user/profile` + `TokenStore.updateUsername`), etc.

### 🐛 Fixes

- **The Agent-configured working directory was not passed to the tool layer**: the internal request's `_projectRoot` only trusted the request's own `projectRoot`, so a working directory configured on an Agent (e.g. an agent whose work dir points to a folder on the desktop) was ignored → the tool layer fell back to the process launch directory and wrote files under the app runtime directory. Now the **final resolved working directory** (Agent config → request projectRoot → fallback) is used.
- **Schedule-task permission level not sticking**: `frontend-v3/src/composables/useSchedulePage.ts` dropped `permissionLevel` / `maxIterations` when mapping the list → the row tag always showed “工作区可写” and the edit drawer always refilled “工作区可写”, and saving any other field overwrote a stored “允许高危” back to “工作区可写”. Mapping added (with defaults).
- Onboarding (user acceptance feedback): **BUG-14** “skip onboarding” can no longer skip account / model (it jumps to the blocking step A1 / A2); **BUG-15** A2 now uses all 11 backend templates (was hardcoded 6, first visit got a 401 and used a fallback with the legacy alias); **BUG-16** A2 now sends `modelList` (= `[defaultModel]`) when saving the provider and refreshes the provider list — fixes “the model configured in onboarding cannot be selected in chat and `deepseek-v4-flash` is shown instead”.
- **Onboarding last step “进入 CodeCraft” does not navigate (desktop)**: the onboarding finish writes the “completed” state asynchronously (under Electron it waits for an IPC round-trip before setting the cache flag), and the code navigated immediately without waiting — so the route guard still saw “pending” and bounced `/chat` back to `/welcome` (the click seemed to do nothing, and since the “leaving” latch was already set, clicking again did nothing either). Now it awaits the state write before navigating, and resets the latch on failure so the user can retry on the completion step (browser localStorage is synchronous, which is why this never showed up before).
- **Schedule tasks in the “allow high-risk” level still pop up an approval dialog (high-risk tools such as browser automation)**: the pre-execution approval pre-check only bypassed for session-level “allow all” and internal delegation — it did not recognise the unattended marker. A schedule task's conversation was never approved, so in auto mode high-risk tools (e.g. browser automation) were blocked by a dialog and the task stalled for a 5-minute timeout (the tool-execution layer's full ⇒ allow / read·workspace ⇒ deny never got a chance to run). Now an unattended run skips the dialog: the `full` level is allowed by the execution layer, and `read`/`workspace` are denied directly by the execution layer.

### ✅ Tests

- `mvn test` **754 cases, 0 failures** (module boundary guard 0 violations); frontend `vue-tsc` 0 errors, `vite build` rebuilds `v3-static`.
- Onboarding-related: `OnboardingServiceTest`(6), `OnboardingBootstrapTest`(7), `ResetDataOnboardingTest`(2), `TokenAuthenticationFilterTest`(6), `UsernameRenameTest`(5), `TokenStoreTest`, `UserMapperOnboardingSqlTest`; `OnboardingStepsTest` removed (with `OnboardingSteps`).
- Defect ledger: 16/16 closed (13 in the rework round + 3 from user acceptance feedback: BUG-14/15/16).

### 📄 Docs

- zh/en pairs updated: `README` / `BUILD_AND_RUN` / `docs/FAQ` / `docs/ARCHITECTURE` (§4.1.1 onboarding sequence now local markers + two endpoints) / `docs/domains/ops` / `frontend-v3/README` (notes only); no doc structure changes.

### ⬆️ Upgrade notes

- **No database schema changes** (`schema.sql` untouched) — the two `sys_config` keys written by the previous release (`onboarding.status` / `onboarding.completed-at`) are **deprecated** in this release (no reads, no writes; may be kept or cleared).
- **Behaviour change**: onboarding completion now lives on the local machine; after upgrading, **reinstalling the app enters onboarding again**; the account / model steps auto-skip when already configured (all other steps always show).
- Providers stored before the fix (empty `model_list`) need one edit-and-save in “模型配置” to fill it in (no DB migration was done).
- Repackaging the client is required (both the onboarding rework and the schedule-task fix live in `v3-static` and Electron).

### 🔢 Version sync

- 5.1.5 → 5.1.6: code side, 7 files / 10 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.1.6.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, `AcpClientHandshake`'s `clientInfo.version`) plus docs side, 36 files / 42 lines (46 version tokens; version header dates stay 2026-12-18).

---

## [5.1.5] - 2026-12-18

> **Two-way ACP integration (both direction A and direction B shipped) + onboarding upgraded to a first-run setup wizard (initial admin account / LLM model setup / background image / editable username) + the default `admin/123456` credentials removed**:
> Two big capabilities since v5.1.3: (1) CodeCraft works both as an ACP agent launched by external editors / ACP-compatible clients (`java -jar <codecraft.jar> --acp-stdio`, direction A) and as an ACP client delegating to external ACP agents (direction B) — verified end to end against a real local Claude Code adapter (`claude-agent-acp`): connect → delegate → stream → approve → terminal state;
> (2) the onboarding page became a first-run setup wizard: the initial admin account and LLM model are required, personalization (incl. background image) is skippable, and unfinished onboarding returns to the wizard on every launch; completion is authoritatively persisted in `sys_config.onboarding.status` (three states); the default `admin/123456` credentials are gone and the profile page now allows renaming.

### ✨ New (phase 1: direction A — CodeCraft as an ACP agent)

- **ACP management page** (`/acp`, admin only; in “More → Capability”, right after “MCP config”): master switch, three-state tool whitelist (read-only set / specific tools / all — the latter two require a second confirmation), allowed directories, permission mode (**manual / readonly only**), copyable launch command, and a 6-column session record table (empty state + clear confirmation).
- **Bridge process** (`java -jar <codecraft.jar> --acp-stdio [--port=8084]`): a lightweight stdio JSON-RPC 2.0 bridge that **starts no container** (no Tomcat, no H2 file lock). All business goes through loopback HTTP/SSE to the desktop backend (`/api/acp/bridge/**`, loopback source + one-time handshake token). The `--acp-stdio` branch is the very first thing in `AgentDeepseekApplication.main`; when the desktop app is not running or the switch is off, it prints a readable reason and exits with code 1.
- **Single protocol registry**: `ops/acp/protocol` (`AcpCodec` / `AcpMethods` / `AcpErrorCodes` / `AcpProtocolVersion` / `AcpRedactor`) — method names, error codes and protocol version live in one place and business code carries no literals; `NoSpringImportTest` guards that the bridge side never imports a container framework.
- **Permissions reuse the existing `PendingQuestion` mechanism**: `PendingQuestionService` is now the **single implementation** behind both `/api/deepseek/answer` and `POST /api/acp/bridge/permission/{uuid}/answer` (the controller logic moved down; the `{success,error}` contract is unchanged). ACP permission requests offer **only “allow once” / “reject”** (`allow_once` / `reject_once`); the bridge endpoint allow-list rejects `approve_all`. Permission modes are `manual` (default) / `readonly` — no `auto`.
- **Session record table `acp_session_record`**: counts and terminal reason only (no prompts, no raw tool output); on startup leftover `RUNNING` rows become `FAILED` (“应用已重启，会话未正常结束”) and records are trimmed to 200 rows / 30 days (`AcpStartupMaintenance`).
- **Data export / import / reset**: a new 8th category `acp` (`acp_session_record` only in phase 1); `reset-data` clears that table and, by clearing `sys_config`, turns the direction-A switch off automatically.
- **Switch (single gate)**: `sys_config.acp.server.enabled` (default `false`), toggled from the “对外提供” switch on the ACP management page and effective immediately — when off the handshake issues no token and every bridge endpoint except the handshake returns 403 (no config-file switch is needed any more).

### 🗂️ Data and configuration

- New table `acp_session_record` (plus `uk_acp_session_key` / `idx_acp_session_started` indexes); new menu id=20 “ACP 管理” (`menu_type=AI`, admin only, with an old-DB migration fallback and the admin grant).
- New table `acp_agent_config` (plus `uk_acp_agent_name` / `idx_acp_agent_enabled` indexes; the `env` column never echoes secrets).
- `agent_invoke_log` gains `target_kind` (default `'AGENT'`) and `target_acp_config_id`; existing rows are backfilled as `'AGENT'` (H2 + MySQL/MariaDB fallback statements in pairs).
- New configuration `codecraft.acp.*` (7 keys, infrastructure constants): `max-active-sessions` (3) / `permission-timeout-sec` (120) / `heartbeat-timeout-sec` (30) / `max-connections` (8) / `client-io-threads` (8) / `client-write-queue` (256) / `reverse-request-timeout-sec` (120). The on/off switch is not here — it lives in `sys_config` (editable in the UI).
- New `sys_config` runtime keys: `acp.server.enabled` / `acp.server.tool-whitelist-mode` / `acp.server.tool-whitelist` / `acp.server.allowed-dirs` / `acp.server.permission-mode` / `acp.server.agent-config-id` / `acp.session.retention-max` / `acp.session.retention-days`.
- Onboarding side: zero DDL. Completion lives in the `sys_config` runtime keys `onboarding.status` (**key absent = not written** / `notCompleted` / `completed`) and `onboarding.completed-at`; the schema **must not** pre-seed rows for these two keys (doing so would drag old installations back to the wizard).

### ✅ Tests

- New `@Test` classes: `AcpCodecTest`(10), `AcpServerSessionRegistryTest`(6), `NoSpringImportTest`(2), `AcpBridgeControllerTest`(10), `AcpServerConfigServiceTest`(7), `AcpMapperSqlTest`(3), `AcpStartupMaintenanceTest`(2); no new `main()` self-checks.
- Phase 2 added: `AcpConnectionStateTest`(6), `AcpPermissionGateTest`(7), `AcpProcessLifecycleTest`(4, spawning a real `node mock-agent` child process), `SubAgentProgressServiceTest`(4), `AcpAgentConfigServiceTest`(7), `AcpAgentControllerTest`(14), `AcpAgentConfigMapperSqlTest`(4); `AcpRealAgentPromptIT` (real adapter, skipped by default, runs with `-Dacp.real.agent=<path>`).
- Existing tests synced: `OpsMapperXmlTest` (+1 XML), `SchemaMenuMigrationTest` (id=20 / AI group 6 / 17 menus), `DataTransferLogicTest` (export categories 7→8), `AgentConfigServiceImplTest`, `AgentInvokeServiceImplTest` (new “built-in ACP agent must not be a delegation target” assertion).
- Full `mvn -DskipFrontend=true test` passes with 0 failures (main suite 642 + `SelfCheckSuiteTest` 71); `--acp-stdio` verified end-to-end with `scripts/acp-mock-client.cjs` (+ mock backend): `initialize → session/new → session/prompt`; module boundary guard reports 0 unapproved violations.

### ⬆️ Upgrade notes

- ACP is **off by default** after upgrading. To use it: sign in, open the ACP management page and turn on the “对外提供” switch — effective immediately, no config file edit and no restart needed.
- No breaking changes: `/api/deepseek/answer` contract and behaviour are unchanged; the `conversation` list SQL only adds one exclusion (`agent_type <> 'acp_session'`); the `agent_config` list excludes the built-in ACP agent by id (the row exists only if ACP has been enabled).

### 🤝 Phase 2 (direction B: CodeCraft as an ACP client calling external ACP agents)

- **External ACP agent config** (ACP page block B, admin only): new table `acp_agent_config` (command / args / env (secrets never echoed) / work dir / permission level MANUAL·AUTO / connect & task timeouts / enabled / auto-connect); APIs B-1~B-9: list, detail, create, update, delete, enable/disable, connect/disconnect/reconnect, **test connection** (a real connection attempt that changes no state and writes no record), delegatable list.
- **Six connection states** (DISABLED / IDLE / CONNECTING / CONNECTED / FAILED / DISCONNECTING; validated by one state machine, illegal transitions rejected) + **6 failure kinds** (command not found / invalid work dir / connect timeout / process exited / invalid output / other).
- **Processes and threads**: child processes via `ProcessBuilder(List)`, never through a shell; dedicated `acp-client-io` (fixed) / `acp-client-writer` (1 + bounded queue) / `acp-client-timer` pools (created **lazily** — no threads when no external agent is configured); the reader thread never blocks waiting for approval (deadlock-free); exit, timeout and invalid output all converge to a terminal state with **no leftover processes** (PID persisted + startup sweep + shutdown cleanup).
- **Reverse requests**: `fs/read_text_file` (inside work dir and not a protected dir ⇒ auto-approved for both permission levels with an audit line; outside / protected ⇒ manual confirm), `fs/write_text_file` (**always manual**, 2 MB cap), `terminal/*` (**manual every time**; the card shows the full command line + working dir). "Always allow within this task" is offered **only for permission-kind requests**, scoped to the callId and cleared when the task ends; file writes and terminals never have it.
- **Delegation entry reused**: when `agent_invoke` misses internal agents it tries external ACP targets (same entry point); `agent_invoke_log` gains `target_kind` (AGENT / ACP_AGENT) and `target_acp_config_id`; external delegations **never get the "delegation grants permission" exemption**.
- **Progress channel**: new `SubAgentProgressService` is the **single emitter** for the SSE `delegate_progress` event (the existing internal heartbeat now goes through it); external tasks add optional `phase` / `textDelta` fields while the event name and existing field semantics stay unchanged (**no** `SubAgentStreamHub` channel was introduced).
- **Data**: the `acp` export/import category now contains `acp_agent_config` + `acp_session_record` (parent first; importing does not auto-connect).

### ⬆️ Phase 2 upgrade notes

- Existing `agent_invoke_log` rows get `target_kind = 'AGENT'`; external ACP agents are disabled by default — configure and connect them under "ACP 管理 → 外部 ACP Agent".
- No breaking changes (existing `/api/deepseek/answer`, internal delegation and old `delegate_progress` fields are unchanged).

### 🔧 ACP real-agent integration and bug fixes (phases 3 & 4)

- **Real Claude Code integration** (`@agentclientprotocol/claude-agent-acp`): `enable → CONNECTING → CONNECTED` (~1.8s); `test` is rejected while connected (“disconnect first”), and succeeds when disconnected; `disconnect → IDLE`; `reconnect → CONNECTED`; `delegatable` follows the enable state. The prompt-level test gets a `sessionId`, `agent_message_chunk` text deltas accumulating to `PONG`, 4 progress events and a `COMPLETED` terminal state.
- **End-to-end loop**: the main model delegates via `agent_invoke` → SSE `delegate_progress` × 5 (`INVOKED → RUNNING → RUNNING(textDelta "P") → COMPLETED(textDelta "ONG") → COMPLETED`, accumulating to `PONG`) → `agent_invoke poll` returns the result → persisted with `targetKind=ACP_AGENT`, `status=COMPLETED`; external delegations never enter `sub_agent_log`; `cancel` really sends `session/cancel`.
- **ACP official schema check (Q-1)**: method names, protocol version and `stopReason` literals were checked against the official ACP SDK `schema.json` shipped locally. Two custom error codes collided with official semantics → moved to the dedicated range `-32050..-32055` (ENTRY_DISABLED / SESSION_BUSY / SESSION_LIMIT / SESSION_NOT_FOUND / PERMISSION_DENIED / TOOL_NOT_EXPOSED); official codes `-32800 / -32000 / -32002 / -32022` registered.
- **Bugs fixed in this round (10/10 closed in total)**:
  - after disabling, the connection state did not converge to `DISABLED` and `connect` still returned 200 (BUG-05);
  - after re-enabling, the `enable` response snapshot briefly reported `state=DISABLED` (BUG-06);
  - `delegate_progress` `textDelta` was dropped by the 1-second throttle (accumulated text was just `P`) (BUG-07);
  - (major) the external delegation `callId` could not be located by `agent_invoke poll/cancel` (not registered and the `acp-` prefix had no DB fallback) → the main agent could not get results or cancel (BUG-08);
  - `GET /api/agent-invokes` always returned `targetKind = null` (`toVO` missed the assignment) (BUG-09);
  - two custom error codes conflicted with official semantics (BUG-10, fixed with the Q-1 check).

### ✨ Onboarding upgrade (first-run setup wizard)

- **Onboarding page became a 6-step setup wizard**: S1 welcome → S2 feature tour → S3 create admin account → S4a sign in (conditional) → S4 LLM model setup → S5 personalization → S6 done. Account and model are required, personalization is skippable; the step bar and “skip onboarding” are gone (only a non-clickable thin progress line remains).
- **New initial admin account** (`role=admin` enforced server-side): username / password / confirm password / optional avatar (picked locally, sent with the create-account request); when a usable admin already exists (`role=admin && status=1 && password non-empty`) S3 is skipped automatically.
- **Default `admin/123456` credentials removed**: `createDefaultAdminIfNotExists` and its 4 references deleted; the login page hint block removed; 6 pairs of zh/en docs synced.
- **New LLM model setup step**: platform templates / API base URL / API key / model name / default model; “model configured” means ≥1 enabled provider with complete credentials (including the keyless ollama branch).
- **Background image panel in the personalization step**: upload / replace / remove / opacity / blur / preview (reusing `/api/appearance/*`), plus the restored 3 theme modes + 19 skins + full font list.
- **Onboarding state is driven by the backend**: new `GET /api/onboarding/status` (anonymous; aggregates `accountReady / modelReady / onboardingStatus / loggedIn / adminSession / steps / firstStep`), `POST /api/onboarding/bootstrap-account` (anonymous multipart), `POST /api/onboarding/complete` (admin session required); completion is stored in `sys_config` (`onboarding.status` three states: key absent = not written / `notCompleted` / `completed`; one-time inference for old databases); `localStorage` is only a start-up cache.
- **Unfinished onboarding returns to the wizard on every launch**: `needOnboarding = onboardingStatus != completed || !accountReady`; resuming after an interruption continues from the first missing step (welcome / feature tour are not repeated).
- **Username can be changed on the profile page**: `PUT /api/user/profile` accepts `username` (3–32 chars, `[A-Za-z0-9_-]`, first char alphanumeric, case-insensitive unique); duplicate → 40902, invalid → 40001 (inline field errors); the `username` copy inside the token and `rememberedUsername` are synced after renaming, no re-login needed; all user data is bound by `user_id`, so conversations / skills / agents / scheduled tasks / file assets all remain after renaming.
- **Frontend**: new `api/onboarding.ts`, `utils/credentials.ts`, `useOnboardingSession.ts`, `useOnboardingBootstrap.ts`, `useProfileForm.ts`; `utils/onboarding.ts` rewritten to backend state + a single `refreshOnboardingStatus` entry; `http-client` anonymous paths now use **segment-boundary matching** and adds `OnboardingBlockedError` (401/40301 takeover); `OnboardingView` split into 7 sub-components + `onboarding-v2.css`; `ProfileView` 504 → 363 lines.
- **Hardening**: `TokenStore` gains `invalidateAll()` wired into the reset flow (fixes “old tokens could still call admin APIs after reset”) and `updateUsername`; after a data reset the frontend clears login state and navigates to onboarding.
- **Tests**: 58 new cases across `OnboardingStepsTest`, `OnboardingServiceTest`, `OnboardingBootstrapTest`, `UserMapperOnboardingSqlTest`, `TokenStoreTest`, `TokenAuthenticationFilterTest`, `ResetDataOnboardingTest`, `UsernameRenameTest`; full `mvn test` **772 cases, 0 failures**; frontend `vue-tsc` 0 errors.

### ⬆️ Upgrade notes for this release (summary)

- **Database changes**: new tables `acp_session_record` and `acp_agent_config` (+ 4 indexes); `agent_invoke_log` gains `target_kind` / `target_acp_config_id` with `'AGENT'` backfill; new menu id=20 “ACP 管理” granted to admin; onboarding needs zero DDL (only `sys_config` runtime keys).
- **ACP is off by default**: there is a single switch — the “对外提供” switch on the ACP management page (`sys_config.acp.server.enabled`, default `false`); once on it takes effect immediately, no config file edit needed. External ACP agents are disabled by default.
- **Default credentials removed**: a fresh database has no default admin — create one in the onboarding wizard; existing data is untouched, the default password is simply no longer advertised.
- **First launch after upgrade**: an existing usable admin skips the create-account step; missing model setup goes to the wizard's model step; unfinished onboarding returns to the wizard on every launch (and lands on `/chat` once completed).
- **No breaking changes**: existing `/api/deepseek/answer`, internal delegation and old `delegate_progress` field semantics are unchanged.

### 🔢 Version sync

- 5.1.3 → 5.1.5 (there is no v5.1.4 tag; this release jumps straight to 5.1.5): code side, 7 files / 10 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.1.5.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`, and `AcpClientHandshake`'s `clientInfo.version` — a hardcoded literal in the new code, synced at release time) plus docs side, 36 files / 42 lines (46 version tokens: README badges in both languages, BUILD_AND_RUN in both languages, the `docs/ARCHITECTURE` / `docs/FAQ` / `docs/RELEASE_CHECKLIST` headers, and the 26 `docs/domains` headers, with one extra `SERVER_VERSION` example in the ops domain doc). Every version header date was updated to 2026-12-18.

---

## [5.1.3] - 2026-12-17

> **Multi-agent streaming fix: blocking waits and the streaming path now live on separate thread pools — while A waits on B, B's own conversation page streams live again**:
> Symptom: when A delegates to B and blocks waiting (`agent_invoke`'s `wait` / `invoke(await=true)`), B's own conversation page stops streaming, and the moment A's wait ends B's output bursts out at once; two independent agents running side by side behave normally.
> Root cause: long-blocking calls shared threads with the streaming path — tool execution, waiting tools, automatic sub-agent collection and post-approval tool execution all ran on threads the streaming path uses (two of those blocks ran directly on the Netty event loop), so one long block froze streaming delivery for every other conversation on that thread.
> This release adds a dedicated tool-execution pool, turns delegation waits into "terminal-signal wakeup plus fallback polling", and removes a synchronous event-count write that used to run on the event-emitting thread; fork sub-agent auto-collection and the tool-loop tail moved into the tool pool as well.

### 🧵 Concurrency / streaming (main fix)

- **New dedicated tool-execution pool** (`chat/support/ToolExecutionScheduler`, thread prefix `agent-tool-`, max(8, 2 × cores) threads, queue cap 2000): tool execution in both auto mode and the post-approval path moves here; waiting tools (delegation wait/await, sub-agent collect/batch_collect, command wait …) can block as long as they like without touching streaming threads.
- **Event-driven delegation waits** (`util/TaskDoneSignals`): the waiter wakes the moment a task reaches a terminal state (completed / failed / cancelled); the database poll becomes a fallback (at most one extra poll period). Both `agent_invoke invoke(await=true)` and `action=wait` use it.
- **Sub-agent auto-collection moved off the network thread**: the main-task completion callback and the tool-loop `concatWith` defer used to run on "the thread that completed the upstream stream" (the Netty event loop during streaming) and blocked inside `collectPendingAgents` (up to 300 s); both now dispatch to the tool pool.
- **Post-approval tool execution no longer occupies the request thread**: it used to run synchronously on the `/api/deepseek/answer` Tomcat thread (even that response had to wait for the tool), and now runs on the tool pool.
- **Event-count write made asynchronous**: the `agent_task.event_count` UPDATE used to run on the event-emitting thread (once per 50 events); a slow database stalled every connection on that event loop. It is now written by a single background thread (pure observability data).

### ✅ Tests

- New `TaskDoneSignalsTest` (5 cases: immediate wakeup / no hang on timeout / re-registration wakes the previous waiter / no notification after unregister / batch wakes on the first completion).
- Regressions all green: `AgentInvokeServiceImplTest`, `AgentEventBusConcurrencyTest`, `DeepSeekServiceImplBehaviorTest`, `AgentForkManagerCancelTest`, `AgentToolCancelTest`, `ModuleBoundaryTest` (0 unexempted violations).

### 🔢 Version sync

- 5.1.2 → 5.1.3: code side, 6 files / 9 places (`pom.xml`, `electron/package.json` (version plus `code-craft-5.1.3.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`) plus docs side, 36 files / 46 places (README badge, BUILD_AND_RUN, `docs/ARCHITECTURE`, `docs/FAQ`, `docs/RELEASE_CHECKLIST`, the 26 files under `docs/domains`; the ops domain doc also carries a `SERVER_VERSION` example). All replaced by a script that asserts expected hit counts, avoiding dependency versions and UA strings.

### ⬆️ Upgrade notes

- No database changes, no new configuration keys; restarting the backend is enough.
- Behaviour change: blocking waits only occupy the dedicated tool pool (queueing when full) instead of competing with the streaming path; delegation waits return immediately once the task finishes instead of waiting one more poll period.

---

## [5.1.2] - 2026-12-17

> **Desktop automation P0–P2 aligned with deepseek-harness + sub-agent timeouts no longer kill the task (the main agent cancels explicitly instead) + stream idle-timeout fallback + multi-agent SSE head-of-line blocking fixed**:
> the desktop tool gains window-level abstractions: per-window capture (PrintWindow, no more occluding windows in the shot), a resident UIA worker (saves the ~1.3 s cold start per call), snapshot-referenced semantic actions, background PostMessage delivery with frame-diff receipts, a user-idle gate plus safety switches (system-input kill switch / password-manager blocklist), a held-key ledger, in-batch conditions and waiting (when / onError / wait_for), incremental tree diffs (showDiff), an app catalog and launching (apps / launch);
> `collect` / `batch_collect` waiting timeouts no longer end a sub-agent (they return "⏳ still running" while the task keeps running in the background), and the main agent decides with the new `agent action=cancel`;
> `agent_config_manager` gains `create` / `delete` (delete uses two-step confirmation and seven gates);
> streaming responses get a 300-second idle timeout so a hung provider no longer leaves tasks stuck in "generating" forever;
> two prefix-cache breaks are fixed (image blocks being mutated in place, and a key-order mismatch in injected desktop screenshots) along with the SSE head-of-line blocking that froze every conversation when several agents ran in parallel; and the light theme is darkened one more pass (user feedback: still too bright).

### 🖥 Desktop automation (P0–P2, aligned with deepseek-harness CUA)

- **Per-window capture**: `desktop(action=capture, window=N)` now captures the window itself (`PrintWindow(PW_RENDERFULLCONTENT)`, no occluding windows and no cursor); a 16×16 black-frame sample plus a size check decide failure and fall back to screen-rect capture, explicitly telling the model the shot may contain occluders. New switch `desktop.capture.window-capture` (on by default).
- **Steadier coordinate baselines**: window-level baselines now compare DPI as well as "handle + window rect" (`win-list.ps1` reads `GetDpiForWindow`), so a display-scale change is caught; an 8 px tolerance avoids shadow / jitter false positives and enumeration failure degrades to "no check"; normalized 1000 is always clamped into the region (it used to land one pixel outside).
- **Resident UIA worker**: `uia-worker.ps1` + `UiaScriptRunner` (a Spring singleton shared by detector and operator) keep a PowerShell process alive — about 1.7 s for the first call and 0.85 s afterwards (was 2.1~2.2 s per call); a dedicated daemon thread drains stderr, because an unread pipe blocks the worker on write and makes whole desktop rounds time out.
- **Semantic actions via snapshot references**: `uia-dump` keeps the elements it disclosed inside the worker and returns a `snapshotId`; `uia-act` takes `snapshotId + 1-based index` and triggers that reference (`matchedBy=snapshot`) instead of scanning and scoring everything (no more clicking the wrong twin control, and ~0.3 s of FindAll saved); a stale snapshot (worker restarted / superseded / control gone) reports `stale_snapshot` so the model re-reads; OCR-fallback elements never carry a snapshotId.
- **Background delivery (PostMessage)**: `targetWindow` actions prefer background delivery (no pointer movement, no focus stealing); delivery success does not mean the action took effect, so failures always fall back to system-level input and successes still return a before/after frame-diff receipt; when the landing point is covered (`point_not_in_window` / `no_target_control`) the call is rejected outright with a hint to focus / uncover and re-capture — no silent fallback that would click whatever covers it.
- **User-idle gate and safety switches**: before dispatching system-level input, `GetLastInputInfo` (`win-idle.ps1`, inside the resident worker) is read with `quiet 500 ms / maxWait 1000 ms`; if the user is not idle within the window nothing is dispatched (unreadable readings let it through); new `desktop.control.allow-system-input` (turning it off rejects all system-level Robot input, leaving background delivery and snapshot actions) and `desktop.control.blocked-apps` (1password / keepass / bitwarden and friends blocked by default).
- **In-batch conditions (lightweight PTC)**: every action supports a `when={name, elementType, aid}` guard (run only on match) and `onError=continue` (keep going on failure, default stop); new `desktop(action=wait_for)` — `until=element` waits for a control and refreshes the snapshot, `until=change` compares a sampled grid for pixel change, default 3 s timeout / 250 ms polling — so "click button → wait for OK → click OK" runs in one batch.
- **Held keys are tracked**: `key_down` / `key_up` / `release_held` plus `DesktopHeldInputRegistry` (case-normalized de-duplication); keys are auto-released on cancellation or failure (unless `onError=continue`), and a successful receipt warns when keys are still held (a stuck Ctrl turns every later click into Ctrl+click).
- **Three round-trip savers**: `capture(elements=false)` skips UIA for one call; new `desktop(action=read_tree)` enumerates UIA only — no screenshot, no upload, no image context — reusing the latest capture's coordinate baseline without creating one; `capture` / `read_tree` accept `showDiff=true` and print 【element changes】(+ added / ~ changed / - gone; aligned by AutomationId when present, otherwise type+name, duplicates paired in order).
- **App catalog and launching**: new `desktop(action=apps)` (Start Menu `shell:AppsFolder` enumeration with optional `query` filtering) and `desktop(action=launch)` (catalog lookup first; otherwise the argument is the target — drive paths start directly, everything else goes through `shell:AppsFolder\<target>`).
- **Two key-code tables**: PostMessage needs Win32 virtual-key codes while `java.awt.Robot` needs `KeyEvent` constants (Enter 13 vs 10, Delete 46 vs 127) — they are not interchangeable, and the scripts now accept numeric codes only.
- **Window-change reminder**: the `desktop_window` list compares against the previous one and reports title / position / size / foreground changes (new windows do not count, to avoid noise).

### 🤖 Sub-agents / delegation: timeouts no longer end the task

- **`collect` / `batch_collect` waiting timeouts no longer kill the sub-agent**: a timeout just returns `SubAgentResult.stillRunning` (status `running`, with "keep waiting / inspect / cancel" guidance) instead of `future.cancel` + stream disposal + interrupt + registry cleanup; the task keeps running in the background with all progress kept.
- **New `agent action=cancel`**: the main agent can decide a sub-agent looks stuck (two `inspect` calls with no progress change, or repeated collect timeouts), cancel it and re-fork with a **new agent_id**; cancellation reuses the same interrupt chain as main-task cancellation (`future.cancel(true)` + stream disposal + thread interrupt + registry cleanup) with an ownership check.
- **`inspect` returns a live progress header**: a running sub-agent's details start with "iteration N / snapshot messages M / last activity K seconds ago", plus a stuck warning past 2 minutes of inactivity.
- **`agent_invoke` poll gains no-progress detection**: "event count + latest action" forms a progress signature; two polls without change hint that the target can be cancelled and re-delegated (`create_session` to redo, or `continue_session` to resume).
- **Auto-collection and summary wording aligned**: the end-of-task auto-collection counts "still running" separately and reports "⏳ N sub-agents are still running in the background (not interrupted, progress kept)"; when any sub-agent is still running the summary prompt says to report honestly, mark running ones with ⏳ plus their agent_id, and never fabricate their results.
- **Cleanup scope fixed**: `cancelByConversation` now targets "pending list ∪ running registry belonging to this conversation", so sub-agents already reported as "still running" no longer become orphan threads on main-task cancellation.

### 🧩 `agent_config_manager`: create / delete

- **Two new actions `create` / `delete`** (4 → 6): the model can create an agent owned by the current user inside the conversation (`name` required; `description` / `avatar` / `tools` / `system_prompt` optional; omitted or empty `tools` means "all tools" and never writes an empty list). Scheduling fields (model / temperature / execution mode / work dir) still cannot be set through the tool — they are ignored and named in the reply — and a newly created agent never switches the current session.
- **`delete` uses two-step confirmation with seven gates**: five hard rejections (config not found / built-in / system-level / owned by someone else / in use by the current session) plus a missing `agent_config_id` and a missing `confirm=true`, evaluated in that order — **built-in is checked before system-level** (the seeded built-in agent is also system-level). Without `confirm` the tool only returns a "what will be deleted" preview (five cascade data classes, irreversibility warning, extra warning for the default agent); the real delete needs `confirm=true`, and only boolean `true` counts. The `delete` id must be passed explicitly — it never falls back to the current session's agent.
- **`ToolExecutor` synced**: the action list includes `create` / `delete`; `buildCorrectExample` adds a create example and a delete example carrying `confirm: true`; `inferAgentConfigManagerAction` gains a `name` guard (a `name` without `agent_config_id` is never inferred as `update_tools`, which would otherwise overwrite the current session's tool list when the model forgets `action`). The required-argument pre-check table gains no entries (`confirm` never enters it).
- **`ToolLoopManager` repeat-detection signature**: `create` adds a `name` dimension (otherwise it collapses to `agent_config_manager:create` and two differently named creations look like a loop) and `delete` adds a `confirm` dimension (so preview and real delete are no longer the same signature).

### ⏱ Stream idle timeout and error wording

- **300-second idle-timeout fallback**: both the no-tool path and the tool-loop path add a "max gap between two response frames = 300 s" timeout (aligned with `responseTimeout` and `AbstractLLMClient.DEFAULT_STREAM_TIMEOUT`); a provider hanging mid-stream (connection alive, no data) no longer leaves `agent_task` running forever with the UI stuck on "generating". When tool-call arguments are already complete the timeout ends the stream normally; otherwise the task-level error callback marks the task failed and emits `task_error`.
- **Separate wording for timeouts**: an idle timeout is no longer reported as "cannot connect to the model service" but as "model response timed out" (`errorKey` stays `network_error`, so existing frontend classification is unaffected).

### 🛠 Prefix-cache and concurrency fixes

- **Image blocks mutated in place broke the prefix**: `FileVisionService` now hands out copies from its block cache (including the inner `image_url` map), so the in-place `stripImageDetail` at the adapter exit no longer pollutes the cache (otherwise the next rebuild lost 13 characters and invalidated the whole prefix).
- **Key-order mismatch in injected desktop screenshots**: the text block in `DeepSeekServiceImpl.appendInjectedUserMessages` switches from `HashMap` to `LinkedHashMap`, matching `ContextBuilder.buildHistoryUserContent` (`type → text`) and removing a rewrite-type break that cost 200k–300k characters of prefix.
- **SSE head-of-line blocking with parallel agents**: `spring.task.execution` grows from the Boot default core=8 to `core=32 / max=64 / queue=512` (all conversations' SSE streams shared those 8 threads, so one slow client starved everyone); `AgentEventBus` drops method-level `synchronized` (one global lock) in favour of per-channel locking while keeping seq allocation and cursor advancement inside the lock, so a channel stays strictly monotonic.

### 🎨 Light theme: third darkening pass

- **Backgrounds darkened one more step** (user feedback: still too bright): in `frontend-v3/assets/tokens.css` the default light block moves app background `#E4E7EE → #D6DAE4`, sub-surface `#DBDFE8 → #CBD0DC`, card `#F3F5F9 → #E4E8F0`, card-inner `#E9ECF3 → #D9DEE9`, user bubble `#E2DCFA → #D5CCF5`.
- **Borders / shadows / overlay follow**: `--border #C9CEDB → #BCC3D2`, `--border-strong #B2B9C9 → #A2AAC0`, overlay `.38 → .42`, and the three shadow levels deepen one step (no pale edges on a darker base; hierarchy comes from contrast, not brightness).
- **Text deepened one step**: primary / secondary / helper / placeholder `#12121C / #3C3C55 / #5D5D79 / #8888A0 → #0F0F18 / #31314A / #4F4F68 / #75758D`, keeping small text at AA on the darker base (text-3 ≈ 6.4:1).
- Only the default light block changes: dark theme and skin blocks (which carry their own base) stay untouched.

### 🧪 Tests

- New: `DesktopP0Test` / `DesktopP1Test` / `DesktopP2Test`, `DesktopP1ToolTest` / `DesktopP2ToolTest`, `AgentForkManagerCancelTest`, `AgentEventBusConcurrencyTest`, `ToolLoopManagerToolKeyTest`, `ToolExecutorActionInferTest`, `FileVisionServiceBlockCopyTest`.
- Extended: `AgentConfigManagerToolTest` (16 create + 15 delete + 4 metadata / regression guards; action enum assertion 4 → 6), `DeepSeekServiceImplBehaviorTest` (three idle-timeout branches), `InvokeMessageQueryTest` (no-progress detection), `LLMErrorFormatterTest` (timeout wording).

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `electron/package.json` (version plus `code-craft-5.1.2.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 36 files / 46 places: `README.md` / `README_EN.md` badges (2 each), `BUILD_AND_RUN.md` / `_EN` (4 each), version headers in `docs/ARCHITECTURE.md` / `_EN`, `docs/FAQ.md` / `_EN`, `docs/RELEASE_CHECKLIST.md` / `_EN` (6 in total), the 26 `docs/domains/` headers plus the two `SERVER_VERSION` example lines in `ops.md` / `ops_EN.md`; header dates stay `2026-12-17`.
- Deliberately excluded: lockfile dependency versions, the Safari UA strings in `NetworkToolConfig` / `application.yml` (`605.1.15` contains `5.1.1`), historical CHANGELOG entries and the UA constant in `WebFetchCoreLogicTest`.

### ⬆️ Upgrade notes

- No database changes (`schema.sql` untouched); backend changed — repackage or restart the backend.
- All new `desktop.*` keys have defaults: `desktop.capture.window-capture`, `desktop.control.user-activity-check` / `user-activity-quiet-ms` / `user-activity-max-wait-ms`, `allow-system-input`, `blocked-apps` (password managers blocked by default).
- The `spring.task.execution` pool is larger (32/64/512), so parallel agents no longer queue behind each other on SSE.
- Frontend static assets changed (`tokens.css` light theme), so repackage or restart the desktop app; the packaged jar is now `code-craft-5.1.2.jar`.

---

## [5.1.1] - 2026-12-17

> **Patch release: context metering aligned with deepseek-harness + pure compaction cleanup + display-side tool clipping matched to the model side + four frontend UX fixes**:
> Everything since v5.1.0 (previously unreleased working tree):
> context token metering becomes "session anchor (real usage) + same-scale signed raw delta", with the display side rebuilding through the same function plus a persisted-surface snapshot;
> without an anchor / after a provider switch / on a request-header fingerprint mismatch it falls back to the fixed heuristic absolute (no learned ratio);
> sliding-window trimming is removed entirely, so compaction disabled really means no compaction and no trimming;
> tool-result display clipping switches from "keep head and tail with middle omitted" to the same "keep head, drop tail + remaining count" the model side uses;
> four UX issues are fixed (broken attachment thumbnails, over-long skill pills hard-cut, onboarding stepper hidden by the desktop shell, too-bright light theme); versions and docs are synced.

### 📐 Context metering (aligned with deepseek-harness token-meter)

- **Session anchor + signed delta**: absolute values trust only the latest real usage `prompt_tokens`; heuristics only produce a same-scale raw delta (a negative delta after compaction makes the displayed number drop immediately). The anchor is persisted with usage (`llm_token_usage.prompt_raw_tokens`) and restored from the latest usage row after a restart. Guards, the tool loop, async pre-compaction and the display all go through the single entry `TokenEstimator.measureContextTokens` / `measureDisplayContextTokens`.
- **Display side aligned**: the conversation context stat no longer hand-sums; it builds API-shaped messages with the exact same rules as request reconstruction (skipping `interrupted_partial`, stripping the tool-result display wrapper, wrapping summaries via `HistorySummaryFormat`, normalising assistant/tool messages via `OutboundMessageNormalizer`) and calls `estimateMessagesRaw`. A "persisted surface" raw (`prompt_base_raw`, excluding `latest_reminder` rows and image/file blocks) is stored next to the anchor so the delta cannot drop transient content. New shared `HistorySummaryFormat` unifies the summary wrapper across the compaction and conversation domains.
- **Fallback aligned with harness**: without an anchor or after a provider switch it no longer multiplies by a learned ratio but returns the fixed heuristic absolute (raw itself, zero delta). A request-header fingerprint `prompt_envelope_digest` (SHA-256 of provider | model | tools) invalidates the old anchor when the model, tool set or config changes; the next successful usage re-anchors.

### ✂️ Pure compaction cleanup (sliding-window trimming removed)

- Deleted ~400 lines of trimming logic from `ContextBuilder` (`trimToTokenBudget` / `trimWithinProtectBand` / `trimToolLoopToBudget` / `findNextSummaryCursor` / `findProtectStart` / `TRIM_SUMMARY_MARK` / `PROTECT_RECENT_TOOL_ROUNDS`), plus the "fall back to sliding-window dropping" branch when compaction is disabled (compaction off now truly means no compaction and no trimming);
- Removed `DeepSeekConfig.Compaction.dropThreshold`, `deepseek.compaction.drop-threshold` from `application.yml`, the frontend `CompactionDetail.dropThreshold` and the danger-level styling in the composer;
- Removed the now meaningless `ContextBuilderTrimTest`; compaction / guard / display responsibilities stay as before.

### 🖥 Display-side tool clipping matched to the model side

- **Backend structured event**: `ToolLoopManager.clipForEvent` switches from "keep head and tail, omit the middle" to "keep head, drop tail + original/shown/remaining char counts", preserving only the trailing `[TOOL_RESULT]` diff block and `---TASK_JSON---` task block intact;
- **Frontend tool card**: `clipToolDetail` follows the same head-only rule (8000 backend / 4000 frontend), so "middle omitted" no longer appears;
- New `ToolLoopManagerClipTest` guard.

### 🐛 UX fixes

- **Broken attachment thumbnails after sending images** (reproducible on Alibaba Bailian and others): switching / creating a conversation now only revokes local preview URLs not referenced by any message (`releaseUnusedLocalPreviews`); a failed thumbnail load falls back to the server preview and then to a placeholder icon (`ChatMessage.vue`);
- **Over-long skill / collaboration pills hard-cut**: `.cc-skill-hit` / `.cc-proc` / `.cc-collabpop__name` now wrap and drop the fixed pixel width; sub-agent and delegation summary pills are fixed too;
- **Onboarding stepper half-hidden under the desktop shell's 32px title bar**: `onboarding.css` shifts the whole layer down 32px under the desktop shell and changes the page height to `100%` so the bottom is not clipped;
- **Light theme too bright**: second darkening pass in `tokens.css` (app background `#E4E7EE`, cards `#F3F5F9`, sub-surfaces `#E9ECF3`, borders and text deepened further to keep small-text contrast AA).

### 📚 Documentation

- Updated `docs/domains/chat.md` / `chat_EN.md`, `conversation.md` / `_EN`, `tool.md` / `_EN`: anchor + delta metering, persisted-surface snapshot and request-header fingerprint, fallback branch, display clipping semantics;
- All version headers now dated `2026-12-17` (no documentation files added or removed).

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `electron/package.json` (version plus `code-craft-5.1.1.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 36 files / 42 lines (46 version tokens): `README.md`/`README_EN.md` badges (1 line, 2 tokens each), `BUILD_AND_RUN.md`/`BUILD_AND_RUN_EN.md` (3 lines, 4 tokens each), version headers in `docs/ARCHITECTURE.md`/`_EN`, `docs/FAQ.md`/`_EN`, `docs/RELEASE_CHECKLIST.md`/`_EN` (6 lines), the 26 `docs/domains/` headers, and the two `SERVER_VERSION` example lines in `docs/domains/ops.md`/`ops_EN.md`; every header with `更新 / Updated` now carries the `2026-12-17` date.
- Deliberately excluded: lockfile dependency versions (e.g. `ora`, `commander` with `^5.1.0`), historical CHANGELOG entries, and the historical comment in `BailianClient`.

### 🗄 Database changes

- `llm_token_usage` gains three columns: `prompt_raw_tokens` (request-side raw paired with the anchor), `prompt_base_raw` (persisted-surface raw for the display side), `prompt_envelope_digest` (request-header fingerprint). Both the table definition and legacy-database `ALTER` migration are in `schema.sql` (H2 `IF NOT EXISTS` plus MySQL-compatible statements). NULL historical rows degrade gracefully to the previous behaviour (no fingerprint check, full raw as the display base).

### ⬆️ Upgrade notes

- No manual DB work: columns are added at startup; old conversations re-anchor on their next real request.
- With compaction disabled (`deepseek.compaction.enabled=false`) there is no sliding-window dropping at all.
- Tool-card display now keeps the head only (plus the trailing `[TOOL_RESULT]` / `---TASK_JSON---` blocks); the full result still follows the model-side unified truncation with the read-back tool.
- Frontend static assets changed — repackage or restart the desktop app to pick it up.

---

## [5.1.0] - 2026-12-16

> **Minor release: full context injection + unified tool-result truncation & paging + window-level desktop control + onboarding & appearance upgrades + documentation overhaul**:
> One feature commit since v5.0.0 (`7a92caf`, 150 files, +10995/-2868), plus this documentation rebuild and the version sync.
> The backend drops the whole "context mode" concept — historical reasoning and tool results are always passed through intact; token estimation converges on "raw (CL100K, including tools) × provider calibration ratio";
> tool-result truncation converges on "one gate + keep head / drop tail + raw archive + `read_tool_result` paging";
> a new `agent_config_manager` tool lets the model manage agent configs; desktop control gains a window-level abstraction (enumeration / focus / window-level screenshots / background posting);
> the frontend adds an onboarding flow, seven Chinese handwriting fonts and themes, and background video support; documentation is rebuilt too: `docs/` loses 20 stale files and gains bilingual detail docs for all 13 domains (26 files), with the dependency matrix moved from docs into code.
> Backend test cases grew 416 → 503, all green; the module-boundary guard stays strict with zero violations.

### 🧠 Full context injection and token estimation

- **Context mode removed entirely**: the `full` / `balanced` / `compact` modes are gone; historical reasoning and tool results are passed through verbatim; request parameters (`ChatRequest`), `sys_config`, endpoint parameters and frontend toggles were cleaned up together, `ContextMode` / `ContextModeTracker` deleted, and `ContextBuilder` slimmed by ~190 lines.
- **Pass-through rules**: `ReasoningPassback` / `OutboundMessageNormalizer` simplified for the new mode — no more mode-based trimming of historical reasoning.
- **Token estimation unified as "raw (CL100K, including tools) × provider calibration ratio"**: `TokenEstimator` learns per-provider character factors from real usage; the 0.425 character-based fallback is removed (`TokenEstimatorCharFactorTest`).
- **More accurate usage persistence**: streaming responses no longer cancel the upstream early with `takeWhile`, so usage frames land in the database completely; the context display prefers the latest real `prompt_tokens`.
- **Prefix-cache guard**: the "legitimate change" flag in `ContextFingerprint` is consumed once, so one change cannot keep being treated as legitimate and repeatedly break the cache.

### 🧰 Unified tool-result truncation and paging

- **One gate**: `ToolResultBudget` is rebuilt as the single exit — keep the head, drop the tail, show remaining-char count, and reference the archived original; all per-tool whole-body truncation is removed (`FileReadEngine` / `FileOutputFormatter`, `WordDocService` / `ExcelDocService`, `WebFetchTool`, `HttpRequestTool`, `CommandTool`, `GitQueryTool` and others, about 12 tools).
- **Raw archive**: new `tool_result_raw` table plus `ToolResultRaw` entity / `ToolResultRawMapper` / `ToolResultRawService`; truncated originals are stored in full, keyed by `(conversation_id, tool_call_id)` where the truncation hint's `result_id` is the `tool_call_id`; deleted with the conversation (`ConversationServiceImpl` updated).
- **`read_tool_result` tool**: pages through the archived original by `result_id` (`ReadToolResultTool`, 149 lines, with a 224-line test).
- **Default tool group gains `read_tool_result`** (`deepseek.tool-groups` in `application.yml`) — otherwise truncation hints would be dead ends; guarded by the new `DefaultToolGroupTest`.

### 🤖 Model-managed agents and tool-set refresh

- **New `agent_config_manager` tool** (`AgentConfigManagerTool`, 449 lines): the model can inspect and create/update/delete agent configs; 332-line test included.
- **Tool set refreshed stably every loop iteration**: `ToolLoopManager` re-resolves available tools each iteration; `ToolSetMerge` (+92 lines) keeps the old order and appends new tools at the end to preserve prefix caching; `AgentToolSetResolver` extracts the resolution logic with its own test.

### 🖥 Window-level desktop control

- **Window abstraction**: new `DesktopWindowTool` (`windows` / `focus_window`) with `DesktopWindow` / `DesktopWindowEnumerator` / `DesktopWindowFocuser` / `DesktopWindowRegistry` / `DesktopWindowBaseline`; new PowerShell scripts `win-list.ps1` / `win-focus.ps1` / `win-post.ps1`.
- **Window-level screenshots and coordinate-baseline validation**: `CaptureContext` / `DesktopControlTool` / `ScreenCaptureTool` capture by window and validate coordinates against the window baseline before clicking (`DesktopWindowBaselineTest`).
- **Background posting (PostMessage)**: new `DesktopBackgroundInput` (168 lines) delivers input to a window without stealing focus.
- **Resident UIA script process**: new `UiaScriptRunner` + `uia-worker.ps1` (reuse one resident process instead of spawning PowerShell per call) and a rewritten `uia-dump.ps1` (277 lines); element lists now support tree indentation and text values (`DetectedElement` / `UiaElementDetector` / `DeskElementObservationTest`).
- **Fix**: the resident UIA process never consumed its error stream (a full pipe would hang) — stderr is now consumed.

### 🎨 Onboarding and appearance upgrades

- **Onboarding page** (runs once after install): new `OnboardingView.vue` (420 lines) / `useOnboardingGuide.ts` (770 lines) / `onboarding.css` (840 lines) / `utils/onboarding.ts`; `installer.nsh` plus `electron/main.js` / `preload.js` coordinate the one-time first launch.
- **Fonts and themes**: seven Chinese handwriting fonts (liujianmaocao / longcang / mashanzheng / wenkai / xiaolai / zcoolkuaile / zhimangxing) in `frontend-v3/assets/fonts/`, plus `utils/fonts.ts`, `utils/themes.ts` (+292 lines), `tokens.css` (+536 lines) and `app.css` adjustments.
- **Background video support**: `AppearanceController` / `BackgroundStore` accept mp4 / webm (video ≤ 500MB, image ≤ 10MB) and the image type whitelist matches the backend; `AppearanceView` / `useAppearancePage` / `utils/appearance.ts` synced, covered by `AppearanceControllerTest` and `BackgroundStoreTest`.
- **Document attachments now go through the file-asset channel**: `ChatAttachmentTool`, `ConversationController` / `ConversationServiceImpl`, and the frontend `api/conversation.ts` and composer updated.

### 🐞 Fixes

- Default tool group was missing `read_tool_result` (truncation hints could not be resumed) — fixed and tested.
- Resident UIA process error stream unconsumed (pipe-full hang) — fixed.
- Background image type whitelist mismatched between frontend and backend — aligned.
- Context fingerprint "legitimate change" flag could be consumed repeatedly — now one-shot.
- Anthropic / Bailian clients adapted to the full pass-through rule (`AnthropicClient`, `BailianClient`, `AbstractLLMClient`).

### 📚 Documentation overhaul

- **Root docs rewritten**: `README.md` / `README_EN.md` and `BUILD_AND_RUN.md` / `BUILD_AND_RUN_EN.md` rewritten against the current code (build pipeline, ports, default account, directory listing, doc index).
- **`docs/` streamlined**: 20 stale or inaccurate documents removed (`MODULE_BOUNDARIES`, `CONTEXT_SYSTEM`, `TOOL_SYSTEM` pair, `LLM_PROVIDER_SYSTEM` pair, `MCP_SYSTEM`, `P2P_SYSTEM` pair, `SNAPSHOT_SYSTEM` pair, `DEEPSEEK_SERVICE_IMPL` pair, `DEV_QUICKREF` pair, `ARCHITECTURE_REVIEW`, `AGENT_INVOKE_DESIGN`, `LESSON_GROWTH_OPTIMIZATION`, `REVIEW_P3_ROUND3`, `WEB_FETCH_RESEARCH`).
- **Three main docs rewritten**: `docs/ARCHITECTURE(_EN)` (panorama + flows, ten sections), `docs/FAQ(_EN)` (7 categories / 26 entries covering default account, 7200s tokens, 60s codes, compaction watermarks 70-85-95%, three-tier tool permission, snapshot quota, P2P port and connection-string prefix), `docs/RELEASE_CHECKLIST(_EN)` (release only: tag-driven CI vs local build, `sync-version` scope, CHANGELOG format, three-platform CI, SemVer table).
- **13 domains of bilingual detail docs (26 files)**: `docs/domains/` now covers chat, conversation, agent, llm, cost, tool, workspace, git, asset, datasource, knowledge, ops and p2p, each with a Chinese and an English file using the same 8-section template (positioning / package layout / HTTP API / key flows / tables & config / dependencies / tests / change notes).
- **Dependency matrix moved into code**: `src/test/java/.../architecture/ModuleDependencyMatrix.java` is now the single source of truth; `ModuleBoundaryTest` reads the code matrix for rule R6 and drops the doc parser and consistency tests; `docs/MODULE_BOUNDARIES.md` deleted accordingly (~100 lines of test code removed).
- `README(_EN)` doc index and the `docs/ARCHITECTURE(_EN)` doc list synced; `AGENTS.md` dead links and outdated wording fixed (local file, not tracked).

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `electron/package.json` (version plus `code-craft-5.1.0.jar`), `electron/package-lock.json` (first 2 header entries), `frontend-v3/package.json`, `frontend-v3/package-lock.json` (first 2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 36 files / 42 places: the `README(_EN)` badge line (4 version tokens), 3 places each in `BUILD_AND_RUN(_EN)`, version headers of `docs/ARCHITECTURE(_EN)` / `FAQ(_EN)` / `RELEASE_CHECKLIST(_EN)`, version headers of the 26 domain docs, and the `SERVER_VERSION` example in `docs/domains/ops(_EN)`.
- Release date is 2026-12-16, so no doc-header dates needed changing.
- Dependency versions, lockfile dependency entries, historical CHANGELOG entries and the historical notes in `BailianClient` / `BailianAdapterTest` mentioning "the 5.0.0 misunderstanding" were left untouched.

### 🗄 Database schema changes

- **New table `tool_result_raw`** (raw tool-result archive): `id`, `conversation_id` (FK → `conversation(id)` `ON DELETE CASCADE`), `tool_call_id`, `tool_name`, `content LONGTEXT`, `total_chars`, `created_at`; index `idx_tool_result_raw_conv_tc (conversation_id, tool_call_id)`.
- `schema.sql` uses `CREATE TABLE IF NOT EXISTS`, so existing databases create the table automatically on startup — no manual migration.

### ⬆️ Upgrade notes

- Install over the previous version; `tool_result_raw` is created automatically on startup.
- Context mode is gone: previously stored mode settings no longer take effect (ignored), and historical reasoning and tool results are always passed through.
- If you customised tool groups, make sure `read_tool_result` is included (the default group already is).
- The frontend bundle is rebuilt into the jar; new desktop script resources ship with the installer.

---

## [5.0.0] - 2026-12-16

> **Major release: domain-architecture refactor wrap-up + Alibaba Bailian adapter rewrite + compaction timeout fix**:
> 45 commits since v4.8.7. The backend finishes its domain-first structural refactor (batches 7a–20): domain-first package layout, interfaces and implementations split, all SQL moved to XML, startup DDL consolidated into `schema.sql`, field injection eliminated, and the module-boundary guard enabled strictly in the build (`mvn test` fails on unexempted violations).
> On the feature side: the Qwen adapter is rewritten as the Alibaba Bailian adapter (`BailianClient`), covering Token Plan / pay-as-you-go / Coding Plan and third-party models hosted on Bailian, with a new `BailianToolsApiClient` for built-in web search and web fetch; fixes the 45-second context-compaction timeout on Bailian Token Plan and the empty-default-model issue; plus two chat UI fixes (failed count in the tool summary row, batch edits mislabeled as "创建文件" in the thinking panel).

### 🏗 Architecture refactor wrap-up (batches 7a–20)

- **llm domain (7a/7b)**: 33 files sorted into `llm/service`, `llm/support`, `llm/profile`; 6 annotated SQL statements moved to XML; `ModelListService` / `ProviderBalanceService` / `ProviderCapabilityService` split into interfaces + impl; `ProviderRateLimiter` moved under `llm/support`.
- **conversation domain (8a/8b)**: conversation mappers, entities and `MessageRole` moved in; 38 annotated SQL statements moved to XML; new conversation query facade (`getById` / `createConversation` / `getMessageById`) adopted by 8 callers.
- **workspace domain (9a/9b)**: 9 files moved in; `CodeFormatService` / `CodeIndexService` / `FimService` / `ProjectBuildService` / `SnapshotService` split into interfaces + impl.
- **agent domain (10a–10d)**: 13 services / 3 mappers / 11 models moved in; 24 annotated SQL statements moved to XML; 56 behaviour guard tests added for five untested classes; `AgentForkManager` split (`SubAgentPromptBuilder` / `SubAgentFileChangeExtractor` / `SubAgentCompletionJudge` / `SubAgentToolRunner` / `SubAgentApprovalWaiter`); `AgentInvokeServiceImpl` split off `InvokeRecordRegistry` / `InvokeMessageQuery` / `InvokeResultPacker`.
- **ops domain (11a–11d)**: 33 files moved in, 46 annotated SQL statements moved to 7 XML files; mcp package (3 client + 4 server) merged into `ops/mcp`; `McpServerService` / `DataTransferService` interface-ised; first 4 main self-checks converted to JUnit.
- **chat engine (12a–12d)**: 15 classes moved into `chat`, 38 cross-domain mapper calls routed through the `ConversationService` facade; 15 guard tests in `DeepSeekServiceImplBehaviorTest`; hub split in four steps (`ChatPromptFragments`, `ChatRequestFields`, `ChatResultParsing`), `handleStreamingPhase` shrunk from 1186 to 459 lines.
- **p2p domain (13)**: 41 annotated SQL statements moved to 4 XML files; naming aligned (`P2pCrypto` / `P2pTlsManager` / `ConnectionStringUtil`); `ModuleBoundaryAllowlist` cleared to zero.
- **Wrap-up (14–20)**: top-level mapper/service/projectcontext/scheduler packages removed and single-domain models sunk into their domains; cross-domain contracts cleared (global `model/` removed, cross-domain calls use facade parameters); `UserInitializer` moved to `ops/support`; resources moved per domain (`tool/browser`, `tool/desktop`, `config/pricing`), three duplicated `ensureScriptFile` helpers merged into `EmbeddedScript` + `ResourceAssetContractTest`; startup DDL/ALTER/seeds consolidated into `schema.sql` (zero DDL left in Java and P2P mapper XML; schema.sql grows ~180 lines); module-boundary guard now parses the `MODULE_BOUNDARIES.md` matrix (R1–R6) and is strict by default (`-Dmodule.boundary.strict=false` reverts to report mode); 21 production files switched to constructor injection — field injection is now zero.
- Test cases grew from 382 to 416, all green; zero unexempted boundary violations in strict mode.

### 🤖 Alibaba Bailian adapter

- **Full rewrite**: removed `QwenClient` / `QwenAdapterTest`, added `BailianClient` / `BailianAdapterTest`; primary template name `bailian`, keeping `qwen` / `dashscope` / `tongyi` as legacy aliases (existing configs keep working).
- **Endpoints**: Token Plan, pay-as-you-go (including regional workspace domains), Coding Plan and the Qwen AI platform endpoints; models are no longer restricted by vendor (Qwen series plus Bailian-hosted DeepSeek, GLM, Kimi).
- **Vision list**: allows Bailian-hosted DeepSeek vision models (`deepseek-v4.1-flash` and 1017 / 1214 snapshots); text-only models remain blocked.
- **Built-in search/fetch**: new `BailianToolsApiClient` integrates `web_search` / `web_extractor` through the official Responses API, wired into `SearchTool` / `OfficialApiChannel` / `WebFetchTool`.
- **Thinking & passback**: non-stream requests force `enable_thinking=false` (fixes the compaction timeout); streaming sends `enable_thinking` / `thinking_budget` / `reasoning_effort` by mode; outbound requests strip `reasoning_content` per model (except `preserve_thinking` models qwen4-max / qwen3.8-max / qwen3.8-flash, which pass it back intact).
- **Capability & balance accounting**: Token Plan / Coding Plan are treated as subscription plans (no cost estimate); balance query returns "not supported" for these endpoints.
- **Frontend fallback**: `provider-capability.ts` / `ProviderEditDrawer` / `ProviderListView` synced.
- **Compaction timeout**: Bailian hybrid-thinking models (deepseek-v4.1-flash / deepseek-v4-pro etc.) think by default; a non-stream compaction request without the off switch first thinks for tens of thousands of tokens, blowing the 45-second timeout — the 4.8.7 openai-compatible channel hit the same issue because the common contract sends no vendor parameters. The Bailian adapter now forces thinking off for non-stream calls; probes confirmed that omitting `enable_thinking` returns `reasoning_content` while `enable_thinking=false` or `reasoning_effort=none` yields none.
- **Default-model fallback**: when a Provider's `defaultModel` is empty, `getDefaultModel` falls back to the first model in its model list (otherwise compaction would send an empty model and get a 400 from Bailian).

### 🛠 Fixes & UX

- The collapsed tool-call summary row no longer shows the "N failed" suffix (per-tool cards still show the failed state).
- Thinking-panel tool summaries: `file_writer` batch edits (edits array) are recognised as "编辑文件" with a per-edit diff instead of being mislabelled as "创建文件" with an empty code block; the write branch only checks file existence when a project root is explicitly set, otherwise uses the neutral "写入文件".

### 📝 Docs

- Chinese/English docs updated in pairs (version headers and notes for LLM_PROVIDER_SYSTEM, ARCHITECTURE etc.).
- Added the "do not use the openai common-contract template for Bailian" note.

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `frontend-v3/package.json` and its lockfile (2 header entries), `electron/package.json` (version plus `code-craft-5.0.0.jar`) and its lockfile (2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 24 files / 37 places plus 15 document header dates (2026-12-10 → 2026-12-16).
- No dependency versions or historical CHANGELOG entries were touched.

### 🗄 Database changes

- No new database schema changes; startup DDL/ALTER/seeds are consolidated into `schema.sql` (batch 18), automatic migration for old databases unchanged.

### ⬆️ Upgrade notes

- Overwrite-install; no database migration needed.
- If you use an Alibaba Bailian Provider, switch its protocol template from `openai` (or the old `qwen`) to "阿里百炼（bailian）" — the old `qwen` alias still resolves to the Bailian adapter, while the `openai` template sends no thinking switch and compaction will keep timing out; also pick a default model / model list entry (an empty `defaultModel` fallback is now in place).
- Frontend and backend artefacts rebuilt; moved packages do not change REST paths or the SSE protocol.

---

## [4.8.7] - 2026-12-10

> **Three everyday annoyances cleared in one release: no visible progress while waiting on the AI, garbled text where a file preview should be, and a model list you had to hand-write as JSON.**
> Chat now shows real elapsed time and a live output rate, and both the conversation list and every AI reply carry a timestamp.
> The editor asks "can this be opened as text?" before loading a file, so binaries and oversized files get a readable explanation instead of a screen of mojibake.
> A provider's model list is now a tag-style input instead of a bare JSON textarea, and it can be pulled straight from the platform.
> Also corrects three capability/billing verdicts on Qwen Token Plan that were previously wrong.

### ⏱ Task timer and live output rate

- **Why the timer lives on the App layer**: ChatView is genuinely unmounted when the route changes, taking the start timestamp with it — leaving the page and coming back restarted the timer at zero (that measures page lifetime, not task duration). The start point now lives on App, so switching pages keeps counting; after a page refresh it is restored from the task table's creation time for that turn.
- **No longer a "whole-turn average"**: cumulative tokens ÷ cumulative duration is an average, so on a task running ten minutes the number barely moves and tells you nothing about the current speed. Replaced with a 3-second sliding window that keeps only in-window delta samples.
- **Tool waiting is excluded from the denominator**: a gap over 2.5 seconds between two frames does not count toward the denominator (that is tool execution / waiting on the API), while its tokens still count — output on both sides of a gap was genuinely generated. After 2.5 seconds of silence the rate is cleared, so users do not stare at a frozen number assuming the model is still producing.
- **One shared measurement**: token estimation reuses the same helper as message usage and context statistics instead of inventing a second formula; both reasoning and answer text count.
- Rendered as small accent-coloured text after the elapsed time (e.g. `42.3 tok/s`), with tabular-nums so 9.8 → 10.2 does not shift neighbouring elements.

### 🗂 Conversation list and message completion time

- **Last-activity time is always visible**: today `10:12`, within 30 days `5d`, older `Dec 4`, with the year when it crosses into another year. Always visible rather than hover-only — "which conversation was I just in" is the first thing people scan for.
- **Fixed a dropped field**: the time-grouping helper was supposed to only bucket conversations, but the old implementation silently dropped the timestamp, so rows could never show it.
- **AI reply completion time sits at the far right of the footer**: one reply can be assembled from several assistant and tool messages, and the real finish moment belongs to the last one — so the timestamp refreshes on each arriving message. It is only written on the first finalisation, because the finish path can run twice during stream resumption and would keep pushing the time later.
- User messages and system hints carry no timestamp — they have no "completion" concept. The IDE sidebar uses the same rules, since two layouts should not disagree about when a conversation happened.

### 📂 Inspect a file before opening it as text

- **Root cause**: the read endpoint decoded the entire byte array with a guessed charset, so binaries came out as mojibake (an xlsx rendered as `PK` / `docProps` / `xl/worksheets` fragments) — unusable, and it wasted a full copy of memory plus JSON payload.
- **The decision order is deliberate**: ① existence → ② extension (Office / image / archive / executable / media / PDF, decidable without touching the disk) → ③ size → ④ byte sniffing. Extension comes before size so a 20 MB xlsx is reported as "this is an Excel document" rather than "file too large", which would tell the user nothing useful.
- **8 MB text ceiling**: beyond that it is no longer "take a quick look at a file" but pulling the whole thing into memory, serialising it to JSON and keeping three copies in the editor — a few hundred MB of logs is enough to stall both the backend heap and the renderer.
- **UTF-16 must be recognised by BOM first**: UTF-16 text has a NUL in every other byte, so NUL-ratio binary detection inevitably misfiles it. A BOM is an explicit declaration of text and must be exempted, otherwise perfectly valid Chinese UTF-16 files are rejected by the editor.
- **The raw-byte channel is deliberately not guarded**: image and PDF preview need binary data, so only the "open as text" entry point is restricted. The read method also re-checks, covering direct callers such as tab previews and search-result previews.
- **Path resolution consolidated**: the "relative paths resolve against the working directory" rule was copy-pasted across read-text / read-bytes / write-file; now one helper guarantees the same argument points at the same file in all three.
- The frontend asks the new endpoint for the same verdict before opening, and shows a placeholder with two exits ("open with default app", "reveal in folder") instead of dumping mojibake into the editor.

### 🎯 Qwen Token Plan capability and billing verdicts

- **Vision detection switched to an exact model allow-list**: the official capability table lists `qwen4-max`, `qwen3.8-max`, `qwen3.8-flash` and `qwen3.6-flash` as vision-capable, but none of them carry vl/omni in the name and `qwen3.8-max` lacks even plus — keyword matching alone classified them all as text-only and blocked image attachments. Adding max/flash as keywords is equally wrong: `qwen3.7-max` and Bailian's `qwen-max` really are text-only, and loosening this reopens the old "UI says images are supported, they get silently dropped" trap.
- **Evaluation order**: exclusions → exact model list → keywords → fallback. The list matches by prefix, so snapshot variants such as `qwen3.8-max-0902` are covered.
- **Billing mode is keyed on the domain**: Token Plan is a Credits subscription (quota resets monthly, hard-blocks when exhausted) with no "per-million-token" unit price. Computing an amount from a unit price yields a number unrelated to the real charge, so it is marked as quota-based and never estimates money; the same adapter pointed at a pay-as-you-go endpoint still bills by token.
- **Balance lookup is short-circuited**: Token Plan is a Qwen AI platform subscription and is not part of Alibaba Cloud billing, so the Alibaba Cloud account balance shown after entering AK/SK would be mistaken for remaining plan quota. Requests to that domain now return "not supported", with a boundary check so `fakeqianwenaiapi.com` does not match.
- The frontend capability checker keeps the same model list; both sides must change together.

### 🔌 Model list: fetch from the platform, enter as tags

- **New fetch capability on the backend**: three protocol families — OpenAI style `GET /models`, Anthropic style `GET /v1/models` (protocol-version header required) and Ollama `GET /api/tags`. Platforms without a public endpoint (Volcengine Ark, MiniMax) explicitly say "no public endpoint, please fill in manually" instead of pretending to succeed.
- **Endpoints are probed, not hardcoded**: try `/models` first and only fall through to `/v1/models` on 404/405; a 401 or timeout fails immediately — a different path will not fix a bad key and retrying only wastes the user's time.
- **The chat connection cache is not reused**: that cache is keyed by provider code, so probing with an unsaved address and key would poison subsequent chat requests; each probe builds its own short-lived connection.
- **Masked keys handled**: when editing an existing provider the form holds `****`, and the backend falls back to the real stored key.
- **Tag-style input replaces the bare textarea**: the model list used to require hand-writing `["a","b"]`. Typing a name and pressing Enter now creates a tag, and comma / semicolon do the same; pasting a multi-line or comma-separated list splits it into tags automatically; the × on a tag removes it, and Backspace in an empty field removes the last one.
- **Legacy hand-written values still load**: the reader parses JSON first and falls back to splitting on newlines / commas / semicolons, so old values such as `gpt-4o, gpt-4o-mini` — or JSON missing half a bracket — are recovered instead of showing empty and being silently wiped on the next save.
- **Pending input is committed before saving**: a name typed but not confirmed with Enter is swept into the list on save rather than being lost.
- **Timeouts aligned**: 8 seconds per candidate path on the backend and 30 seconds for this specific request on the frontend, so two 10-second paths cannot hit the default 15-second frontend timeout and turn a precise "authentication failed" into "request timed out".

### 🐞 Fixes found during self-review

- **The Ollama path never worked**: the path resolver only had branches for the two OpenAI-style paths, so the `/api/tags` passed in for Ollama matched nothing and was silently discarded — the request always went to `/models` then `/v1/models`, and every local Ollama reported "no model-list endpoint at this address". Compilation, type checking, startup and routing were all green; only clicking the button exposed it.
- **Stale candidates when switching providers**: after fetching once, opening a different provider still showed the previous list, making it easy to save platform A's models onto platform B. The list is now cleared every time the drawer opens.
- **Clicking a candidate could wipe hand-written content**: when parsing produced an empty array, clicking a tag wrote back "empty array + this one model" and destroyed whatever the user had typed. Format is now validated before selection.
- **Drawer white-screen hazard**: the reset logic must live in its own watcher rather than being folded into the immediately-executed form-filling watcher — the new refs are declared below it, and referencing them there throws a temporal-dead-zone error that surfaces as a blank drawer while compiling and type checking stay clean.

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `frontend-v3/package.json` and its lockfile (2 header entries), `electron/package.json` (version plus `code-craft-4.8.7.jar`) and its lockfile (2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 24 files / 52 places: bilingual README badges, 15 document headers (version plus updated date), packaging command and artefact examples (`DEV_QUICKREF`, `RELEASE_CHECKLIST`, `BUILD_AND_RUN` in both languages), FAQ sample.
- Dependency versions (Spring Boot parent, PDFBox, `plist` in the electron lockfile, etc.) and historical changelog entries are untouched.

### ⬆️ Upgrade notes

- **No database schema change**; a straight overwrite install is fine.
- The backend adds three endpoints (`GET /api/llm-providers/{code}/models`, `POST /api/llm-providers/models/probe`, `GET /api/project/inspect`), so **a backend restart is required**; the frontend bundle has been rebuilt into `src/main/resources/v3-static`.
- The stored format of the model list is unchanged (still a JSON array string); providers with hand-written values simply show them as tags once opened, with no migration needed.

## [4.8.6] - 2026-12-08

> **Post-release self-audit fixes**: a full audit of the ten commits shipped between v4.8.1 and v4.8.5 (concurrency, lifecycle, observability, release sync) surfaced seven issues that compile fine but behave wrong.
> The two that matter most: switching sessions no longer kills a running shell, and the interrupted-fragment guard now really keeps a single row.
> Also fills in six documentation version headers that v4.8.5 missed.

### 🖥️ Terminal: switching sessions no longer kills running commands

- **Root cause**: v4.8.1 promised that only the tab's × ends a session, but the working-directory watcher unconditionally restarted the PTY and killed it — switching to a session with a different directory killed the user's running build.
- **Fix**: queue it instead — while a shell is alive we only record the pending directory and print a hint; the shell is reopened in the new directory after the user exits. Already-exited shells and simple mode just update the directory.
- **Concurrency**: a starting flag prevents two PTYs from being spawned when the directory changes twice in a row (the old code overwrote the handle and left an orphan shell).

### 🩹 Interrupted fragments: the guard now covers the outermost layer

- **Root cause**: the v4.8.5 guard was added **after** the per-iteration request copy was made, so the outermost layer never saw the key — inner layers shared one guard while the outermost still persisted its own row (2 rows per interrupt, still reversed).
- **Fix**: put the guard into the original request before creating the copy; every layer, including the outermost, now shares one AtomicBoolean.

### 🖼️ Sub-agent detail page: three streaming cleanups

- **Duplicate rendering**: live deltas and the history snapshot are two views of the same reply; the old code appended a separate bubble and showed everything twice. Live content now replaces that bubble when it already contains it, keeping its tool cards.
- **Stuck on generating**: the marker was only cleared when the reload succeeded; a network blip left it forever. Now liveMsg, buffers and the 150ms timer are cleared unconditionally.
- **State bleed between agents**: switching sub-agents within the same route did not re-initialize. Added a route watcher that stops the stream and rebuilds state.

### 🔌 Sub-agent event stream: close on finish, no dropped frames

- **Sink leak**: complete/remove removed the entry without a tombstone, so any later subscription recreated a sink that never completes. Added a terminated set; later subscribers get an already-completed empty stream.
- **Concurrent drops**: sink emissions are not thread-safe; the main loop and callbacks could hit NON_SERIALIZED. Switched to emitNext + busyLooping (100ms cap, then drop that frame only).

### 💰 Delegate records and usage stats

- **Stuck in invoking**: two failure paths (synchronous dispatch error, task row never created) never persisted a terminal state. Both now write a FAILED terminal record with the reason.
- **Sub-agent tokens always empty**: the usage frame has no choices, and the old code returned early on empty choices. Usage is now parsed before the choices check.

### 🔍 Project-wide text search: budget to avoid hangs

- **Root cause**: only the hit count was bounded, so a keyword with zero matches walked the entire tree — picking a drive root meant minutes of blocking.
- **Fix**: an 8-second deadline plus a 20,000-file cap; whichever trips first returns partial results with a WARN.

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `frontend-v3/package.json` and its lockfile (2 header entries), `electron/package.json` (version + `code-craft-4.8.6.jar`) and its lockfile (2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 24 files / 37 places: README badges, architecture doc headers, packaging examples, FAQ sample — plus the six headers v4.8.5 missed.

### ⬆️ Upgrade notes

- **No database schema changes**; documentation edits are version labels only.
- Backend and frontend both changed; a normal overwrite install is enough. Terminal keep-alive, sub-agent detail and interrupted-fragment behaviour take effect after restarting the backend.

## [4.8.5] - 2026-12-08

> **Closing the loop on interrupted fragments and the sub-agent detail page**: two issues surfaced after 4.8.4 — when a run was interrupted (insufficient balance / manual stop), the chat history was rewritten as a string of reversed fragments; and the sub-agent detail page's live output remained visually detached from the main agent.
> This release collapses interrupted fragments to a single deepest-layer record that neither feeds context nor renders, and merges the detail page's live deltas into the message stream (the exact same render path as the main agent);
> it also adds a hard cap to command start readiness waits, plus tool-loop instrumentation and restored request-exit logging so a future stall is never silent.

### 🩹 Interrupted fragments no longer repeat in reverse order

- **Root cause**: the “persist partial reply on cancel/exception” hook added on 2026-12-07 sits on `doFinally`, and the tool loop is a recursively nested Flux — on interrupt, every unfinished layer fires (inner first, outer last), writing 10 fragments per interruption with ids in exactly reverse order (measured: 10 rows inside one second at 15:07:01); the UI sorts by id, producing “reversed + duplicated” history.
- **Fix**: a shared `AtomicBoolean` on `initialApiRequest` (all layer-local copies share the same instance) with `compareAndSet` lets only the deepest layer persist — its body is the only one never written before; the other 9 layers had already persisted their content before each tool call.
- **Type marker**: fragments are stored with `message_type=interrupted_partial`; `ContextBuilder` skips them when rebuilding context, and the frontend skips them in history rendering (half sentences are not rendered; tool result messages remain, so the execution trace is still reviewable).
- **Historical migration**: on startup, existing fragments are marked once by their fixed suffix (idempotent; only rows with an empty message_type), so the 10 stray rows in old conversations disappear after upgrade.

### 🖼️ Sub-agent detail page now streams exactly like the main agent

- **The standalone live-output panel is gone**: thinking/body deltas are appended directly to the last assistant message in the stream (`streaming` flag + `.cc-proc` collapsible thinking + markdown body) — the same render path as the main agent. The old detached panel sat below the history and was repeatedly reported as “not like the main agent”.
- **Task user bubble restored**: the backend's `full_messages` only stores assistant/tool entries and never the initial user message (the fork instruction), so the task was invisible on the detail page. The frontend now synthesizes a user bubble from the detail endpoint's `instructions`; nudge messages (“your last reply was truncated…”) are also user-role but are recognized and skipped.
- **Duplicate task block removed**: the page used to render both a grey task-description block and the user bubble, showing the same requirement twice; only the user bubble remains.
- **Unified thinking label**: the collapsible title switches from the default “思考过程” to “思考 N 字”, matching the main agent; multi-round reasoning is merged into one block instead of one “思考” chip per round.
- **Compaction elapsed time fixed**: `getCompactionDetail` now maps backend `elapsedSeconds` / `circuitRemainingSeconds` to the frontend's `elapsedSec` / `circuitRemainingSec`, fixing the panel's “已用 undefineds”.

### 🛠️ command start and tool-loop observability

- **Hard cap on readiness waits**: the fixed-delay branch of `waitForReady` used to `Thread.sleep(s*1000)` verbatim — a `wait_for` of 600/3000 genuinely slept that long. It is now clamped to 120 s (with an explicit note in the result when truncated) and startup taking over 90 s logs a WARN.
- **Tool-loop checkpoints**: INFO logs at postEvents start / after tool results are persisted / at iteration entry, so a “stalled after a tool finished” report can be narrowed to a stage.
- **Request-exit logging restored**: v4.8.3 downgraded “发起LLM请求” to debug, and the slow-request `[Perf]` line only fires when the first byte arrives — if it never does, the whole chain is silent. The request-exit INFO line is back (one per iteration).

### 🔢 Version synchronization

- Code side, 6 files / 9 places: `pom.xml`, `frontend-v3/package.json` and its lockfile (2 header entries), `electron/package.json` (version + `code-craft-4.8.5.jar`) and its lockfile (2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 23 files / 34 places: bilingual README badges, version headers of 11 architecture docs, packaging command examples, FAQ sample.

### ⬆️ Upgrade notes

- **No database schema changes**; the `interrupted_partial` migration runs automatically on startup (idempotent).
- Both backend and frontend changed; **an over-the-top install is enough**. The new sub-agent detail page and interrupted-fragment behavior take effect after upgrading.

## [4.8.4] - 2026-12-08

> **A UX patch for the sub-agent surfaces**: the five UI issues reported after 4.8.3 are fixed in one pass — the collaboration entry collapses from a row of tags into a single summary chip; the collaboration popover and both detail pages get proper dark-theme support (they previously used non-existent style variables, so dark mode fell back to white backgrounds and faint text); and the sub-agent live output is now rendered in layers — a collapsible thinking block plus markdown body — instead of one raw text blob.

### 🎨 Sub-agent UI fixes

- **Single collaboration entry**: when a turn dispatches multiple sub-agents / delegations, the message row shows one summary chip — `🤖 Collaboration: SubAgent N / Delegation M` (a single item shows its name) — and clicking still opens the full list. The previous `v-for` rendered one tag per item, which overflowed the row.
- **Dark theme (popover + both detail pages)**: the root cause was style rules using non-existent variables (`--bg-elevated` / `--border-1` / `--bg-hover`), which only hit white fallbacks. They now use the tokens.css semantic variables (`--card` / `--bg-sub` / `--border`); status colors move from hard-coded light backgrounds to `--accent` / `--ok` / `--danger`, and secondary text moves from `--text-3` to `--text-2` for contrast.
- **Layered live rendering**: on the sub-agent detail page, thinking is now a collapsible block (collapsed by default, showing only the character count) and the body uses the same `.cc-md` + `renderMarkdownLight` pipeline as normal chat bubbles. Previously both were dumped into `<pre>`, so tool-call descriptions and prose blurred together.
- **Collaboration chip feedback**: added `cursor: pointer` plus hover (inverted accent background, white text, 1px lift, shadow) and active states, fixing the “doesn’t look clickable” problem.

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `frontend-v3/package.json` and its lockfile (2 header entries), `electron/package.json` (version + `code-craft-4.8.4.jar`) and its lockfile (2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 23 files / 34 places: README badges (both languages), header version tags across 11 architecture docs, packaging command examples and the FAQ sample.

### ⬆️ Upgrade notes

- Frontend-only fixes plus version sync — **no backend or database changes**; an overwrite install is enough.
- Sub-agent behavior is unchanged from 4.8.3; no API or data semantics were modified.

## [4.8.3] - 2026-12-08

> **Sub-agent collaboration goes from “it runs” to “you can see it, follow it, and it no longer drops out”**: this release turns the full lifecycle of forked sub-agents and cross-agent delegations into first-class, reviewable citizens — live message streams while running, a dedicated detail page after they finish, and a permanent per-turn entry on the message row.
> It also removes the long-standing root cause behind “the task mysteriously aborted”: when the model writes invalid JSON parameters, the task is no longer declared dead — the error is fed back so the model can regenerate the parameters, and execution continues.
> Also included: Mistral provider support, a clear SSE idle-timeout notice, a no-connection guard for iteration confirmation, and several stability fixes.

### 🤖 Full observability for sub-agents and delegations

- **Domain package refactor**: `AgentForkManager`, `SubAgentContext`, the query service and the event types all moved into `service/subagent/`; `SubAgentController` now only handles protocol conversion, shrinking from 188 to 63 lines with no direct Mapper dependency.
- **Two new endpoints**: `GET /api/sub-agents/{agentId}/detail` (in-memory snapshot while running, database after completion) and `/messages` (system messages filtered, body truncated at 8000 chars) — late subscribers never lose history.
- **Delegation persistence**: new `agent_invoke_log` table, INSERT on start and UPDATE on terminal/timeout; after a page refresh or switching conversations you can still see who was delegated and what came back. The B-side session id and baseline message id are stored together, so the delegation detail page shows only this run’s output.
- **Permanent message-row entry**: shows `🤖 SubAgent: xxx` / `⇄ Delegation: xxx` on the same row as the skill-hit tag, with a status dot while running and no disappearance after completion; clicking opens the per-turn collaboration list first, then the detail page.
- **Realtime channel**: new `SubAgentStreamHub` (one event stream per agent, `replay(200)` for late subscribers) and `GET /api/sub-agents/{agentId}/stream` (fail-closed permission checks, 404 for conversations that are not yours); the detail page auto-subscribes while running, batches updates at 150ms, and switches back to persisted messages when the stream ends.
- **Frontend consolidation**: delegation heartbeats moved from `useSubAgentTracking` into `useDelegateTracking`; new `collaboration.ts` unifies the presentation model and status vocabulary for both fork and invoke items.

### 🩺 Tool-parameter self-healing: no more mysterious aborts

- **Root cause**: the model (observed with deepseek-flash) sometimes emits invalid JSON tool arguments, e.g. `{"ranges": 240-360}` without quotes; the old pipeline used “can it be parsed as JSON” as the completeness check, so a syntax error was misread as “stream incomplete”, the `[DONE]` handler took the abort path, and the whole tool-call round was discarded with a misleading “connection interrupted” notice.
- **Separated checks**: `ToolLoopManager` now exposes `checkToolCallsStatus` returning 7 states (complete / missing function / missing name / missing id / empty arguments / invalid JSON / nothing accumulated); `isToolCallsComplete` only accepts “complete”, so invalid JSON and genuine truncation are handled differently.
- **Automatic continuation**: the abort path no longer kills the task — invalid JSON sets `_finishReason=tool_args_invalid_json`, other incomplete states set `tool_args_incomplete`, and the outer continuation channel appends a “re-issue the tool call, quote string values” instruction and re-enters the tool loop with `iteration+1`; the model fixes its own parameters and the task continues. It shares the same retry channel as `length`/`empty` and is still bounded by `maxIterations`.
- **Better diagnostics**: logs now print `reason=<state>, finishReason, accumulated data`, plus the exact JSON parse error when invalid, so troubleshooting no longer points at the network.

### 🛡️ Stability fixes

- **Iteration confirmation without a connection**: before asking the user to continue/stop at the iteration limit, the backend checks whether a frontend SSE connection exists; if not, it stops immediately with a clear “task paused (iteration limit)” notice instead of waiting 5 minutes for a timeout.
- **SSE idle timeout**: 90s → 120s (8x the heartbeat interval); a notice is emitted before disconnecting (“idle timeout; the task may still be running in the background; refresh to reconnect”) instead of ending silently.
- **Deleting a conversation now cascades delegation records**: `deleteConversation` also clears `agent_invoke_log`, leaving no orphaned records.
- **Stuck live-stream guard on the sub-agent detail page**: if the subscription starts after the agent finished, the backend returns a stream that never completes; the frontend now aborts after 60 seconds without deltas and treats the run as finished.

### 🔌 Providers and logging

- **Mistral support**: new capability profile in `ProviderRegistry` (`template=mistral`, OpenAI protocol, reusing `OpenAIClient`); provider dropdown, auth headers and vision rules are inherited automatically. Configure baseUrl `https://api.mistral.ai/v1` and a model such as `mistral-large-latest`.
- **Hot-path log demotion**: `[Perf] LLM request` dropped to debug; TTFB logging is now sampled (info only when TTFB ≥ 5s / local prep ≥ 1s / network ≥ 5s), removing roughly 60 info lines from a 30-round task.
- **Anthropic / Ollama tool-call completion**: Anthropic request side maps `tool_calls`→`tool_use` and `tool`→`tool_result`, response side extracts `tool_use`, concatenates `input_json_delta` and maps `stop_reason`; Ollama parses `message.tool_calls` and assigns stable ids to calls without one.

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `frontend-v3/package.json` and its lockfile (2 header entries), `electron/package.json` (version + `code-craft-4.8.3.jar`) and its lockfile (2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 23 files / 34 places: README badges (both languages), header version tags across 11 architecture docs, packaging command examples and the FAQ sample.

### ⬆️ Upgrade notes

- Database: new `agent_invoke_log` table (created automatically at startup via `CREATE TABLE IF NOT EXISTS`); no breaking changes.
- Overwrite install is fine, but **the backend must be restarted** (the sub-agent realtime channel and new endpoints live there).
- Sub-agent entries are additive; existing chat, tool-loop and delegation semantics are unchanged.

## [4.8.1] - 2026-12-08

> **Everyday polish for the editor and the terminal**: this release smooths out the friction you hit most
> often — the terminal goes from “only one, and closing the panel kills it” to multi-instance with the
> session surviving panel collapse; the editor gains rule-based bracket/tag completion, double-Shift global
> search, and live refresh when a file changes outside (AI edits land in the editor by themselves);
> the Git branch panel now lists local and remote branches together with one-click checkout;
> plus fixes for invisible search highlights in dark mode, a hidden target folder, and an oversized
> save confirmation.

### ✨ New: multiple terminals with persistent sessions

- **Session decoupled from view**: a new session pool (`composables/terminals.ts`) owns the xterm instance, its host node and the PTY process; the component only mounts or detaches it. Collapsing the drawer, switching drawer tabs, minimizing the terminal panel, or switching workspace tabs merely detaches the view — a running build keeps running. Only the × on a terminal tab actually ends a session.
- **Several terminals per location**: a tab strip (new + per-terminal close) is added above the terminal panel, shared by the chat drawer, the bottom of code view, and workspace terminal tabs. Command history is still shared across terminals, but the recall cursor is per-session (two terminals used to leak their positions into each other).
- **Fewer destructive entry points**: the “close all terminals” button in the code-view panel header is gone — it looked almost identical to “collapse” while its cost was killing running commands. The header keeps only the two harmless actions (collapse / maximize).
- **Cross-location hint**: the three locations keep separate sessions (one terminal screen can only be attached to a single parent node), so the empty state now says “N terminals still running elsewhere” instead of leaving you thinking they were closed.

### ✨ New: rule-based completion and global search in the editor

- **Bracket / quote pairing**: built on CodeMirror's official `closeBrackets` — typing `(` `[` `{` `"` `'` inserts the closing pair with the cursor in between; typing a closer in front of an existing one just moves the cursor; backspace inside an empty pair removes both; nothing is inserted inside strings or comments. Vue's `{{ }}` comes for free by typing two `{`.
- **HTML / Vue tag closing**: typing `<div>` adds `</div>`, deleting the opening tag deletes the closing one (`autoCloseTags`, HTML-family syntax only).
- **Double-Shift global search**: a new panel searches file names and file contents at once, grouped into “Files” and “Text matches”; text hits jump straight to the line. Backend adds `/api/project/search-text` (line-by-line matching, encoding auto-detection, skips binary files and anything over 2 MB, capped at 500 hits).
- **Layered search highlighting**: ordinary hits now use a stronger warning tint plus an outline (dark mode previously sat at 16% alpha and was barely visible), the current hit is highlighted in the accent color, and other occurrences of the selected text use the same accent family instead of the editor default green.

### ✨ New: live refresh when a file changes outside the editor

- **The editor keeps up with AI edits**: every 2 seconds the file's size and mtime are compared (a single stat, no read). With no unsaved edits the file reloads silently; with unsaved edits a banner appears and the user decides whether to reload or ignore.
- **Reload keeps your editing context**: a silent reload never enters the loading state (which would unmount and rebuild the editor, losing the cursor and the undo stack); if you start typing during the read, the reload is abandoned and turned into the banner — your keystrokes are never overwritten.
- **Hidden tabs do not poll**: only the file tab currently on screen polls, so a dozen open files do not multiply the requests.

### ✨ New: Git remote branches

- **Local and remote groups**: remote branches show the full `origin/xxx` and whether a local branch of the same name exists — the button is “Switch” when it does, “Fetch to local” (create a tracking branch and switch) when it does not, and the current one is just labelled “current”.
- **Parsing stays on the server**: both the remote name and the branch name may contain slashes (`origin/feat/x`), so splitting on the first slash happens in one place and all three views share the result; `origin/HEAD ->` symbolic refs are skipped; names starting with `-` are rejected (otherwise the endpoint becomes a channel for arbitrary git options).
- Remote list is capped at 260px with its own scroll, so dozens of remote branches no longer push the tag/history sections off screen.
- **Select-all in the change list**: the file list header gains a select-all checkbox (showing the staged count when partially selected) that applies to the currently filtered files and is equivalent to ticking each row; it is deliberately kept separate from “Stage all” at the top, which ignores the filter and includes untracked files.

### 🎨 Style: chat outline redesign

- **From a round button to a tick rail**: collapsed state is a centered column of short ticks (one per turn, the current one longer and accent-colored); hovering expands a floating card, scrolling up inside loads earlier turns (10 by default), and a progress line at the bottom shows your position.
- **No longer covers other panels**: it is positioned against the chat column (so an open workspace does not get covered), sits between the “back to latest” button and the drawer mask in stacking order, and narrows to 232px in code view.

### 🛠 Fixes

- **The target folder was invisible in the file tree**: directory browsing and search shared one exclusion list, so build output folders were hidden too. Split into two — the tree and directory picker allow target / dist / build (lazy loading, no traversal cost) while search and deep path resolution still exclude them (otherwise a big project takes tens of seconds per search).
- **Oversized save confirmation**: the large success card after saving is removed from both the workspace file tab and the in-tree editor; the unsaved dot disappearing and the save button greying out already say it. Failures still show a toast.
- **Search highlights invisible in dark mode**: the hit background was only 16% alpha and vanished against the dark surface.
- **Ctrl+F panel localization and styling**: the find/replace panel now uses Chinese labels and a floating-card style (rounded, shadowed, theme-aware inputs and buttons); find and replace sit side by side and wrap on narrow panels.

### 🔢 Version sync

- Code side, 6 files / 9 places: `pom.xml`, `frontend-v3/package.json` and its lockfile (2 header entries), `electron/package.json` (version + `code-craft-4.8.1.jar`) and its lockfile (2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 30 files / 44 places: README badges (CN / EN), BUILD_AND_RUN (4 CN / 3 EN), 18 docs headers (paired), DEV_QUICKREF (2 each), RELEASE_CHECKLIST (3 each), FAQ examples (CN / EN).
- Excluded to avoid collateral damage: dependency versions in `pom.xml`, dependency versions inside both lockfiles, historical CHANGELOG entries.

### ⬆️ Upgrade notes

- **Backend changed**: two new endpoints (`/api/project/search-text` for full-text search, `/api/project/stat` for file status), `/api/git/branches` now returns remote branches, and `/api/git/branch/checkout-remote` is added. **Restarting the backend is required.**
- **No database changes**, no migration needed.
- Frontend assets rebuilt (`src/main/resources/v3-static`); packaged builds need a reinstall or overwrite update.
- New dependency: `@codemirror/autocomplete` (bracket / tag completion).

## [4.8.0] - 2026-12-08

> **Unattended scheduled tasks + tool status consistency**: this release lets scheduled tasks finish
> the job while nobody is watching — the permission level is pre-selected at creation, hitting the
> iteration cap no longer pops a confirmation nobody will answer, and model questions fall back to
> self-decision; tool results now carry structured status and error codes (history replay and the
> live stream share one source of truth), and the prefix-cache monitor recognizes "user switched
> context mode" as a legitimate change. Four new database columns (2 tool-status + 2 schedule-task);
> old databases are migrated automatically on startup.

### ✨ Added: Scheduled task permission level & unattended mode

- **Permission level (read-only / workspace-writable / high-risk allowed)**: pick the execution boundary when creating a task. Scheduled tasks used to run in auto mode, so command, database and browser tools were rejected outright — the task "ran but did nothing" with no visible reason. Now:
  - read-only: rejects every data-modifying or high-risk tool;
  - workspace-writable (default): may modify files inside the workspace, path-sensitive tools are rejected on boundary violations;
  - high-risk allowed: all three permission layers are bypassed (choose only for trusted tasks).
- **Level wins over session-wide "allow all"**: when reusing a previous conversation, an earlier "allow all" grant cannot tear down the level boundary — the level is the contract made at task creation.
- **Child agents inherit the level and unattended flag**: child agents run on separate threads and previously could not see the level (a read-only task could fork a child agent to write files). Now the level is captured at fork time and propagated.
- **Iteration budget**: default 100 (chat default is 50), configurable 10–200.
- **Unattended iteration cap**: reaching the cap no longer shows a "continue?" dialog (which used to wait 5 minutes and stall). Instead: recent successful tool calls → auto-extend by 10 iterations; no progress or extension budget exhausted → finish explicitly with the reason.
- **Ask-user short-circuit**: when the model asks a question in a scheduled task, the tool returns "unattended, decide on your own" instead of leaving an unanswered confirmation.

### ✨ Added: Structured tool result status

- **Status persisted with the message**: `conversation_message` gains `tool_status` (success/error/cancelled) and `tool_error_code`. History replay prefers the real status; only NULL (pre-migration) rows fall back to text-prefix inference — wording changes no longer flip historical cards.
- **Single normalization exit for exceptions**: new `ToolException` and `describeFailure` turn any execution-time exception into "model-visible text + structured error code" (BUSINESS_ERROR / INTERNAL / NOT_EXECUTED).
- **Frontend parity**: both the live stream and history replay render unknown statuses as "unknown" (shown as "not returned") instead of silently treating them as success.

### ✨ Added: Context cache observability

- **Context mode switch detection**: switching context mode (full / balanced / compact) changes both the system prompt and message shapes — a user action, not a fault. It is now recognized: baselines are cleared and the round is skipped, eliminating the two false alarms ("system prompt changed" + "message prefix broken"). Two rounds of observation blind spot after a switch, same as compaction.
- **Prefix break archive**: on a rewrite-type break, both full contexts (previous + current) are dumped for later analysis; at most 10 files, oldest evicted by modification time.

### ✨ Added: Conversation outline

- A floating navigation panel on the right of the chat page lists every user turn, jumps on click (expanding the render window automatically) and highlights the current turn; hidden on narrow screens.

### 🛠 Fixed

- **Self-check script scanned JUnit classes**: the script collected every test file and ran them as main-based self-checks, producing batch "main class not found" failures (CI red). It now filters by "has a main method".
- **Outer exception fallback lacked error codes**: the inner catch was normalized but the outer one still used the old form (could print "tool call failed: null" with no error code). Unified.
- **Startup migration missed the new columns**: the two tool-status columns were only added by the schema script; if that statement is swallowed, tool-message inserts reference a missing column. Added the same ALTER statements to the startup fallback.
- **Git tool null exception messages**: now falls back to the exception class name.
- **Failure word list missed "限制"**: `【并发限制】` (concurrency limit rejection) matched no failure keyword and was judged successful. Added.
- **Repeated-call signatures**: after tools were merged/renamed, sequences of different actions (e.g. git stage → commit → push) were misjudged as "stuck in a loop" and terminated early. Now signed by action + key parameters (git / desktop / browser / Office / delegation / task / skill / schedule / attachment).
- **Empty-value whitelist**: legitimate calls such as writing an empty file or clearing a cell were rejected by required-parameter checks. Now allowed per tool:action:param.
- **Action inference tables**: filled in for `agent_invoke` / `browser` / `excel_edit` / `lesson` / `mcp_server_manager` / `word_edit`.
- **Outline highlight on entry**: the current turn was only computed on scroll; now also refreshed when the render window changes.

### 📝 Docs

- Version headers and example commands updated in paired Chinese/English documents.

### 🔢 Version sync

- Code side: 6 files, 9 places — `pom.xml`, `frontend-v3/package.json` and lockfile (2 header entries), `electron/package.json` (version + `code-craft-4.8.0.jar`) and lockfile (2 header entries), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side: 24 files, 37 places — README badges (zh/en), BUILD_AND_RUN (4 zh / 3 en), 15 docs version headers (paired), DEV_QUICKREF (2 each), RELEASE_CHECKLIST (3 each), FAQ.md example.
- Excluded from rewriting: dependency versions in `pom.xml` (e.g. netty `4.1.107.Final`), dependency versions inside lockfiles, historical CHANGELOG entries.

### 🗄 Database changes

- `conversation_message` adds `tool_status` / `tool_error_code` (NULL for historical rows, no backfill).
- `schedule_task` adds `permission_level` / `max_iterations` (defaults: workspace / 100).
- Old databases are migrated automatically on startup; no manual steps.

### ⬆️ Upgrade notes

- Install over the previous version; database columns are added automatically.
- Existing scheduled tasks run as "workspace-writable" by default (matching 4.7.x behavior). Tasks that need commands or database access should switch to "high-risk allowed" in the task settings.

---

## [4.7.3] - 2026-12-07

> **Tooling robustness and state consistency**: this release closes a class of "UI/result does not match
> reality" issues — empty output on the first return of fast-exiting commands, empty snapshots left behind
> by failed tools, rollback reporting success when files were not restored, cancelled tasks still executable
> after an "approve", scheduled tasks still shown as enabled after hitting their run limit, and system notices
> turning into AI bubbles after a refresh. It also adds coordinate-free semantic actions to the desktop tool.
> No database schema change.

### 🛠 Fixed: command-tool output race and wording

- **Fast-exiting commands returning "（no output）"**: for `echo a & echo b`, the process exits before the
  reader thread drains the pipe, so the first return saw 0 lines while `logs` later had the full output.
  The tool now waits for the reader to drain after process exit (using the `finished` flag that is only set
  when the reader ends, capped at 1 second), so the model no longer reruns a command that actually succeeded.
- **Consistent wording**: the background hint now reports a per-command-type window (build/dependency commands
  get their own) instead of a fixed "wait at most N seconds"; the backgrounded return keeps 15→50 tail lines,
  failure output appends 30→100 tail lines after the key-error extraction, and `logs` defaults to 50→200 tail
  lines (`tail=0` for everything). Tool descriptions and docs are aligned.

### 🧰 Fixed: tool-call failure handling and snapshot consistency

- **`tool_calls` missing `function.name`**: previously returned null and was skipped, so the model got a
  "task interrupted before the tool returned" placeholder that misread a structural error as a network
  interruption and retried the same malformed call. It now returns an explicit error (the tool-call id is
  already validated and can be paired back correctly).
- **Empty snapshots in the rollback list**: a snapshot must be created before execution, but a tool may fail
  without touching a byte (bad arguments / edit text not matched / permission denied); such a snapshot showed
  up as "this file changed this turn" with no diff. On a business failure or exception the tool executor now
  discards a snapshot whose current content is byte-identical to the backup; when an earlier change in the
  same turn already modified the file, contents differ and the snapshot is kept.
- **Rollback reporting success on partial failure**: the old code unconditionally marked the snapshot as
  rolled back and returned true even when files were not restored (backup missing / target unresolvable),
  hiding the problem from the user. Failures are now counted and returned as false with explicit logging.
- **Missing-argument repair hint counted as success**: the hint started with "🔧", which the status derivation
  did not recognize as a failure prefix, so a "nothing was executed" hint rendered green and skipped growth
  tracking. It now starts with "【参数缺失】".
- **Desktop / Git action inference**: the merged `desktop` tool with an `actions` array was treated as missing
  `action`, and parameterless capture was blocked; the inference table only knew the old `desktop_control`
  name. Both names are now recognized and a parameterless `desktop` call means capture. The `git` tool gained
  action inference limited to side-effect-free reads (status / show / log / diff); writes are left to the hint.

### 🔐 Fixed: task cancellation and approval waits

- **Cancelled tasks could still be approved**: cancellation only marked the task cancelled while the waiting
  future stayed in the pending-question store; a later "approve" let the cancelled task keep executing
  restricted tools. Cancellation now clears all pending questions of the conversation, and the `agent_task`
  pending columns are cleared as well.
- **Uuid-precise clearing**: the old clearing logic located "the latest running task", so when an old task
  timed out it could wipe the question a new task had just written (the user then missed an approval dialog
  after refreshing). A uuid-matched clearing method was added and all three approval / iteration wait exits in
  the tool loop now use it.
- **Sub-agent atomic placeholder**: the containsKey check at the entry is outside the lock, so concurrent
  calls (model retry / parallel tool_calls) could both pass and the later put overwrote the earlier future,
  leaving the first caller waiting forever. Switched to putIfAbsent; duplicate ids now fail fast.
- **Sub-agent interrupted while awaiting approval**: the InterruptedException was swallowed by the generic
  catch without restoring the interrupt flag, so the next `isInterrupted` check missed and cancellation became
  a no-op while the orphan thread kept burning a full tool loop. It is now caught separately, the flag is
  restored, and an explicit result is returned.

### 🧠 Fixed: context compaction and history consistency

- **Manual compaction stuck in "compacting" forever**: when the executor rejected the submission, the rejection
  was thrown from the submit point while the lock release lived inside the task lambda, so it never ran — the
  conversation showed "compacting" forever and both manual and automatic compaction were blocked until restart.
  The rejection is now caught and the lock released (the async pre-compaction path had already been fixed;
  this method was missed).
- **Compaction point vs DB watermark mismatch**: the in-memory "Nth user from the tail" search only checked the
  role, counting system-injected blocks (desktop_inject / supplement_inject / inject_summary) as real questions,
  while the DB query already excluded them. The in-memory side now applies the same exclusion list, and the
  sub-agent summary injection is tagged inject_summary (stripped before sending).
- **Watermark invalidated after deleting a turn**: regenerating a turn deletes that turn and everything after;
  if the compaction watermark fell inside the deleted range it ended up greater than the largest remaining id,
  so the model only received the system prompt ("the AI forgot everything"). The conversation's compaction
  records are now cleared when the watermark is at or after the deletion start, returning to uncompacted state;
  the sub-agent logs of that turn are cleaned as well, avoiding ghost entries in the sub-agent panel.
- **Paging basis**: `inject_summary`-style system user messages no longer count as turn starts (previously
  they consumed an offset, so each page showed one fewer real QA pair).

### ⏱ Fixed: scheduled tasks

- **Auto-disable at the run limit**: the edit drawer promises "the task is disabled automatically when the
  limit is reached", but the old code relied on query filtering only and kept the status ENABLED — the task
  never ran again and the page gave no clue. Both scheduled triggers and manual runs now check the limit and
  set the task to DISABLED.
- **Update endpoint overwriting unset fields**: the UPDATE overwrote every column, so editing only the name
  or instruction with null fields wrote execute_time = NULL, which makes the task "due" and triggers an extra
  run on the next scan. Unset fields are now backfilled from the stored row (partial-update semantics).
- **Cron accepts 6 fields only**: the scheduler does not support 7 fields (with year); the old validator let
  them through, so the task was created successfully, then silently disabled when parsing failed at run time,
  and with an empty execute_time it first burned one AI run.

### 🖥 Fixed: process management and MCP

- **Interleaved output / new process marked exited**: the reader thread referenced the `runningProcess` / `pid`
  fields, so after stop-then-start the old thread read the new process's input stream (output leaking into the
  new session) or, after the old process ended, marked the new process as exited. The reader now captures
  locals at start and only affects the process it was started for.
- **stop leaving orphan processes**: when the shell process had exited but children were still alive,
  `isAlive()` was false and the cleanup was inside that if-branch, so the java process actually holding the
  port became a permanent orphan. Kill-tree now runs whenever a process was really started this session;
  an application shutdown hook was added (previously `npm run dev` etc. kept holding ports after exit); and
  the pid is reset after use so a repeated stop cannot kill an unrelated process that reused the pid.
- **MCP refresh losing all tools**: refresh is "unregister old tools, then reconnect and register", so a failed
  reconnect made all of that server's tools disappear. A retry is now attempted once, and a clear error is
  logged if it still fails (so users do not think "refresh succeeded but tools are gone").

### 🎨 Fixed: frontend display

- **Task board stuck on an old version**: the structured-result channel parsed the task list from the
  truncated display copy; when the task JSON exceeded the tail-retention window the marker was cut off and
  parsing failed, leaving the board stale (reachable with eight or nine tasks). It now parses the untruncated
  original, matching the text channel and history replay.
- **System notice turning into an AI bubble after refresh**: the grouping stage converts the project-guide
  notice into the notice role, but the mapper wrote every non-user message as assistant — after a refresh or
  conversation switch, "project guide loaded" became an AI reply with a model tag and agent avatar. The notice
  role is now passed through (the component already renders it).

### ✨ Added: coordinate-free semantic actions for the desktop tool

- `desktop` gained `hover` / `click_element` / `set_value` / `focus_element`: element ids come from the
  【element list】 in the latest capture, with name-based fallback and control-type filtering; `hover` supports
  a wait in milliseconds (auto-captures after the tooltip appears) and an auto-capture toggle. The action enum
  and parameters are reflected in the tool schema and prompt.

### 📝 Docs and prompt sync

- `docs/TOOL_SYSTEM` (CN/EN): backgrounded tail lines, `logs` default, failure-output governance.
- `code_agent_prompt.txt`: command-chain rules (a lone `&` falls back to cmd), `logs` default 200 lines,
  the full git action set, fork context inheritance, desktop semantic actions, execute_sql LIMIT wording.
- Command environment probe: the Windows chain rule now states that a lone `&` falls back to cmd execution
  (commands must be cmd-compatible), matching real behavior.
- 14 tool classes: parameter descriptions unified as required/optional.

### 🔢 Version sync

- Code: 6 files / 9 spots — `pom.xml`, `frontend-v3/package.json` plus lockfile (2 in header),
  `electron/package.json` (version + `code-craft-4.7.3.jar`) plus lockfile (2 in header),
  `CodeCraftMcpServer.SERVER_VERSION`.
- Docs: 24 files / 37 spots — README badges (CN/EN), BUILD_AND_RUN build examples (CN/EN), spec headers
  (architecture / context / DeepSeek service / provider / tools / P2P / snapshot / MCP / FAQ), DEV_QUICKREF
  and RELEASE_CHECKLIST examples.
- Excluded on purpose: third-party dependency versions in `pom.xml`, dependency versions in both lockfiles
  (including `pinia-plugin-persistedstate 4.7.1`), and historical CHANGELOG entries — none touched.

### ⬆️ Upgrade notes

- Includes backend and frontend changes; **no database schema change**.
- Overwrite-install or restart the backend; stale approval dialogs from cancelled tasks no longer appear after
  a refresh.

---

## [4.7.2] - 2026-12-07

> **Command-tool robustness and cost wording**: this release closes several Windows command-execution
> edges where preflight said runnable but execution failed — cwd-based relative-path checks, explicit
> cmd /c passthrough, single-& chain fallback, batch-script args and bare-script routing; it also fixes
> the misleading rounds wording for usage-recorded requests. No database schema change.

### 🛠 Fixed: multiple Windows command-execution edges

- **Explicit `cmd /c` passthrough**: previously wrapped in PowerShell again; PowerShell 5.1 re-parsed quotes
  (`\"` swallowed, `&` treated as an operator), breaking multi-quoted SSH / kubectl commands. Now `cmd /c` /
  `cmd.exe /C` payloads go straight to cmd without a second wrapper.
- **Single `&` chain**: PowerShell treats `&` as the call operator, so `echo A & echo B` becomes
  call echo A then run echo B. Standalone `&` (whitespace on both sides, previous non-space not `; | ( { =`)
  now falls back to cmd; `&&` / `||` still fall back; quoted `&&`, URL `?a=1&b=2`, and
  `& "C:/App/app.exe"` are not misdetected.
- **Relative-path precheck uses the command cwd**: previously `target/xxx.bat` resolved against the JVM cwd
  (the CodeCraft runtime on desktop), so a project-root file was reported missing. It now resolves against
  the command's cwd; Windows bare names also check `.bat/.cmd/.exe`; quoted paths keep their original
  backslashes, so `"C:\Program Files\foo.bat"` is no longer mangled by tokenize.
- **Batch-script routing**: `mvn.cmd` with `-Dkey=value` goes to cmd, avoiding PowerShell splitting
  `-Dexec.mainClass=abc` into `-Dexec` + `.mainClass=abc`; bare `bare.bat` / `mvnw` also go to cmd
  (PowerShell does not search cwd and throws CommandNotFoundException); explicit paths (`sub/foo.bat`) keep
  the original shell because cmd treats forward slashes as switches.
- **cmd path normalization**: when routing to cmd, only the first token ending in `.bat/.cmd` has `/`
  converted to `\`; quotes and arguments are untouched, so `sub/mvnw.bat -Dfoo=bar` runs.
- **Environment card**: updated to say PowerShell 5.1 does not support chains (`&&`, `||`, single `&`) and
  PowerShell 7 treats single `&` as the call operator.
- **Regression**: `CommandUtilsShellCommandTest` 51/51 (with real-process assertions),
  `CommandToolRelativePathTest` 8/8, `CommandNeverEndingTest` 26/26, `CommandToolBackgroundTest` 13/13.

### 📊 Fixed: request-count wording in the cost panel

- **Problem**: the chat footer rendered `requestCount` as "84 rounds" and the tooltip said the tool loop made
  84 requests; the real meaning is **requests that returned usage** — one user turn may make 88 requests,
  4 of which lost the usage frame and are intentionally not persisted, so the panel shows 84.
- **Change**: badge "84 rounds" → "84 requests"; tooltip → "This turn: 84 model requests counted for cost
  (requests without usage are excluded)"; session-level tooltip and type/VO comments aligned to
  "requests with usage".
- **Why not just show 88**: `persistTokenUsageSafely` only calibrates token estimation when `snapshot == null`
  and does not persist a row, keeping estimated values out of real billing; showing 88 needs a separate
  request counter or a usage_missing row, a later data-model change.
- **Impact**: wording and comments only; statistics and amounts unchanged; the cost figure remains an
  estimate for requests that returned usage.

### 🔢 Version sync

- Code: 6 files / 9 spots — `pom.xml` line 13, `frontend-v3/package.json` plus lockfile (2 in header),
  `electron/package.json` (version + `code-craft-4.7.2.jar`) plus lockfile (2 in header),
  `CodeCraftMcpServer.SERVER_VERSION`.
- Docs: 22 files / 30 spots — README badges (CN/EN), spec headers (architecture / context / DeepSeek service /
  provider / tools / P2P / snapshot / MCP / FAQ), DEV_QUICKREF and RELEASE_CHECKLIST examples.
- Excluded on purpose: third-party dependency versions in `pom.xml`, dependency versions in both lockfiles
  (including `pinia-plugin-persistedstate 4.7.1`), and historical CHANGELOG entries — none touched.

### ⬆️ Upgrade notes

- Includes backend and frontend changes; **no database schema change**; frontend assets rebuilt into
  `v3-static`.
- Overwrite-install or restart the backend. Command-tool behavior changes: explicit paths keep the original
  shell; bare batch scripts and batch `-Dk=v` go to cmd.

---

## [4.7.1] - 2026-12-07

> **Tool-card dedup and directory-picker fix**: the previous release only added a claim step for
> "one tool call shown twice"; this time the real shape mismatch is fixed — the two payloads of one call
> had different prefixes, so the fingerprint could never match. The directory-picker breadcrumb no longer
> loses its path separators. Frontend-only change.

### 🧩 Fixed: the same tool call still rendered as two cards (not fully fixed in 4.7.0)

- **Why the previous fix missed**: the backend sends two payloads per call — the structured result holds
  the clean body, while the text wrapper prepends a `> **tool name**` line. 4.7.0 only added fingerprint
  claiming on the result side; the first 200 characters of the two texts never match, so claiming always
  failed and each payload built its own card. Measured: one turn made 6 tool calls, the UI reported
  "12 tool calls", in adjacent pairs.
- **How it was verified**: the database was checked first — that turn stored exactly 6 tool results, so the
  duplication happened in the rendering layer, not by executing tools twice.
- **Approach**: a single wrapper-splitting helper strips the `> **tool name**` line and keeps only the body;
  the live text-wrapper branch, the structured-result fingerprint claim, and the history mapper all strip
  before comparing / storing.
- **Two related issues fixed**: history card details no longer repeat the tool name as the first line, and
  historical failure detection is no longer blocked by that name line (the error prefix never matched before).
- **Regression**: 4 new assertions (including a reverse lock: without stripping, fingerprints must differ);
  the tool-render suite passes 43/43.

### 📁 Fixed: clicking a parent folder in the directory-picker breadcrumb errored

- **Root cause**: the breadcrumb appended segments without a separator after the first one — `C:/work` and
  `IdeaProjects` were concatenated into `C:/workIdeaProjects`, so clicking a parent requested a nonexistent path.
- **Approach**: build each level by joining collected segments and then adding the prefix, never
  hand-writing slashes in the loop. The first attempt also produced a double slash after the drive segment
  (`C://work`); the join form avoids both the missing and the doubled separator. The drive segment keeps its
  trailing slash, otherwise the backend treats it as a relative path.
- **Verification**: 12 path assertions pass (Windows / Unix / drive root / deep path / trailing slash / empty).

### 🔢 Version sync

- Backend/build side, 6 files / 9 spots: `pom.xml` line 13, `frontend-v3/package.json` plus lockfile
  (2 in header), `electron/package.json` (version + `code-craft-4.7.1.jar`) plus lockfile (2 in header),
  and `CodeCraftMcpServer.SERVER_VERSION`.
- Docs, 23 files / 31 spots: README badges (CN/EN), spec headers (architecture / context / DeepSeek service /
  provider / tools / P2P / snapshot / MCP), FAQ version sample, DEV_QUICKREF and RELEASE_CHECKLIST examples.
- Excluded on purpose: third-party dependency versions in `pom.xml`, dependency versions in both lockfiles,
  and historical CHANGELOG entries — none touched.

### ⬆️ Upgrade notes

- **Frontend-only** change: no backend code and no database schema change; the built assets are rebuilt into
  `v3-static`.
- Overwrite-install or restart the app; already-rendered duplicate cards return to the correct count after a
  page reload.

---

## [4.7.0] - 2026-12-07

> **Command-environment awareness release**: the model no longer has to guess which shell dialect this
> machine speaks. One probe at startup (interpreter, chain support, variable syntax, available Unix
> commands) is compressed into a fixed block appended to the command tool description while keeping the
> tools prefix cache stable; four tool-card display bugs are fixed along the way (one call shown twice,
> failed sites counted as reachable, edits always showing +0 -0, missing fields read as zero).

### 🖥 New: command environment card

- **Problem**: the model could not tell whether it was talking to PowerShell 5.1 (no `&&`), Git Bash or
  cmd, and had to guess between `$env:NAME`, `%NAME%` and `$NAME`. A wrong guess costs one failed run
  plus one retry.
- **Approach**: a new service probes once at startup — OS name and version, interpreter, whether `&&`
  and `||` work, variable syntax, whether grep / head / awk / sed exist, path quoting rules, and advice
  for multi-part and remote commands — and turns it into a fixed ~600-character block appended to the
  command tool description.
- **Why it is generated once at startup**: tool descriptions are sent with every request and form a
  stable prompt prefix. Any change (timestamp, random order, live value) invalidates the whole tools
  prefix and forces a full-price recompute each turn, so the card never contains dynamic content.
- **Why in the tool description rather than the system prompt**: the information only matters at the
  moment of writing a command; keeping it next to that decision point also avoids adding unrelated
  tokens to every other tool's turn.
- **Reusing the same PATH probe**: the shell service's private lookup became public so the card reuses
  it instead of growing a second, diverging implementation; the Windows check now uses `startsWith`
  instead of `contains` (some JVMs report `Darwin`, which contains win).
- The command parameter description now points at the environment block; three self-check classes were
  adapted to the new constructor and a new environment-card self-check was added.

### 🧩 Fix: the same tool call rendered twice

- **Root cause**: when a structured result arrives the card is found by call id first, then by tool name
  plus running state. A text wrapper can arrive earlier (or without a call id), so a card was already
  created by another branch; the fallback no longer matched and a second card was created.
- **Fix**: an extra claim step matches on tool name plus a content fingerprint (first 200 characters),
  scanning backwards so older cards with the same content are not overwritten.

### 🔍 Fix: network check counted failed sites as reachable

- **Root cause**: reachability was counted by containing 可达, but 不可达 (unreachable) contains it too,
  so failed sites counted as reachable; the total relied on markdown list markers while the actual output
  uses two-space-indented emoji lines, so the total was always zero and the badge never showed.
- **Fix**: site lines are recognised by ✅ / ❌ plus 可达 / 不可达 plus a URL; reachable counts only ✅ lines
  without 不可达; single-target checks fall back to the status line; the target key accepts both names.

### 🔢 Fix: edits always showed +0 -0

- **Two root causes**: ① the number extractor fed an empty string to Number, producing 0, so any tool
  without addition/deletion counts showed +0 -0; ② the three edit paths (batch / exact / relaxed match)
  did not emit structured diff output, so the frontend had no counts to display.
- **Fix**: an empty string now yields no value instead of 0; all three edit paths emit structured diff,
  and the diff is computed on the replaced fragment only — a whole-file LCS is O(n×m) and would use
  hundreds of MB on files with ten thousand lines.

### 🔢 Version sync

- Code, 6 files / 9 occurrences: `pom.xml`, `frontend-v3/package.json` plus lockfile (2 in header),
  `electron/package.json` (version + `code-craft-4.7.0.jar`) plus lockfile (2 in header), and
  `CodeCraftMcpServer.SERVER_VERSION`.
- Docs, 24 files / 31 occurrences: README badges, 9 document headers, DEV_QUICKREF and RELEASE_CHECKLIST
  packaging examples, and the FAQ version sample.
- **Historical gaps closed**: BUILD_AND_RUN_EN, FAQ_EN, MCP_SYSTEM, P2P_SYSTEM (both languages) and
  SNAPSHOT_SYSTEM (both languages) were still pinned to 4.6.3 or older; they are aligned to 4.7.0 with
  refreshed review dates.
- Deliberately untouched: third-party versions in `pom.xml`, dependency versions in both lockfiles, and
  historical CHANGELOG entries.

### ⬆️ Upgrade notes

- Backend changes (new environment service, command tool description and constructor), **restart required**;
  frontend assets are rebuilt into `v3-static`.
- No database schema changes; installing over the previous version is enough.
- **Cache cost**: the command tool description grew, so active conversations rebuild the tools prefix on
  the first request after upgrading. That single request costs more, then it stabilises again.

---

## [4.6.3] - 2026-12-07

> **Tool status & document preview release**: tool cards now take success/failure from structured state
> instead of guessing from text, with rendering strategies for all 24 built-in tools and a proper
> history replay path; the editor gains an inline three-mode Markdown preview (source / split / preview).
> Also fixes collapse state being wiped by streaming re-renders, batch edits mislabelled as writes,
> and file-tree highlighting not recomputing after switching workspaces.

### 🧩 Tool cards: status comes from the backend

- **No more guessing from the first line**: the backend now derives a structured status
  (success / error / cancelled) from fixed error prefixes, the `❌` and `错误：` tool-specific prefixes,
  failure words inside bracket titles (match failed, format unsupported, blocked by safety check),
  double-layer titles (error type + real reason), and command exit codes.
- **Exit codes only count when the first line is the command header**: reading a file or a service log
  that happens to echo a failed command no longer turns a successful read into an error, while a command
  with a non-zero exit code and no error prefix is now correctly reported as failed.
- **New structured result event**: tool results carry call id, status, action and display metadata;
  the frontend merges by call id, so consecutive calls of the same tool no longer mismatch.
  The tool-call-start event gained a structured call array, fixing the old bug where a summary list
  shorter than the tool list shifted every later summary.
- **Five states**: success / running / failed / cancelled / no-result. Items still running when the stream
  ends show as no-result instead of red failure — the tool may have finished fine and only the delivery
  was lost (abort / disconnect / denied approval).

### 🗂 Strategy-based tool rendering

- Tool rendering is split into a domain model, shared helpers, a strategy registry and 9 strategy files,
  covering 24 built-in tools plus an MCP fallback; cards render by model (diff / terminal / list / table /
  task list / error card / image).
- **History replay**: old messages only have text, so success/failure is inferred with the same prefix table
  as the backend. This fixes task lists, module structure and final answers being painted red simply because
  they start with a bracketed title; cancelled results now show as cancelled instead of completed.
- **Tool source from the registry**: MCP tool names can use any user-defined prefix, so name guessing always
  misses; the registry now provides the source so MCP tools use their dedicated strategy. The registry also
  ships the error prefix table; the frontend copy is only a fallback when loading fails.

### 📄 Markdown preview

- Inline three modes in the editor: source / split / preview, cycled with Ctrl+Alt+P and remembered in settings.
- **Narrow panels only degrade display, never the preference**: below 500px, split temporarily becomes
  preview-only with a hint, and it returns automatically once the panel is widened.
- **Document renderer**: top-level blocks carry source line numbers for two-way scroll sync; frontmatter is
  folded with blank-line placeholders so line numbers stay exact; local images are fetched through the
  authenticated API and shown as blobs; external links open in a new window; local links become data
  attributes handled by the component so Electron never navigates the whole app away.
- **Link boundary check**: before opening, the path is normalized (`..` resolved) and verified to stay inside
  the workspace; escaping links such as `../../x` are blocked.

### 🎛 Code blocks and command lines

- Code blocks gained a header (language / line count / copy / collapse) and collapse when longer than
  16 lines or 1200 characters; the collapsed state is remembered by content fingerprint, so streaming
  re-renders no longer pop a collapsed block back open.
- Single-line shell commands render as a command line with one-click copy instead of horizontal scrolling.

### 🐛 Other fixes

- **File tree highlighting after switching workspaces**: the normalization cache dropped the workspace-root
  dependency, so highlights and dirty markers were computed against the old root; cache hits now still
  establish the dependency and the cache is cleared when the root changes.
- **Splitter listeners leaked**: closing a tab mid-drag left global listeners that kept writing settings;
  listeners are now cleaned up on unmount, with pointer capture so dragging outside the window also ends.
- **Batch edits mislabelled as writes**: metadata generation only recognised the single-edit parameter;
  the `edits` array is now detected as an edit.
- Removed two unused legacy event builders (about 60 lines) and fixed misplace comments.
- **Command exit code could become -1 on macOS**: the exit code is captured when the output stream hits EOF,
  but on macOS the pipe closes before the system hands the exit code back to the JVM. A failed lookup was
  cached as -1, so even a quick `echo` reported exit code -1, which made the macOS arm64 CI fail every time
  (T1.1 asserts exit code 0). It now waits briefly for the real exit and leaves the value empty instead of
  freezing -1; Linux/Windows timing never exposed this.

### 🔢 Version sync

- `pom.xml`, `frontend-v3/package.json` and its lock file, `electron/package.json` and its lock file,
  both README badges, the MCP server version constant, nine documentation headers and build-command
  examples, and the FAQ version sample.
- **Also catches up on earlier omissions**: the MCP server constant and the Electron jar reference
  (still 4.6.1), and documentation headers (still 4.6.0).

### ⬆️ Upgrade notes

- Backend changes are included (tool status rules, display metadata): **restart the backend**.
  The frontend bundle has been rebuilt (`v3-static`).
- No database schema changes; overwrite installation is enough.

---

## [4.6.2] - 2026-12-06

> **Security hardening and scheduler enhancement release**: closes three privilege-escalation paths in the
> desktop shell, fixes a defect that could hang the build forever, resolves four silent failures in
> concurrency and transactions, tightens inbound MCP authentication, adds three missing indexes, makes
> "reset all data" actually reset all data, and adds a "reuse last conversation" switch for cron tasks.

### 🔒 Security: three privilege-escalation paths in the desktop shell

- **Web tabs inherited Node capabilities**: the main window allows embedding web pages, but child pages
  inherited the preload script and Node access — effectively handing "execute arbitrary commands" to any
  page opened there. Child pages now get no preload script, no Node access and no nested webview; only
  plain http/https URLs are allowed, while local file and script protocols are rejected outright.
- **"Open with system default program" actually executed executables**: the channel only checked that the
  path existed, so `.exe` / `.bat` / `.ps1` / `.msi` / `.reg` passed by the model would be run by the OS.
  Executables and script types are now blocked by extension (`.js` / `.py` / `.txt` still allowed).
- **Terminal could launch any program as the shell**: the UI could pass an arbitrary program path when
  creating a terminal session, with only the directory being validated. It is now a whitelist (command
  prompt, both PowerShell variants, bash/zsh/sh), and only the file name is taken so the OS resolves it —
  preventing a same-named impostor executable from being used.

### 🔒 Security: inbound MCP authentication

- **The service was fully open when no token was configured**: the MCP server (consumed by Claude Desktop /
  Cursor and similar) accepted requests from any source. Without a token it now only allows loopback;
  external requests get 403 with a hint to configure a token. The filter is not registered at all when the
  service is disabled.
- Startup log now says "not configured (loopback only)" instead of "authentication disabled", with an extra
  warning for remote-access scenarios.
- Loopback detection now covers IPv6-mapped addresses (`::ffff:127.0.0.1`), so local requests on dual-stack
  systems are no longer misjudged as external.

### 🐛 Fix: the build could hang forever

- **The self-check suite read all output before checking the timeout**: reading output is itself a blocking
  wait, so when a child process hung the timeout check never got a chance to run. Two runs of the same code
  hung for 8+ minutes (the previous run took 53 seconds); on CI it would wait out the full 6-hour limit.
  Output is now read on a separate thread while the main thread only waits with a timeout, plus a 15-minute
  process-level backstop in the build config.
- Chunked reading produced garbled Chinese output (characters split across chunk boundaries): switched to
  character streams so the decoder handles multi-chunk characters.

### 🐛 Fix: silent failures in concurrency and transactions

- **Result collection failed 100% of the time when sub-agents were saturated**: collection shared the same
  20-slot pool as business work, so submissions were rejected once full. Collection now has its own elastic
  pool (up to 32 waiting threads, 60-second idle reclaim), degrading to serial collection on the caller
  thread when that pool is full as well.
- **Compaction pool queued without bound**: requests piled up and queuing was misreported as "compacting".
  Now bounded with explicit rejection, and the session lock is released on rejection — otherwise that
  session permanently loses automatic compaction.
- **Three writes in the scheduled-task flow had no transaction at all**: the annotation silently failed due
  to same-class self-invocation. The typical failure was "conversation created but next-run time not
  advanced", causing the scanner to consider the task due again 30 seconds later and run it repeatedly.
  Now an explicit transaction template, with the AI trigger kept outside the transaction.
- Removed a thread pool that never had a task submitted (declared 2~10 threads); its
  "caller-runs-when-full" policy contradicts the rule established for the sub-agent module. Also, the judge
  capacity counter no longer wipes everything past 1000 entries (which erased quotas of other running
  sessions) — only stale entries without background tasks are cleared.

### 🐛 Fix: data and indexes

- **Three indexes added**: messages by turn / delete-after-turn (conversation id prefix), cloud file
  manifest by provider, and scheduled-task due scan. A new self-check executes the real schema script
  against an in-memory database and then verifies the indexes in system tables, so the schema script's
  tolerant execution can no longer swallow the errors.
- **"Reset all data" did not reset all data**: it only cleared 15 tables — MCP server configs, database
  connections, lessons learned and file assets were left behind; and clearing the config table did not
  disconnect live MCP clients, so the model could still call deleted tools. The reset now covers 22 tables,
  disconnects all MCP clients and unregisters their tools, and clears seven disk directories — aligned with
  what "export data" includes.
- **The promised "full rollback" of reset could not be honored**: table clearing and identity reseeding
  were in the same loop, but reseeding implicitly commits, so every table was committed individually. The
  worst case was "most business tables cleared but the default admin never recreated", leaving the user
  unable to log in. Now split into three phases: clearing + factory-data recreation inside the transaction,
  reseeding and file deletion outside it (warn-only on failure).

### ✨ New: cron tasks can reuse their last conversation

- A "reuse last conversation" switch is available when creating / editing a cron task (not shown for
  one-off tasks). **On**: each run continues in the previous conversation, so the agent can see earlier
  execution records — suited to "what changed this week". **Off (default)**: a fresh conversation every
  run — suited to "generate the daily report". Off by default, so existing tasks keep their behavior.
- Four preconditions must all hold: the switch is on, it is a cron task, the previous conversation still
  exists, and it has no active task right now. The last one matters because the scheduled flow cancels any
  running task in that conversation before starting a new one — without the check it would interrupt an
  unfinished run or a conversation the user is having. Losing context in a fresh conversation is preferable
  to interrupting work in progress.
- The list view badges tasks that have reuse enabled.

### 🐛 Fix: streaming connections did not reconnect

- The task resume stream now reconnects automatically (up to 3 attempts, 1 / 2 / 4 second backoff). Before
  each attempt it queries backend task state and the latest event cursor, then pulls only the delta — no
  duplicated messages, no duplicated approval prompts; events lost during the outage are recovered from
  database history.
- Three brakes: user-initiated stop exits immediately, finished tasks are not reconnected, and three failed
  attempts stop with a log entry.
- **Key detail**: the state-query endpoint swallows network errors and reports "no active task", so trusting
  it directly would make reconnection useless — the stream would be considered finished during an outage.
  The query now carries a "probe succeeded" flag, and only a real backend response ends reconnection.

### 🧪 Engineering

- Self-check suite at 72 items; this release adds an "index existence" check (verified against the real
  schema script rather than by code inspection).

## [4.6.1] - 2026-12-06

> **Defect-fix and polish release**: fixes 8 defects that genuinely broke functionality (command encoding,
> thread-pool re-entrancy, compaction consistency, Office rollback, paging fallback, process management,
> credential leak in logs, bypassable navigation guard), polishes 10 rough edges users can feel, and wires
> frontend type-checking into the build while making the self-check suite capability-aware.

### 🐛 Fixes: 8 defects that broke functionality

- **Garbled command output on Chinese Windows**: a `chcp 65001` prefix was added to commands while the reader
  decoded using the system code page — encoder and decoder disagreed, so garbling was guaranteed. The prefix is
  removed and the whole path uses the system code page, with a comment preventing regression.
- **Tool-loop re-entry never switched thread pools** (eleven sites): the loop guard performs synchronous LLM
  compaction (20–60 s timeouts) and sub-agent result waits (up to 300 s). Blocking on a reactor IO thread
  **stalls every conversation carried by that thread** — the symptom is "the reply ended, but it neither emits
  tokens nor calls tools". The switch is now done once at the loop entry, so future re-entry points cannot miss it.
- **Compaction in-memory state diverged from the DB rebuild**: rebuilt context did not match memory (old-summary
  retention, watermark advance), surfacing as "context length changes by itself" after a page refresh. Both paths
  now derive from the same logic.
- **Office edits could not be rolled back**: `word_edit` / `excel_edit` created no snapshot and computed no diff,
  even though the tool descriptions promised "a snapshot before every modification". The executor hard-coded the
  decision by tool name; it now reads `modifiesFiles` from the tool annotation.
- **Paging fallback had no limit**: when a conversation had fewer user turns than one page, the start point was
  empty and the query degenerated into "everything before the cursor" — first paint could read tens of MB for
  long tool-loop sessions. It now reads the latest 2000 messages in reverse order from the tail.
- **Three process-management edge cases**: (1) timeout kill terminated only the shell process, leaving `mvn`
  children orphaned and holding ports; (2) output reading stopped at 1 MB, filling the pipe buffer and blocking
  the child process — reported as "command timeout" while the real cause was a stall; (3) app exit never cleaned
  up background processes. All three now kill the whole process tree, keep reading but discard, and clean up on exit.
- **Truncated command results did not carry the task id**: result trimming (20k chars) happens far earlier than
  the 1MB limit, so the model saw "output truncated — use logs with the task id" without ever receiving that id,
  wasting a full tool round. Results now always include the id, and the follow-up hint uses a segment size that
  will not exceed the budget again.
- **Logout logged the full credential**: a token is equivalent to a password, and logs are the most-shared
  artifact in this product (users paste them into chats, or feed them to models for analysis). Only a prefix
  plus length is logged now.

### 🔒 Security: two bypassable checks

- **Main-window navigation guard compared string prefixes**: `http://127.0.0.1:8084.evil.com` starts with the
  app URL and was therefore treated as "ours", allowing the main window to be replaced by a third-party page.
  It now compares origins (scheme + host + port) and treats unparsable URLs as external.
- **Logout log** (listed above; security impact is the heavier part).

### ✨ Experience: 10 rough edges

- Image attachments never released their object URLs (memory grows when pasting screenshots repeatedly): release
  is now source-aware — locally created ones are released, file-library cached ones are never touched.
- Manual compaction failure was **completely silent**: an error toast is shown now.
- Compaction-detail polling continued after the page was closed (up to 5 minutes): an "unmounted" flag is checked
  both on entry and before re-scheduling.
- The chat auto-scroll watcher recalculated on every streamed chunk: 80 ms throttling plus one explicit
  scroll at stream end, so the view really stops at the bottom.
- Request timeout was completely ineffective when the caller passed an abort signal: the two signals are merged now,
  whichever fires first wins.
- Non-JSON responses (SPA fallback page / proxy error page) surfaced `Unexpected token '<'`: readable errors now.
- Snapshots misclassified UTF-16 text as binary and silently dropped line-diff stats: BOM is detected first now.
- Task id and log hint appeared twice in command results: the tail now reports only the line count.
- Structured-but-wrong responses (`null` / arrays) fell back to technical jargon: structure validation added.

### 🎨 UI: two popovers

- **The agent-collaboration panel had no styles at all** — the template referenced twenty-plus class names while
  the stylesheet defined none of them, so it rendered as a bare div with content overlapping the chat. Full styles
  added (position/background/radius/shadow aligned with the task popover), and tabs became a segmented control.
- **Default tab**: while sub-agents were running, opening the panel showed "no cross-agent delegations yet". It now
  opens the sub-agent tab whenever any fork run is executing or queued.
- **Context usage panel**: the button wrapped onto two lines, the progress bar was too thin and the panel too
  narrow — all adjusted.

### ⚠️ Behaviour change (please note)

- **Write-capable tools no longer restrict paths to the project**: file writes, Office edits and command execution
  now share one policy. The product is a general-purpose agent where the project root is a reference directory,
  not an operational boundary — "edit that spreadsheet on my desktop" should not get opposite answers depending on
  the tool. **Mitigation**: out-of-project operations append an explicit notice to the result, and the command tool
  gained the path-sensitive flag (confirmation dialog in manual mode). **Cost**: files outside the project get no
  snapshot, so those changes cannot be rolled back — the notice states this.

### 🧪 Engineering

- **Self-check suite is capability-aware now**: it previously collected every `.java` under the test tree and
  launched each with `java -cp … ClassName`, implicitly requiring every test class to have `main`. A conventional
  JUnit test would be launched as a self-check program, fail with "main method not found", and break the build with
  an opaque message. It now reflects for `public static void main` and lets surefire handle the rest.
- **Frontend type-checking wired into the build**: previously only backend packaging plus frontend transpilation ran,
  and transpilation does not type-check, so type errors could ship. Type-checking is now part of the build (before
  `npm build`), consistent locally and in CI.
- **Removed hard-coded counts**: "N self-check programs" in pipeline comments and the suite header became "all".
  Those numbers were already stale on the day they were written (comment said 66, actual was 72).

### 📄 Docs

- Version bumped to 4.6.1 (`pom.xml`, both `package.json` / `package-lock.json` files, MCP server constant).

---

## [4.6.0] - 2026-12-05

> **Stability & security hardening release**: fixes 3 user-visible defects (interrupted content lost, failures fully silent,
> skill creation always failing), closes two P2P auth bypasses, and wires 70 self-check programs into `mvn test` and CI.
> Frontend finishes the App.vue (8094→3963) and ProjectFileTree (1786→1449) splits.

### 🔒 Security: two P2P connection-auth bypasses fixed

- **Forged `CONNECT_RESULT` bypasses authentication** (P0-1): with one-way TLS any device that can reach the P2P port can send frames;
  `handleResult` never verified the connection was locally initiated, so a single `{"accepted":true}` frame set `AUTHENTICATED` to true
  and disabled the MessageRouter gate (chat injection / agent invocation / file transfer all allowed). Now `PEER_ID` must be non-null
  and present in `outgoingFutures`, otherwise the channel is closed.
- **Trusted device can impersonate another device** (P0-2): trust lookup uses the public key, but the connection pool registers the
  self-reported peerId — with no consistency check. Trusted device A could claim peerId=B, sign with A's key and get registered as B.
  Now a mismatch triggers `rejectAndClose`.
- **Whitelist `..` collapsing**: `normalizePath` silently dropped `..` on an empty stack, so `/../../api/user/login` normalized to
  `/api/user/login` and matched the whitelist. Now the original path is returned; paths containing `..` never match.

### ✨ Fixes: three user-visible defects

- **D1 Interrupted content not persisted on stop**: stopping mid-stream kept content on screen but a refresh showed the round's AI reply
  gone. Root cause: `SseEmitter.send` throwing IOException skipped persistence, and `decidePersistContent` treated "connection closed" as empty.
- **D2 Fully silent LLM failures**: with an invalid Provider key the AI bubble had only an avatar and model name — blank body, status "ready".
  Four stages each silently dropped the event: ① the error callback's UPDATE failure was swallowed by `catch(ignored)`;
  ② `emitIfSame` returned early when the sink didn't match; ③ the frontend only showed a toast; ④ **ChatView had no error prop at all**.
  Now: UPDATE failures are logged and the emit condition relaxed, `emitIfSame` falls back to a plain emit, and ChatView renders a persistent
  error card (neutral colors, so it doesn't look like a software failure).
- **D3 Skill creation always failed** (two stacked bugs): ① `SkillMapper`'s `@Insert` reused `COLS` including `id` (18 columns vs 17 values);
  ② `SkillController.createSkill` read `userId` from the request body, which the frontend never sends → `user_id NOT NULL` violation.
  Now: INSERT uses a separate column list (no auto-increment id) and userId is injected from the session.

### 🧪 Testing: 70 self-checks wired into the build

- `pom.xml` gains `spring-boot-starter-test` (test scope).
- New `SelfCheckSuiteTest` scans every self-check class under `src/test/java` and drives `main()` in an **isolated subprocess**
  (68/70 classes call `System.exit` to report results; reflective invocation in the same JVM would kill surefire).
- `.github/workflows/release.yml` build command changed from `mvn clean package -DskipTests -B` to `mvn clean package -B` on all
  three platforms — failing tests now block releases.
- New `scripts/run-selfchecks.cjs` for local batch runs (per-class PASS/FAIL + timing + JSON result).
- Fixed 4 previously failing cases (`ToolTest`'s cmd.exe.exe suffix bug, `SchemaMenuMigrationTest` menu count, `FileExplorerGrepLogTest`
  temp-dir dependency, `QwenAdapterTest` outdated assertion).

### 🧩 Frontend refactor wrap-up

- **App.vue 8094 → 3963 lines** (P1-10): 18 page containers + three chat composables.
- **ProjectFileTree 1786 → 1449 lines** (P1-12): 6 composables + `utils/dir-compact.ts`.
- **Tree accessibility**: rows gain `tabindex="-1"` (programmatic focus, not in Tab order) + arrow-key navigation, with new
  `focusRowAt` / `focusedRowIndex` helpers.
- **Softer error banner**: replaced the red alert card with neutral background + amber icon and the wording "暂时无法生成回复" —
  key/quota/network issues are user-fixable and shouldn't look like a software failure.

### 📄 Documentation sync

- 11 docs updated to match the implementation: P2P (full connection-auth chapter, message types 12→15, port 19527→9527, heartbeat 30s→15s),
  BUILD_AND_RUN (testing section, version), FAQ_EN (coverage note), SNAPSHOT (version + re-verify), MCP (re-verify note),
  LESSON_GROWTH_OPTIMIZATION ("planned" → "implemented"), RELEASE_CHECKLIST (version).

### 🔢 Version sync

- Code: 5 files / 8 spots — `pom.xml`, `frontend-v3/package.json` + lock (2), `electron/package.json` (version + `code-craft-4.6.0.jar`) +
  lock (2), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs: 24 files / 38 spots — README badge, BUILD_AND_RUN, ARCHITECTURE, CONTEXT_SYSTEM, DEEPSEEK_SERVICE_IMPL, LLM_PROVIDER_SYSTEM,
  TOOL_SYSTEM, P2P_SYSTEM, SNAPSHOT_SYSTEM, MCP_SYSTEM, FAQ, RELEASE_CHECKLIST, DEV_QUICKREF (all with EN versions).
- **History untouched**: CHANGELOG's 4.5.1 entries and the historical section "4.5.1 费用中心" in `LLM_PROVIDER_SYSTEM.md`.

---

## [4.5.1] - 2026-12-04

> **Acceptance patch for 4.5.0**: fixes a consistency gap where batch editing was blocked by the pre-flight
> required-parameter check. The tool description told the model to use `edits` for multiple changes, but the
> validator still demanded the single-edit pair, so passing only batch parameters was rejected — the model had to
> fall back to one call per change, exactly cancelling the core benefit of 4.5.0. The three-way sync rule for
> tool behaviour changes is upgraded to four-way: the pre-flight required-parameter table is the second source of truth.

### 🔧 Fix: batch editing was blocked by the pre-flight required-param check

- **Root cause**: `ToolExecutor.REQUIRED_PARAMS` hard-coded the required fields of edit as
  `file_path + old_text + new_text`, and was not updated when 4.5.0 introduced the `edits` batch mode.
  `doEdit` routes to `doEditBatch` whenever `edits` is a non-empty array and never reads `old_text` / `new_text`.
  Two sources of parameter truth disagree: the tool schema requires only `action`, while the pre-flight table demanded more.
- **Impact**: calling strictly per the tool description with only `file_path + edits` was rejected with
  missing required parameters old_text / new_text. After such a hint the model can only fill in the single-edit pair —
  effectively falling back to one call per change and wiping out all gains from batch replace.
- **Fix**: `validateRequiredParams` now short-circuits for batch mode — when `edits` is a non-empty array the required
  list is overridden to `{file_path}`. The required table for edit drops `new_text` (it was always optional in single
  mode; omission means delete, matching the schema description).
- **Four-way sync**: code constants (table + short-circuit), tool description (`FileWriterTool.getDescription` now
  documents both modes), system prompt (`code_agent_prompt.txt` adds do-not-pass-the-single-edit-pair-in-batch-mode),
  and the pre-flight table (the newly added fourth sync point).
- **Verification**: the fix itself was applied via batch replace (two locations in one atomic call), `mvn compile` passes;
  a probe call confirms it takes effect after a backend restart.

### ✅ 4.5.0 acceptance test notes

- **File reading**: the largest 383KB / 5979-line source returns an outline of about 130 entries with signatures;
  multi-symbol read returns three full method bodies in one call; multi-range read returns two disjoint ranges;
  a 1.1MB minified JS single line is truncated at exactly 8000 chars with an explicit notice — all four pass.
- **Batch replace**: two locations edited in one call with diagnostics passing; mixing in one non-matching old_text
  leaves the whole batch unwritten and the file untouched, reporting the failing index — atomicity confirmed.
- **Command tool**: endless ping is rejected cleanly with one-shot alternatives; a compile moved to background after
  10 seconds and a single wait returned the final result (exit code 0, 74s) — that duration also validates raising the
  stall threshold from 45s to 300s (the old value would have declared it stuck).
- **Progress UI removal**: only two explanatory comments remain on the backend and zero hits on the frontend,
  matching the design of keeping the ephemeral-event mechanism while deleting the feature.

### 🔢 Version bumps

- 9 places across 6 code files: `pom.xml` line 13, `frontend-v3/package.json` + `package-lock.json` (2 in header),
  `electron/package.json` (version + `code-craft-4.5.1.jar`) + `package-lock.json` (2 in header),
  `CodeCraftMcpServer.SERVER_VERSION`.
- 16 documentation files: 9 doc headers, 4 packaging command examples (2 each), the FAQ version sample,
  and the README badges (2 on the same line, both languages).
- Excluded on purpose: dependency versions such as `entities@4.5.0` and `lodash.difference@4.5.0`
  were left untouched (a residual scan confirms only these 8 dependency occurrences remain).

### ⬆️ Upgrade notes

- **Backend changes included — restart the backend to take effect** (tool description, system prompt and the
  pre-flight table all live on the backend).
- No database schema changes; overwrite installation is fine.
- Behaviour change: batch mode now accepts just `file_path + edits`; `new_text` is optional in single mode (omitted = delete).
- Backward compatible: passing both the single-edit pair and `edits` still executes the batch branch.

### 📝 Project notes and prompt updates

- `code_agent_prompt.txt` now documents the parameter set for batch mode (file path + edits only, without the single-edit pair).
- Two new project constraints recorded: file-writer (batch mode must be allowed at the pre-flight layer) and
  project-context (the three-way sync becomes four-way, adding `REQUIRED_PARAMS`).
- Pitfall recorded (PARAM): passing only batch parameters used to be rejected as missing the single-edit pair.

## [4.5.0] - 2026-12-04

> **Tooling rework: get everything in one round.** Three measured problems — the same file read four or five times,
> a single file edited twenty-two times, one compile check making a dozen CLI calls — are fixed at the tool-design level.
> Every truncation threshold was re-derived from the real cost model (≈300k input tokens per loop, cache-hit price ¥0.04/M):
> the way to save money is fewer rounds, not smaller outputs. The live execution-progress UI, which never showed anything
> useful in practice, is removed.

### ⚡ File reading: get everything in one round

- **Single-read cap 32KB → 96KB**: giving 32KB more costs ≈¥0.05, while one extra loop costs ≈¥0.1 — a truncation that forces
  a re-read is a net loss. 96KB covers 95%+ of single files; only the largest source here (383KB) falls back to an outline.
- **Outline now carries signatures**: entries go from "name + line" to "kind + one-line signature (with parameters) + line range",
  so the model can pick the right method without re-reading the body; entry cap 80 → 300.
- **Multiple symbols in one call**: `symbol="doExec,formatCompletedResult"` parses the outline once, reads the file once,
  and merges overlapping ranges.
- **Multiple ranges in one call**: new `ranges="120-260,580-680"` for "I already know which parts to change".
- **Default line cap 5000 → 20000**: on short-line files (logs / CSV) the line cap fired before the byte cap, wasting a read.
- **Single-line truncation 2000 → 8000**: minified JS / single-line JSON is no longer shredded.
- **Oversized files rejected**: files above 5 MB refuse range reads (which need whole-file line positioning) and point to grep + a small slice.

### ✏️ File writing: batch replace

- **New `edits` array**: change many places in one call, applied atomically — any missing / ambiguous / overlapping match
  aborts the whole batch. A single file was measured being edited 22 times one change per call, each re-sending the entire context.

### ⏱ Command waiting: wait once, get the result

- **Stall threshold 45 → 300 seconds**: a real Maven build stayed silent for 2m40s; sub-minute thresholds are guaranteed false positives.
- **Silent-by-design commands skip the stall check**: output redirection, `nohup` and remote `ssh` never print locally.
- **Wait window 120 → 300 seconds**; backgrounded-result tail 15 → 50 lines; default `logs` tail 50 → 200 lines.
- **Monitoring-boundary notice**: for remote / backgrounded / redirected commands, exit code 0 only means "the command returned".

### 📒 Project ledger and task list

- Ledger snippets now annotate each module with "N records", and the nav line is a hard requirement — acting on the snippet alone
  overturns earlier trade-offs.
- Task-id reuse now matches by text first and falls back to position when the line count is unchanged, fixing the list doubling
  after a rewording (measured 6 → 11 items).
- Context budgets: added `task_manager` 30000 / `lesson` 20000 (a full ledger was being cut at the default 12000 and then re-read),
  `command` 10000 → 20000, `web_fetch` 16000 → 24000.

### 🗑 Removed: live execution progress (tool_progress)

- Only visible while a command was running *and* the card was expanded; any command past the foreground window immediately became
  a result card, and the frontend styles were never written. Removed end to end (frontend rendering and event types, backend reporter
  and ephemeral producer). The ephemeral-event mechanism itself is kept for future "display-only" events.

### 📝 Prompt sync

- Reading strategy now says "read everything at once when changing several places" (multi-symbol / multi-range); a new
  "cost basis for tool design" section documents the cost model and past counter-examples.
- Long-running commands: no sleep-based time padding; merge related checks into one command.
- Project records: "look before you write" is now mandatory; task marking goes through ride-along `task_progress` with
  `batch_complete` demoted to a fallback.

### 🔢 Version sync

- Code side, 6 files / 9 occurrences: `pom.xml` line 13, `frontend-v3/package.json` + its lockfile (2 in the header),
  `electron/package.json` (version + `code-craft-4.5.0.jar`) + its lockfile (2 in the header), `CodeCraftMcpServer.SERVER_VERSION`.
- Docs side, 16 files: 9 document headers (version), 4 packaging examples (2 each), the FAQ version sample, and the README badges (2 per line).
- Deliberately excluded: dependency versions such as `lodash.flatten@4.4.0` and `entities@4.5.0`.

### ⬆️ Upgrade notes

- **Backend changed — restart the backend** (tool descriptions, system prompt and every threshold live in the backend).
- No database schema change; overwrite install is fine.
- Behaviour changes are additive and backward compatible: the single-read cap rises to 96KB, the stall check relaxes to 5 minutes,
  and `edit` gains the `edits` batch mode (single `old_text/new_text` still works).

## [4.4.0] - 2026-12-04

> **Word / Excel editing arrives, plus a rebuild of three high-frequency tools (command, file reading, web fetch / search)**.
> The theme is not "more features" but removing three root causes of wasted work:
> reading the same file over and over, waiting repeatedly on serial tasks, and getting unreliable content from search and fetch.
> With the two new Office tools the model can edit `.docx` / `.xlsx` directly; visible tools go from 22 to 24, with 184 regression checks in total.

### 🆕 Added: Word / Excel editing (`word_edit` / `excel_edit`)

- **Why**: `.docx` / `.xlsx` are zip + XML binary formats that text tools cannot touch — previously the model had no way to edit Office documents at all.
- **Read and write share one anchor (core design)**: the paragraph id `[Pn]`, table id `[Tn]` and cell reference `A1` returned by `read` are exactly what the edit operations accept.
  Three invariants: (1) id equals index — `Pn` maps directly to the n-1th body paragraph, with no filtering in between;
  (2) **empty paragraphs still consume an id** — otherwise every later id shifts and the model edits the neighbouring paragraph;
  (3) Word replacement runs in two passes — replace inside a single run first (zero formatting damage), and only merge a minimal range when the target was split across adjacent runs, inheriting the first run's formatting.
  **Never concatenate a whole paragraph and write it back into one run**, which would leave the entire paragraph with just the first run's formatting.
- **Capabilities**: Word — read structure / find-and-replace / set paragraph / set table cell; Excel — read structure / set cell / set formula / batch-write a range (one call for a whole block instead of one call per cell).
- **Data safety**: POI keeps all edits in memory and only writes on save (inherently transactional), combined with automatic `.bak` backup, a temp file and an atomic replace.
- **Two silent traps closed**: Excel writes now exclude leading zeros (`00123` is no longer stored as the number `123`, so employee and order ids survive intact); Word replacement walks every text node of a run (it no longer edits only the first one while reporting success).

### ⚙️ Command tool: from blind waiting to smart waiting

- **`wait` extends itself**: when the window expires but the task is still producing output, it extends by another window (up to roughly 30 minutes in total). Image pulls and dependency installs collapse from several `wait` rounds into a single one; 45 seconds without new output is treated as stalled and returns early.
- **Long-running services reject `wait`**: services started with `start` never exit on their own, so the tool now returns the correct usage (logs / stop) instead of burning the full timeout.
- **Endless commands are blocked**: `tail -f`, `journalctl -f`, `docker logs -f`, `watch`, `top`, unbounded `ping`, `ssh -N` and unlimited `tcpdump` are rejected with a one-shot alternative (e.g. `tail -n 200`).
- ~~**Live execution progress**~~ (**removed**): it was only visible while a command was actually running *and* the card was expanded; the collapsed card showed two numbers ("elapsed Xs · N lines"), and any command exceeding the foreground window immediately became a result card. In practice users saw nothing useful — the CSS classes never even existed. The whole path is deleted (backend reporter, ephemeral-event producer, frontend rendering and types); the ephemeral-event mechanism itself is kept for future use.

### 📖 File reading: no more repeated reads

- **Per-call budget raised from 14 KB to 32 KB** (context budget 16000 → 40000 characters), so a mid-sized Java file can be read in one call.
- **Real total line count**: previously a truncated read reported "at least N lines" (actually the number of lines traversed), leaving the model unable to tell how much was left and forcing blind retries.
  It now reports the true total, the percentage read, the remaining range and **ready-to-paste continuation arguments** (e.g. `start_line=321`).
- **Read by symbol**: a new `symbol` parameter returns the complete definition of a method or class (Java / Kotlin / JS / TS / Go / Rust / C-family / Python).
  When the symbol is missing, the available symbols are listed so the model stops guessing.
- **Outline for large files**: code files above 32 KB with no range specified return a structural outline (classes / methods with line numbers) instead of the first 32 KB of code.
  Non-code files (logs, JSON, Markdown) skip this branch so they never receive an empty outline.

### 🔍 Web fetch rebuilt (`web_fetch`)

- The 766-line class is split into four layers — orchestrator, channels, extraction, quality gate — across 13 classes, with the main class down to 321 lines.
- Body extraction moved from "strip six tag types and take everything" to text-density scoring with link-density filtering and Chinese punctuation tuning.
  Readability4J was deliberately not adopted (a 2021 library that pulls in the Kotlin runtime and an older jsoup); the extractor is self-contained behind a pluggable interface.
- A six-criteria quality gate (character count / text ratio / link density / challenge keywords / content type / block repetition) means unreliable content is no longer returned as success — the tool explains why and suggests the next step.
- Local fetching upgraded: HTTP/2, per-domain cookie reuse, per-domain rate limiting with jitter, same-origin-only redirects (cross-origin aborts and reports the final URL), and embedded data extraction (JSON-LD / Next.js) as a single-page-app fallback.
- Security: private-network addresses and URLs containing credentials are never forwarded to third-party services; IPv4-mapped IPv6 addresses are judged by their embedded IPv4.

### 🔎 Web search rebuilt (`web_search`)

- **New endpoint**: Bing now uses its RSS machine-readable endpoint (same index as the HTML results page, but structurally stable and free of challenge pages); DuckDuckGo's static results page joins as an independent second source; Baidu remains the Chinese fallback.
- **New ranking**: the old "authority-domain bonus" could lift a result ranked 10th to first place, effectively overriding the search engine's relevance ordering.
  It is replaced by **Reciprocal Rank Fusion** (the original rank is the primary signal, and hits across engines accumulate), with domain weights applied as multipliers.
- **Redirect unwrapping**: Bing `ck/a`, `apiclick.aspx` and DuckDuckGo `uddg` links are resolved to the real address, so the fetch tool no longer aborts on a cross-origin redirect.
- Domain diversity became a soft limit: same-domain results converge when there are plenty, and are never dropped just to pad the count when results are scarce.
- 15 new tunable settings (RRF constant, text-relevance weight, domain multipliers, quality-gate thresholds, request pacing), all with defaults so no config change is required.

### 📝 Prompts

- New file-reading strategy: prefer `symbol`, large files return an outline when read without a range, act once you have enough, never re-read the same file.
- New web-tools section: use precise keywords, switch keywords instead of repeating a query (a 5-minute cache returns identical results), open official docs directly, never retry the same URL on failure, follow the diagnosis to the right tool.
- New Office section: always read before editing, ids are the anchors, prefer `replace_text` when only a few words change.
- Long-running command rules 8–10: wait straight through on serial dependencies, never `wait` on long-running services, endless commands are rejected.

### 🔢 Version sync

- Code side, 9 places: `pom.xml` line 13, `frontend-v3/package.json`, `frontend-v3/package-lock.json` (2 in the first 15 lines), `electron/package.json` (version + JAR name), `electron/package-lock.json` (2 in the first 15 lines), and `SERVER_VERSION` in `CodeCraftMcpServer.java`.
- Docs side, 20 places: 9 document headers (version + updated date), 4 packaging command examples (2 each), and the FAQ version sample.
- Deliberately excluded: `electron/package-lock.json` also contains `4.3.0` as the version of the `ansi-styles` dependency — it was left untouched.

### ⬆️ Upgrade notes

- Backend changes included: restart the backend. No database schema changes, no data migration needed.
- Visible tools go from 22 to 24 (new `word_edit` / `excel_edit`) and only appear after a restart.
- The semantics of command `wait` and the file-read truncation thresholds changed — these are behaviour improvements and existing call patterns remain compatible.
- A regular overwrite install is sufficient.

## [4.3.0] - 2026-12-03

> **Task progress no longer gets batched**: marking a task done is no longer a standalone tool call.
> Any tool call can carry an optional progress list, so the model updates progress while editing files,
> running commands or reading code instead of saving it all up for one final batch.
> This release also completes the three-state model (todo / in progress / done), upgrades the ledger index,
> and finishes the tool-merge cleanup (legacy tools are no longer registered).

### 🚀 Added: ride-along task progress (`task_progress`)

- **Three stages**: (1) every tool schema carries one optional field (task tool and ask-clarification tool excluded) — injected in one place, covering all tools; (2) on execution the field is extracted, applied to shared state, then **stripped from the arguments** so tools never see an unknown parameter — failures only echo a note and never block the tool; (3) the tool result ends with a progress line plus a structured snapshot of the list.
- **Three states & merge rules**: `- [ ]` todo / `- [-]` in progress (at most one at a time; extras are demoted) / `- [x]` done. Full-replacement semantics; tasks that disappear from the new list but are still unfinished are **kept and reported** (a short list must never delete work); when the line count matches and no text matches at all, ids are reused positionally (prevents the list doubling after a rewording); empty lists are rejected.
- **Live frontend refresh**: the snapshot uses the same format as the task tool (generated by one shared `TaskListJson`), so the existing frontend parser picks it up — the panel refreshes on every tool call and history replay works after a page reload, with no new event type.
- **Shared state**: the per-conversation task list moved out of the task tool into a shared component (with locks and expiry), read and written by both the tool and the executor.
- **Config**: `codecraft.task-progress.enabled` / `max-lines` (20) / `max-line-length` (120).

### 📒 Ledger: three-state compatibility and index upgrade

- The plan checklist gains an "in progress" marker, with full-path compatibility: append deduplication, fallback completion now **replaces in place** (no second line), pick-to-done, and statistics — missing any one of them produced fake progress such as "the same task twice, 1/2".
- Project-record index upgraded: budget 500 → 1200, two layers (all module names + one latest decision per module); overflow only trims the summary, never the names or data on disk.

### 🧰 Tool-merge cleanup: 8 legacy tools no longer registered

- `git_query` / `git_submit` / `git_branch` / `git_stash` / `git_tag` / `git_remote` / `screen_capture` / `desktop_control` now implement an internal interface and only act as executors of `git` / `desktop`; they no longer enter the registry or the agent tool picker. Legacy names in saved configs are still mapped.
- Model-facing tools drop from 30 to 22; total schema size decreases.

### 📝 Prompts

- New section "Task progress: ride along": attach the list while finishing or starting a task; never spend a separate call just to mark it.
- New section "Project record": record on change, decisions must carry a reason; divided responsibilities with the lesson library (failures vs. trade-offs).
- New section "Plain-language replies": no code identifiers in prose; only clickable file paths and identifiers the user explicitly asked about.
- Removed `project_map` documentation (the tool no longer exists in the repo; the leftover config entry is cleaned up).

### 🖥️ Frontend

- Data-management page drops the "open version page" binding, matching the version/update page card changes.

### 🔢 Version bump

- `pom.xml` → 4.3.0; `frontend-v3/package.json` + lockfile; `electron/package.json` (including the `code-craft-4.3.0.jar` path) + lockfile; `CodeCraftMcpServer.SERVER_VERSION`; README badges (zh/en); 9 docs headers; `DEV_QUICKREF` / `RELEASE_CHECKLIST` build examples; `FAQ` version example.

### ⬆️ Upgrade notes

- Backend and frontend both changed: **rebuild/restart the backend and rebuild the frontend**. No database schema changes; overwrite install is fine.
- **Heads-up (cache cost)**: tool definitions change as a whole (30 → 22 plus a new optional field on each tool), so every active conversation rebuilds its prefix cache on the **first request after upgrading** — expensive for long conversations once, then stable. This is expected.
- The feature is on by default; disable it with `codecraft.task-progress.enabled` if not needed yet.

### ✅ Tests

- New `TaskProgressStoreTest` (43) / `TaskProgressSupportTest` (22) / `ToolDefinitionInjectionTest` (9); ledger tests extended to 74. 148 assertions passing.

## [4.2.3] - 2026-12-03

> **Review fixes and collaboration UX**: a functional audit of 4.2.2 uncovered four real defects in the
> activity panel and file reader, and the "switch to a background-delegated session and see no stream"
> path turned out to be three serialized delays (2.5s probe + duplicate loads + no first packet on resume).
> This release fixes them and bakes delegation budget rules into the tool descriptions, so they apply to
> every installation regardless of custom system prompts.

### 🤝 Fixed: multiple delegations to the same session overwrote each other

- **Root cause**: 4.2.2 keyed delegation rows by `conversationId`; when two active delegations shared a
  session (typically an `await` TIMEOUT followed by a `continue_session` retry to the same agent B), the
  later row overwrote the earlier one, undercounting `delegationCount`. Which row survived depended on
  hash iteration order — sometimes the stale TIMEOUT row survived and the panel showed
  "wait timed out (B still running)" for a delegation that no longer existed.
- **Fix**: delegation rows are collected in a separate list, deduplicated by `callId`, and appended
  independently; running tasks use `putIfAbsent` so the newest row wins instead of the oldest.

### 📄 Fixed: truncated file reads reported wrong total and remaining line counts

- **Root cause**: `FileOutputFormatter` printed `totalSeen` (a lower bound when truncated) as the total.
  With the 14KB byte gate, almost every file over 14KB is truncated — a 7,000-line file reported
  "Lines: ~350"; `remaining = totalLines - endLine` was always 0, printing "about 0 lines not shown",
  contradicting the truncation notice above. Models could conclude the file had been fully read.
- **Fix**: print "Lines: **at least** N" when truncated; drop the remaining-line calculation and state
  "output truncated, the rest of the file was not loaded into context", keeping the "start editing once
  you can locate the target" guidance.

### ⏹️ Fixed: status still showed COMPLETED on iteration limit

- The packed delegation result took `record.status` directly, while the `ITERATION_LIMIT` path intentionally
  leaves `status` untouched (the stream still ends normally and is marked completed). The body said
  "stopped" while the status field said COMPLETED, so the caller model could misread it as success.
- The status line now shows `ITERATION_LIMIT (incomplete, tool loop cap reached)`; the DB status is unchanged.

### 🧭 Fixed: "1 agent collaborating" shown even when only the local agent runs

- **Root cause**: the sidebar summary counted `running` (local streaming) as collaboration, so it always
  showed 1 while chatting with a single agent.
- **Fix**: `total` counts only `delegated` / `waiting` (real cross-agent delegations); `running` stays in
  the agent list's status dot as a local "running" indicator.

### ⚡ Fixed: switching to a background-delegated session took a long time to resume streaming

- **Three serialized causes**: ① `checkChatActiveTask` ran a fixed `sleep 2500ms` zombie probe before
  resuming the stream; ② `onSelectConversation` awaited message loading, then started the active-task
  check, which loaded messages again — 3–4 serialized requests; ③ resuming with `cursor=latest seq` makes
  the backend `skipWhile(seq <= cursor)` skip every buffered event, so if B was inside a long tool call
  (e.g. `mvn compile`) the client received no first packet at all and looked like the session had ended.
- **Fix**: ① the probe moved to the background and now only warns — it never aborts the stream, because a
  long tool call legitimately produces no events for a while; ② message loading and the active-task check
  run in parallel and share one promise, removing the duplicate request; ③ `subscribeToTask` now emits an
  immediate `task_status` first packet when a client subscribes.

### 🧰 Added: delegation / fork budget rules in tool descriptions

- The hard limits for multi-agent orchestration are now part of `agent_invoke` and `agent`
  `getDescription()` (sent on every request, independent of the project knowledge base or a custom system
  prompt, effective on a fresh install): ① when to do it yourself (single file / ≤30 lines / ≤2-file
  change / ≤3-file review); ② per-delegation caps (≤5 files, ≤3 check categories, 15–20 tool calls,
  `max_iterations` 20–30); ③ the five required instruction elements; ④ after two agents burn their
  budget, stop delegating and take over.

### 🔢 Version sync

- `pom.xml` → 4.2.3; `frontend-v3/package.json` + lockfile; `electron/package.json`
  (including the `code-craft-4.2.3.jar` path) + lockfile; `CodeCraftMcpServer.SERVER_VERSION`;
  README badges (zh/en); 9 docs headers; `DEV_QUICKREF` / `RELEASE_CHECKLIST` packaging examples;
  `FAQ` version sample.

### ⬆️ Upgrade notes

- Backend changed (`AgentActivityServiceImpl` / `AgentInvokeServiceImpl` / `DeepSeekServiceImpl` /
  `FileOutputFormatter` / two tool descriptions): rebuild or restart the backend. Frontend changed:
  rebuild the v3 bundle.
- No database schema changes; overwrite installation is fine.

## [4.2.2] - 2026-12-03

> **Observability and stability**: agent-to-agent invocation (`agent_invoke`) used to expose delegation
> progress only to the caller's conversation — what the delegated agent was doing, and for how long,
> was completely invisible. The tool loop also had a "never finished reading → keep reading" feedback
> loop, and a delegated agent hitting its iteration cap popped a confirmation dialog that the user could
> never see, stalling the whole chain for five minutes. This release projects "who is running and how far
> along" as a global snapshot into the top-left agent list and a collaboration panel, and removes the
> supply-side cause of repeated reads.

### 🤝 New: global activity visibility for agent_invoke

- **Previous problem**: delegation heartbeats were sent only to caller A's conversation and stored
  per-conversation on the frontend; switching to another agent made them invisible. The top-left agent
  list only counted local streaming conversations and had no slot for delegation data.
- **New backend endpoint `GET /api/agent-activity`**: merges `agent_task` runtime state (the source of
  truth) with the `agent_invoke` in-memory registry (delegation edges A→B) keyed by `conversationId`.
  Four merge rules are enforced: (1) conversation is the unique key, the registry only fills caller
  fields and never adds rows; (2) registry entries without a task row (`await=false` not yet created)
  become standalone rows; (3) **task status wins** — a registry `TIMEOUT` only downgrades to
  `waitTimedOut` and never marks a running task as failed; (4) `running` with no heartbeat for 15
  minutes becomes `STALE` (`updated_at` only refreshes every 50 events, so the threshold must tolerate
  long tool calls).
- **Ownership is fail-closed**: `userId == null` returns an empty snapshot; `callerUserId` must match
  exactly and records with unknown ownership are not returned; SQL filters on `conversation.user_id`.
  The ownership checks in `poll` / `cancel` were not relaxed at all.
- **Frontend**: the collapsed agent list shows a status dot (`↙` delegated / `↗` waiting / `!` failed)
  plus a breathing ring; the expanded row's subtitle becomes the current action with `↙N` / `↗N` / `●N`
  badges; the sidebar gains a persistent "N agents collaborating" line; the run bar entry becomes
  "⇄ Collaborate" with two physically separate tabs — "Delegation (agent_invoke)" and
  "Sub-agent (fork)", the latter labelled "in-process clone". The two data sources and their copy are
  never mixed.
- **Polling**: 3s while active / 10s when idle, paused when the page is hidden, stops after 3 consecutive
  failures, never starts when logged out.

### 🧠 Fix: the "never finished reading" feedback loop in the tool loop

- **Root cause**: `file_explorer` could emit up to 100KB per call, but the result was trimmed to 16KB
  before entering the context — roughly 84% discarded on every read — while the truncation marker said
  "use `start_line`/`end_line` to read in chunks", and the file footer said "about N more lines are not
  shown, use `page`/`page_size` to paginate". **Two imperative hints stacked** and the model read the
  same large file chunk by chunk: a 7000-line file took nearly 20 reads, and a single task racked up
  over a hundred `read` calls.
- **What changed**: (1) the tool-level output cap drops from 100KB to **14KB** (below the 16KB context
  budget) so "what is read == what enters the context", removing the double-trim mismatch; (2) the
  default read limit rises from 2000 to 5000 lines, making the byte cap the only effective gate so small
  files are read in one shot; (3) the "(not finished)" marker is gone; (4) both the pagination hint and
  the truncation guide now say "**if you can already locate the code to change, start editing — do not
  re-read this file**; when more is genuinely needed, use `grep` to find line numbers and read only that
  range (at most 300 lines at a time)".

### ⏹️ Fix: no more blocking dialog when a delegated agent hits its iteration cap

- **Previous problem**: when agent B hit its tool-loop cap it popped a confirmation dialog at "the user
  of the current conversation". That user usually is not looking at B's conversation, so
  `pendingQuestionStore` and `agent_task.pending_question_*` sat there for five minutes; if A used
  `await=true` it blocked as well, freezing the whole delegation chain. The user would later see a stale
  confirmation dialog when opening B's conversation.
- **Now**: in delegated mode (`apiRequest._internalTrust`) the agent **stops immediately** at the cap —
  no judge-driven extension, no dialog, no `pending_question` write. The reason is stored in
  `agent_task.error_message` with an `ITERATION_LIMIT` prefix; result packaging recognises it and returns
  `code=ITERATION_LIMIT` with two options: (1) `continue_session` + `max_iterations` to extend the budget,
  or (2) split the remaining work and delegate again.
- **New `max_iterations` parameter** on `agent_invoke`'s invoke action: A can set B's iteration budget
  explicitly on the first call or on a continuation (default 50, hard cap 200). The dialog / judge /
  extension logic for direct user chat is untouched.

### 🔄 Fix: auto-select the first conversation after switching agents

- **Root cause**: `loadConversations` already auto-opened the newest conversation when none was selected,
  but only under `!activeConversationId`; switching agents calls `onNewChat()` first, which sets a draft
  key (non-empty), so the condition never held.
- **What changed**: a new `selectFirstConversationIfAny()` is called after the list loads in both entry
  points — the sidebar switcher and the agent-management card. The list comes back ordered by
  `updated_at DESC`, so the first item is what the sidebar shows first; if the agent has no conversations
  the draft is kept.

### 🧭 Improvement: tool-selection guidance for agent vs agent_invoke

- `agent` (fork clone) and `agent_invoke` (cross-instance delegation) are different abstraction layers,
  but each description only explained itself, so the model often chose by "how much work" instead of
  "whose identity". Both descriptions now open with **"Difference from the other tool (a wrong pick
  wastes a round)"**: clone vs colleague, capability inheritance boundaries, a decision rule (parallel
  fan-out → `agent`; another person/role/working directory/session → `agent_invoke`), and two common
  mis-selection examples.
- Parameter-level hints were added too: `tools` must be a subset of the main agent's tool set,
  `context_mode` inherits the main agent's context, `agent_id` is a clone rather than an `agent_config`
  agent, and `target_agent` says to use `agent` for pure parallel splitting.
- The system prompt's agent-invocation section gained the same decision rule and mis-selection examples,
  forming a three-layer constraint: tool description + parameter descriptions + system prompt.

### 🐞 Fix: two data bugs in the activity snapshot

- **`conversation.title` does not exist** (the column is `name`): the SQL error was swallowed by a
  `catch`, making the running-task query always return empty — the activity list then contained only
  registry orphan rows and `runningCount` stayed 0. Changed to `c.name`, and that query's `catch`
  was raised from `warn` to `error` with a stack trace so future schema drift cannot fail silently.
- **`agent_task.status` lowercase `running` was not upper-cased**: statistics and the frontend both
  compare uppercase values, so `runningCount` was always 0 and `SESSION` items were never treated as
  active. `toSessionVO` now applies `toUpperCase()`.

### 🔢 Version sync

- `pom.xml` (4.2.2, artifact `code-craft-4.2.2.jar`)
- `frontend-v3/package.json` + `frontend-v3/package-lock.json` (2 entries in the header)
- `electron/package.json` (`version` + the JAR path in `extraResources`) + `electron/package-lock.json`
  (2 entries in the header)
- `CodeCraftMcpServer.SERVER_VERSION` → 4.2.2
- README badges (zh/en), 9 docs headers (version + updated date)
- 4 packaging command examples + the FAQ version example

### ⬆️ Upgrade notes

- **No database or API schema changes**: the activity snapshot only reads the existing `agent_task` /
  `conversation` tables plus the in-memory registry.
- **Java code changed, so restart the backend after upgrading**; frontend assets are rebuilt with the
  package, and an over-the-top install is enough.
- The new `GET /api/agent-activity` requires authentication (same token filter) and returns an empty
  snapshot when logged out.
- Delegated runs no longer pop the iteration-confirmation dialog: any leftover `pending_question_uuid`
  will not resurface after this release.

## [4.2.1] - 2026-12-01

> **Hotfix**: the 4.2.0 installer fails to start (the splash screen reports
> "backend process exited unexpectedly"). Root cause: the desktop build ships a jlink-trimmed JRE
> that has no `jdk.compiler` module, while 4.2.0's parser used the javac Tree API that only that
> module provides. The parser has been rewritten on top of Eclipse JDT's ASTParser and verified
> inside a trimmed JRE identical to the one we ship.

### 🐞 Fixed: 4.2.0 startup crash (`NoClassDefFoundError: com/sun/source/tree/Tree`)

- **Symptom**: the installed app exits the backend with code 1; the stack shows
  `Failed to introspect Class [JavaSourceIndexer]` → `NoClassDefFoundError: com/sun/source/tree/Tree`.
  Running from source (full JDK) works fine — only the packaged build reproduces it.
- **Root cause**: `com.sun.source.tree.*` lives in the **jdk.compiler** JDK module, but the desktop
  packaging step runs `jlink` with a trimmed module set (`java.base` / `java.sql` / `java.desktop` /
  `java.compiler` …) that **does not include jdk.compiler** (`java.compiler` is the compiler *API*;
  `jdk.compiler` is the javac *implementation*). Loading the `@Component` class during Spring's
  classpath scan therefore threw immediately.
- **Why testing missed it**: `mvn compile` and the smoke tests all run on a full JDK where
  `com.sun.source` always exists; the gap only appears in the trimmed runtime.
- **Fix**: replaced the javac Tree API with **Eclipse JDT's ASTParser** (the ECJ frontend) — pure
  Java, shipped as a plain jar, no JDK-internal dependency. `org.eclipse.jdt.core` was already
  pulled in for one-click formatting, so this costs zero extra size and avoids adding ~10+ MB of
  `jdk.compiler` to every installer.
- **Also**: bumped `CodeIndex.VERSION` from 1 to 2 so old javac-produced index caches are rebuilt.
- **Verification**: built a trimmed JRE with the **exact same jlink module list used by CI** and ran
  the index smoke tests inside it (interface resolution / JDK types returning empty / method jump
  targets exist) — all passed; `jdeps --jdk-internals` also confirms `org.eclipse.jdt.core` has
  zero JDK-internal API usage.

### 🔢 Version sync

- `pom.xml` (4.2.1, artifact `code-craft-4.2.1.jar`)
- `frontend-v3/package.json` + `frontend-v3/package-lock.json` (2 top-level entries)
- `electron/package.json` (`version` + the JAR path in `extraResources`) + `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` -> 4.2.1
- README badges (zh/en), 14 docs headers

### ⬆️ Upgrade notes

- **Upgrading from 4.2.0 requires this build**: the 4.2.0 installer cannot start.
- **No API or database changes**; in-place upgrade is fine.
- The symbol index is rebuilt on first start (~2–4s, look for "代码索引预热完成" in the log);
  old caches are no longer compatible.

---

## [4.2.0] - 2026-12-01

> **The editor went from "displaying code" to "understanding code"**: a project-wide symbol index
> (javac AST parsing + inverted tables) turns Ctrl+Click into a table lookup — indexing 858 Java files
> takes 2.7s once, every jump afterwards is sub-millisecond. Also adds one-click formatting
> (Eclipse JDT for Java, Prettier for web languages) and database "catalog → table → column" browsing.
> Plus fixes for terminal mojibake and a batch of UI details.

### ✨ Added: Code symbol index & Ctrl+Click navigation

- **Modeled after IntelliJ's Stub Index**: stores only cross-file declarations (types / methods /
  `implements` relations), never statements or local variables; persisted to
  `<project>/.codecraft/code-index.json` (already gitignored).
- **Parsing uses the JDK's built-in javac Tree API** (`JavacTask.parse()` with `-proc:none`),
  no third-party dependency; parsed in batches of 200 files so the ASTs don't all sit in the heap.
- **Incremental updates** keyed on file mtime + size; the index is warmed up asynchronously after
  startup, so the first click doesn't wait.
- **Resolution**: type names hit the type table (import-based disambiguation for same-named classes);
  method names first resolve the receiver's declared type from `receiver.method(`, then look up that
  type and its implementations. Results are scored same-file +200 / same-dir +40 to keep `list`-style
  collisions from jumping to an unrelated module.
- **JDK / third-party symbols return empty**: "not in the index" means "no source in this project" —
  this replaces the old "guess from import prefix + scan the whole repo" approach, so `List` / `Long` /
  `String` no longer jump to some coincidentally named file.
- New endpoints: `GET /api/project/definition`, `GET /api/project/symbols`.

### ✨ Added: One-click formatting

- **Java via backend** (`POST /api/project/format`): Eclipse JDT Core `CodeFormatter`, 4-space indent /
  120 columns, matching this project's style; tolerant of incomplete syntax (same behaviour as the Eclipse editor).
- **Web languages via Prettier**: 17 extensions (TS/JS/Vue/CSS/SCSS/LESS/HTML/JSON/MD/YAML);
  each parser is loaded through dynamic `import()`, so the main chunk stays the same size
  (the 865KB `typescript` parser is only fetched when needed).
- **Entry points**: toolbar button + `Shift+Alt+F` (VS Code) / `Ctrl+Alt+L` (IntelliJ).
- **Editor content only, never written to disk**: the replacement goes into undo history,
  so `Ctrl+Z` reverts it — save when satisfied.

### ✨ Added: Database "catalog → table → column" browsing

- Backend pulls catalog/schema/table/column metadata through JDBC `DatabaseMetaData`; a single
  `getTables` call normalises MySQL (catalog only), PostgreSQL (catalog+schema) and H2 (catalog+PUBLIC).
- New 880px drawer: two-level tree on the left, column details on the right
  (name / type / nullable / default / key / comment).
- Two-stage lazy loading (catalog+table on open, columns on table click); system schemas
  (`INFORMATION_SCHEMA` / `pg_catalog` / `mysql`) are filtered out.

### 🎨 UI: Three top bars collapsed into two

- Removed the standalone breadcrumb bar (its path info 100% duplicated the editor header) and moved
  "layout / chat / terminal / fullscreen" into the tab bar's right side.
- 104px across three rows → 64px across two rows, **freeing 40px of vertical space**.

### 🎨 UI: Tab bar restyled to the split-pane design

- Matches the design spec: 38px height, square tabs, vertical separators, active tab blending into the
  content area with a 2px accent bar on top.
- Paths rendered as breadcrumb segments (`src › main › java › ...`) with the full path in a tooltip.
- File-type icons are colour-coded (Vue / TS / Java / Python / JSON / CSS / HTML / SQL / YAML / Shell).

### 🎨 UI: Terminal panel

- Three title-bar buttons: minimise (hide only), maximise/restore (height only), close (destroy session).
- Minimise uses `v-show` instead of `v-if`, so **the session survives**; the status bar gained a
  persistent toggle so there's always an entry point.
- Terminal height is capped using a `ResizeObserver`-measured pixel value, so the status bar can no
  longer be pushed out of view.

### 🐞 Fixed: Terminal mojibake

- **Root cause**: Windows `cmd.exe` defaults to code page 936 (GBK), while node-pty always decodes
  output as UTF-8.
- **Fix**: inject encoding setup when spawning the shell — `/k chcp 65001 > nul` for cmd,
  `-NoLogo -NoExit -Command [Console]::OutputEncoding=...` for PowerShell (setting only
  `OutputEncoding` still leaves external programs like git/mvn garbled).
- Also corrected `defaultShell()` whose comment claimed PowerShell preference while the code always
  picked cmd (because `COMSPEC` is always set).

### 🐞 Fixed: Editor details

- **Unsaved dot never cleared**: CodeMirror normalises CRLF to LF while the comparison baseline was the
  raw disk content (CRLF), so "undo back to original" still counted as modified. Newlines are now
  normalised before comparison, and a "revert" button re-reads the file from disk.
- **No selection background**: the theme selector was prefixed with runtime-hashed class names (`ͼ1`)
  that break across `@codemirror/view` versions. Moved to a static stylesheet with `!important`,
  colour `rgba(124, 92, 252, 0.32)`.
- **Terminal inner box overflowing 12px**: `.cc-xterm`'s `inset` conflicted with `height: 100%`
  (`height` wins and drops `bottom`); changed to `height: auto`.

### 🐞 Fixed: Ctrl underline hints

- Three filters, all required: ① the word must exist in the project symbol table (excludes
  `String`/`List`/`HashMap`); ② it must not be inside a comment or string (decided by the CodeMirror
  syntax tree, not regex); ③ it must not be the declaration itself (`definition` node) — while the same
  name used as a **call** elsewhere still gets underlined.
- An earlier implementation filtered by name, which also killed legitimate call sites; now the
  decision is based on syntax position.

### 🔢 Version sync

- `pom.xml` (project version 4.2.0, artifact `code-craft-4.2.0.jar`)
- `frontend-v3/package.json` + `frontend-v3/package-lock.json` (2 top-level entries)
- `electron/package.json` (`version` + the `code-craft-4.2.0.jar` path in `extraResources`)
  + `electron/package-lock.json` (2 top-level entries)
- `CodeCraftMcpServer.SERVER_VERSION` -> 4.2.0
- README badges (zh/en), 14 docs headers, packaging command examples, FAQ version sample

### ⬆️ Upgrade notes

- **New backend endpoints** (`/api/project/definition`, `/api/project/symbols`, `/api/project/format`,
  `/api/db-connection/{id}/schema`, `/api/db-connection/{id}/schema/columns`) — restart required.
- **No database changes**; in-place upgrade is fine.
- New dependencies: `org.eclipse.jdt:org.eclipse.jdt.core:3.39.0` (backend) and `prettier@3.3.3`
  (frontend), both required at runtime.
- The first jump creates `<project>/.codecraft/code-index.json` (gitignored); deleting it triggers a rebuild.
- Formatting shortcuts: `Shift+Alt+F` / `Ctrl+Alt+L`; the mojibake fix lives in the Electron main
  process, so the desktop app must be restarted (or repackaged).

---

## [4.1.7] - 2026-12-01

> **Desktop automation upgraded from "guess coordinates from a screenshot" to "read real control
> information + coordinate-free actions"**: three new semantic actions (`click_element` /
> `set_value` / `focus_element`) drive controls through UIA Control Patterns without touching the
> mouse, so occlusion, minimized windows and DPI scaling no longer matter. When UIA cannot expose
> any control, the OS built-in OCR provides text anchors as a fallback.
> Controlled measurement (test window reporting its own PointToScreen truth + click-event receipts):
> coordinates of all 12 controls matched with **0 px error**; dense 36x24 buttons with 4 px gaps,
> duplicate-named buttons and a nested button were all hit precisely, with **0 mis-clicks**.

### ✨ Added: coordinate-free semantic actions (`click_element` / `set_value` / `focus_element`)

- **Capabilities**: driven by the control's own exposed patterns — `invoke` (buttons/menu items),
  `value` (text inputs), `select` (list items), `toggle` (check boxes), `expand` (combo boxes/tree nodes).
- **Element resolving**: prefers the `#N` index from the screenshot element list (backed by
  AutomationId + name + type + physical rect); also supports `name` + `elementType`. The script first
  tries an exact PropertyCondition lookup, then falls back to a full scan with scoring.
  Chinese element names travel through a UTF-8 JSON file, never through the command-line code page.
- **No silent fallback**: when a control has no matching pattern the script returns `no_pattern` and
  explains "this is a self-drawn / legacy control, use mouse_click on its rect center", including the
  rect — it never degrades into guessing.

### 🔍 Added: OCR fallback (Windows built-in OCR)

- When UIA exposes no control at all (self-drawn UI / games / elevated processes), `Windows.Media.Ocr`
  (OS built-in, zero third-party dependency) turns on-screen text into tappable anchors. Measured
  language pack `zh-Hans-CN`; a 1080p full screen yields ~80 lines in about 1 second.
- Images travel as a temporary PNG and results as UTF-8 JSON; image-pixel coordinates are converted
  back to physical screen pixels (scale-ratio branch kept for double-scaled images).
- New switch `desktop.capture.ocr-fallback` (on by default; disabling saves ~1 s per capture).

### 🚩 Fixed: element detection no longer degrades silently

- **Root cause**: the old implementation returned an empty list on any failure, so the model could not
  tell "this UI really has no controls" from "the detection pipeline is broken" — it kept eyeballing
  grid ticks and clicking wrong spots without knowing it was in degraded mode.
- **Fix**: detection results now carry a status (OK / EMPTY / UNSUPPORTED / FAILED) and the capture
  receipt explains the cause plus the recommended next step; element list lines are annotated with
  `[coordinate-free click]` / `[coordinate-free write]` / `[currently disabled]`.

### ⚡ Performance: UIA enumeration now uses CacheRequest batching

- **Root cause**: the old code read `Current` properties element by element — thousands of
  cross-process COM calls for 469 elements (about 1 second).
- **Fix**: `CacheRequest` batches all properties in one round trip; scanning 469 elements dropped to
  **37 ms**, and the whole detection went from ~2 s to ~1.1 s.
- Element cap raised 40 -> **80**; fixed a sorting defect where `Window` elements were squeezed out of
  the list by a screenful of buttons (some applications ended up with no window entry at all).
- Embedded `.ps1` files are now strictly ASCII: PowerShell 5.1 decodes BOM-less UTF-8 using the system
  ANSI code page, and an odd byte count in Chinese comments swallows the trailing newline, producing
  parse errors pointing at unrelated downstream lines.

### 🐞 Fixed (found in self-review): element list was lost on the OCR fallback path

- **Root cause**: the fallback list lived in a local variable, but the receipt was built from the old
  UIA result (empty list) — so the image showed `#1`~`#N` badges while the text had no list, and
  "no interactive element detected" was immediately followed by "N text lines recognized".
- **Fix**: extracted a pure `buildDetectionSection` function that always renders the list actually
  shown; OCR text blocks are rejected early on the Java side (they are not real controls, so a semantic
  action can only fail — rejecting early also saves a ~1 s script round trip).

### 🔢 Version sync

- `pom.xml` (project version 4.1.7, artifact `code-craft-4.1.7.jar`)
- `frontend-v3/package.json` + `frontend-v3/package-lock.json` (2 entries in the head)
- `electron/package.json` (`version` + the `code-craft-4.1.7.jar` path in `extraResources`)
  + `electron/package-lock.json` (2 entries in the head)
- `CodeCraftMcpServer.SERVER_VERSION` -> 4.1.7
- README badges (zh/en), 9 docs headers, 4 packaging command examples, FAQ version sample

### ⬆️ Upgrade notes

- **No backend API or database changes**; a plain overwrite install works.
- New config `desktop.capture.ocr-fallback` (default `true`), used together with the existing
  `desktop.capture.element-detection`.
- Applicability (measured): WPF / Electron / Qt applications expose full capabilities; **legacy WinForms /
  old Win32** controls only surface as `Pane` with no patterns, so they still require coordinate clicks
  (but those coordinates now come from precise reads rather than eyeballing); programs running elevated
  cannot be read at all — that is a system security boundary.

## [4.1.6] - 2026-12-01

> **A systematic prefix-cache fix for messages that were only added to memory but never persisted**:
> eight side branches in the tool loop built their own message and called `messages.add(...)` without
> the matching persistence call. On the next turn `buildMessagesFromHistory` rebuilt from DB without them,
> shifting every following message up by one slot and re-prefilling the whole suffix as cache misses.
> Measured on conversation 964, first shot: 185,610 input tokens, 70,912 hit / 114,698 miss (38.2%),
> while iterations 1–3 of the same turn stayed at 99.9%. This release persists all eight, and introduces
> a unified entry point that makes "add without persist" impossible at the API level.

### 🔧 Fix: Eight main-conversation messages were only added to memory, never persisted

- **Root cause**: `messages.add(...)` and `messagePersister.save*(...)` are two independent calls that each
  branch had to remember to pair. The tool loop has eight side branches; every new branch added another
  leak point, and it only surfaces across turns (in-turn hit rate still looked healthy at 99.9%).
- **The eight leak points**:
  - Lesson hint (`inject_lesson`): `persistTurnInjection` is idempotent on `(type, turnId)`, so a second
    tool failure within the same turn was treated as "already present" and skipped persistence while memory
    still received the message;
  - Auto-continue instruction after an empty reply / `finish_reason=length` truncation (user);
  - Mid-task supplement on the `concatWith` fallback path (user);
  - Sub-agent summary instruction once all sub-agents finish (user);
  - Assistant message for an empty reply (reasoning only, no content, no tools);
  - Half-truncated assistant reply when `max_tokens` cuts the output;
  - Tool result after the user rejects a tool call (the assistant with `tool_calls` was already persisted
    when the tool call completed; only the tool result was missing);
  - Tool result for the user-selected "custom message" path (same situation).
- **Approach**: persist each one, keeping the stored content byte-identical to the in-memory content
  (tool results are stored without the display wrapper and restored verbatim by `stripToolResultWrapper`).

### 🧱 Refactor: Unified entry `appendAndPersist` binds add and persist atomically

- **Why**: the structural reason leaks kept reappearing is the "two separate calls" design. As long as the
  API allows a bare add, new branches will keep leaking.
- **Approach**:
  - `appendAndPersist(messages, msg, persistAction)`: the only allowed entry for appending a new message.
    `persistAction` cannot be null — passing null throws `IllegalArgumentException`. A failed persist still
    adds the message to memory (so the current turn keeps working) but logs an ERROR so cross-turn breakage
    is visible immediately;
  - `appendExisting(messages, msg)`: the explicit exemption entry, only for messages already in DB
    (history rebuild copies, assistant copies already persisted when the tool call completed,
    `latest_reminder` synthesized from a user-message field, the first-turn system prompt placed at the head).
    It has a distinct name on purpose so every exemption can be found and reviewed by grepping `appendExisting`.
- **Result**: `messages.add(` dropped from 24 call sites to 6 — all of them the unified entry internals,
  historical comments, the pre-send request-body cleanup, or the first-turn system prompt placement.

### 🔧 Fix: Image-processing warnings modified memory without updating DB

- **Root cause**: when an uploaded image triggers a warning (asset expired, unsupported format, over limit),
  `FileVisionService.appendVisionWarnings` appends the warning text to the last user message's content. That
  is a rewrite of an already-persisted message; keeping it memory-only means the next turn's
  `buildHistoryUserContent` rebuilds from the original DB content and the prefix breaks from that message on.
- **Approach**: added `ConversationMessageMapper.updateUserContent` (scoped to `role='USER'`) and
  `MessagePersister.updateUserMessageContent`; after the warnings are appended, `syncLastUserContentToDb`
  writes the new content back. If the content has already been array-ified, it skips with a warning.

### 🔧 Fix: Sub-agent summary instruction rendered as a fake user bubble

- **Root cause**: the summary instruction was persisted via `saveUserMessage`, leaving `message_type=null`,
  so the frontend's `processMessageGroups` rendered it as a normal user message. Users saw a message they
  never sent: "All sub-agent tasks have completed… please output the final summary report".
- **Approach**: added `MessagePersister.TYPE_INJECT_SUMMARY = "inject_summary"` and
  `saveInjectedUserInstruction`; the sub-agent summary branch now uses it. Backend rebuild still restores it
  as `role=user`, so prefix continuity is unaffected; the frontend's existing `startsWith('inject_')` branch
  skips it automatically — no frontend change needed.

### ✅ Review: Order consistency between DB rebuild and in-memory construction

- Verified both chains step by step: DB uses id ASC → summary insertion → sanitizer → mode trimming →
  hoist → provider cleanup; memory uses rebuild → copy → static block append → image block injection →
  per-branch appends at the tail.
- Confirmed: `hoistSystemMessages` only hoists the real system prompt (`inject_*` blocks stay at their DB
  positions); `appendToFirstSystem` only appends to the real system prompt; image blocks use the persisted
  `file_id` and content-derived base64, stable across turns; `OutboundMessageNormalizer.reorder` only
  reorders fields, never the message list; all 14 tool-loop recursive calls pass the same `messages`
  reference. No further order-related breakage found.

### 🔢 Version sync
- `pom.xml` (project version → 4.1.6, artifact `code-craft-4.1.6.jar`)
- `frontend-v3/package.json` (`version`)
- `frontend-v3/package-lock.json` (2 occurrences in the header)
- `electron/package.json` (`version` + the `code-craft-4.1.6.jar` path in `extraResources`)
- `electron/package-lock.json` (2 occurrences in the header)
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.6
- 9 document headers, 4 packaging command examples, and the FAQ version example updated

### ⬆️ Upgrade notes
- No database schema changes, no configuration changes; overwrite installation is enough;
- Backend restart required (this fixes the context persistence and rebuild chain);
- No migration needed for existing conversations: already-persisted messages are unaffected, and the missing
  injection messages only affect their own turn — prefix continuity resumes from the next new turn.

---

## [4.1.5] - 2026-12-01

> **A prefix-cache fix for image-bearing user messages losing their multimodal blocks on cross-turn rebuild**:
> when a normal user message carries an uploaded image, the send-time content is a "text + file" multimodal
> array, but the next turn's DB rebuild only restored plain text, invalidating the whole suffix from that message.
> Measured on conversation 933: 17 requests / 5.73M input tokens in one turn, the first request hit only 9.18%
> (29,440 / 320,655) while the other 16 stayed at 98.5%–99.9%, dragging the turn hit rate down to **94.62%**.
> Also fixes a false "compacting" runtime status when the compaction watermark has not been reached.

### 🔧 Fix: Image-bearing user messages lose multimodal blocks on cross-turn rebuild

- **Root cause**: `ContextBuilder.buildHistoryUserContent()` only rebuilt multimodal blocks for
  `message_type=TYPE_DESKTOP_INJECT` (desktop screenshot injection). For normal user messages with images,
  persistence only writes a `file_reference` row while `content` stores plain text. At send time
  `FileVisionService.injectBlocksIntoLastUserMessage` turns it into a "text + file" array, but the cross-turn
  rebuild returned plain text — the same message in two shapes, so the prefix cache broke from that point on.
- **Evidence**: `ContextFingerprint` logged "conversation=933 iteration=0 first mismatch index=6, role: user → user,
  length 405 → 317 (diff -88)"; index 6 is the first user message of the conversation, carrying
  `file_asset_id=1187` (a PNG). The following 291,215 tokens were re-prefilled as a miss, leaving the first
  request at only 9.18% hit rate.
- **Approach**:
  - `buildMessagesFromHistory` now loads `file_reference` once per conversation into a
    `Map<messageId, assetIds>`, avoiding per-message queries on long conversations;
  - `buildHistoryUserContent` no longer restricts itself to `TYPE_DESKTOP_INJECT`; **any user message with
    asset references** rebuilds the same blocks via `buildFileBlocks` (which still accepts only supported image
    MIME types and filters out documents automatically);
  - the text block now uses `LinkedHashMap` so the `type → text` key order matches the send side byte-for-byte.
- **Result**: image-bearing history messages are byte-identical after rebuild, so a new turn no longer breaks at
  that message. If an asset is expired or its local copy is missing, the rebuild still falls back to plain text
  without blocking the main flow.

### 🔧 Fix: False "compacting context" status below the watermark

- **Root cause**: `CompactionService` called `markCompacting` before submitting the async pre-compaction task,
  and `getRuntimeStatus` used `precompressingConversations` (the conversation lock) as the runtime signal. The lock
  is taken before the threshold is evaluated, so frontend polling could see `compacting=true` and show
  "compacting context" (and lock the input box) even when no compaction was needed.
- **Approach**: keep the conversation lock before submission (to prevent concurrent duplicate tasks), but move
  `markCompacting` to after the DB read confirms the threshold is actually reached and compaction will run;
  `getRuntimeStatus` now checks `compactingStartedAt`, staying idle during evaluate-only windows.
- **Result**: no more false "compacting" indicator or locked input below the watermark; the status still shows
  correctly once real compaction starts.

### 🔢 Version sync
- `pom.xml` (project version → 4.1.5, artifact `code-craft-4.1.5.jar`)
- `frontend-v3/package.json` (`version`)
- `frontend-v3/package-lock.json` (2 occurrences in the header)
- `electron/package.json` (`version` + the `code-craft-4.1.5.jar` path in `extraResources`)
- `electron/package-lock.json` (2 occurrences in the header)
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.5
- 9 doc headers, 4 packaging command examples and the FAQ version example synced

### ⬆️ Upgrade notes
- No database or configuration changes; a simple overwrite install is enough;
- Restart the backend for the fix to take effect (it changes context rebuild and compaction runtime status);
- Existing conversations need no migration: persisted image-bearing messages regain their image blocks on the
  next rebuild automatically.

---

## [4.1.4] - 2026-12-01

> **A root-cause fix for cross-turn context prefix breakage**: converge the in-memory turn state and the
> DB-rebuilt history state onto a single message construction entry, so the outbound request body is byte-identical.
> Before the fix, the first request of a new turn hit only 18.29% / 49.44% cache (miss 132,624 / 164,815 tokens),
> and the miss size exactly equaled the content produced by the previous turn's tool loop, while `iteration>=1`
> within the same turn stayed at 99.7%+ (reusing the same in-memory list). After the fix both chains go through
> the same `reorder` gate, backed by 15 self-check assertions.

### 🔧 Fix: Cross-turn context prefix breakage

- **Root cause**: DeepSeek context cache matches on the request prefix. The same message had different shapes on the two chains — written into memory during the tool loop vs. rebuilt from the DB on the next turn: TOOL messages carried an extra `tool_name` field, field order differed, the emptiness rule for `content` differed, and `tool_calls` serialization differed. Since the prefix cache matches the longest common prefix, **everything after the first differing message is re-prefilled as a miss**.
- **Approach**: added `OutboundMessageNormalizer` as the single construction / normalization entry for outbound messages:
  - `assistantWithToolCalls` / `toolResult`: both chains share one constructor, with fixed field order `role → content? → tool_calls → reasoning_content` and `role → tool_call_id → content`;
  - `reorder`: final convergence before sending — fixed field order per role, drop non-protocol fields such as `tool_name` / `_xxx`, normalize null / NullNode to empty strings, and canonicalize `tool_calls` JSON (removing the difference between the SSE-accumulated form and the DB-deserialized form);
  - `stripInternalMessageFields` (the single outbound gate shared by the no-tool path and the tool loop) now runs `reorder` on every message, so any message source is converged to the same shape before the request is sent.
- **Rebuild side**: `ContextBuilder` now uses the same constructor for assistant / tool rebuilds instead of assembling them separately; `tool_name` no longer enters the request body.
- **Self-check**: added `OutboundMessageNormalizerTest` with 15 assertions covering assistant / tool / user / system, NullNode and idempotency — all passing.

### 🔢 Version sync
- `pom.xml` (project version → 4.1.4, artifact `code-craft-4.1.4.jar`)
- `frontend-v3/package.json` (`version`)
- `frontend-v3/package-lock.json` (2 occurrences in the header)
- `electron/package.json` (`version` + the `code-craft-4.1.4.jar` path in `extraResources`)
- `electron/package-lock.json` (2 occurrences in the header)
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.4

### ⬆️ Upgrade notes
- No database or configuration changes; a simple overwrite install is enough;
- Restart the backend for the fix to take effect (it changes the outbound request shape);
- Existing conversations need no migration: previously persisted messages are normalized by the unified `reorder` gate and can still be restored normally.

---

## [4.1.3] - 2026-12-01

> **A prompt-cache fix for injection-block position drift**: persist the real system prompt before
> injection blocks and the user message, and never append compact instructions into `inject_*` blocks,
> so that the persisted order is exactly the order the model sees.
> Evidence: a pure Q&A turn hit only 25.39% of the prompt cache, while long tool turns hit 99%+.
> The root cause was an injection/system block shifting near the front of the message list, which
> invalidated roughly 87k tokens of cached prefix after it.

### 🔧 Fix: first-turn system message was persisted after the user message

- Root cause: `prepareConversationContext` saved the user message first and back-filled the system
  message afterwards, producing `id(system) > id(first user)` in the database.
- Rebuilding therefore had to hoist the system message to the front every turn, so the model order
  could never match the database order.
- Fix: `handleChat` now checks `hasRealSystemMessage` and persists the real system prompt before
  injection blocks and the user message on the first turn.
- Result: new conversations naturally store `SYSTEM → inject_* → USER`; hoisting is a no-op for them.

### 🔧 Fix: compact instructions could be appended to an inject_* block

- Root cause: `appendToFirstSystem` picked the first message with `role=system`, which could be an
  injection block at the head of the list.
- Fix: only a real system message (`message_type` empty or `base_system`) is eligible; `inject_*`
  and legacy `[dynamic runtime injection]` blocks are skipped.

### 🧭 Principle: injection blocks are history messages, not system prompts

- `inject_detour` / `inject_skill_catalog` / `inject_exec_mode` / `inject_agents` / `inject_lesson`
  are rebuilt strictly in their persisted id order and never participate in system hoisting or merging.
- `hoistSystemMessages` is retained only for legacy conversations created before 2026-12-01 where
  the system message was stored after the first user message.

### ✅ Verification

- `mvn -q -DskipTests compile` passed.
- Version scan leftovers are limited to third-party dependencies (chalk / compress-commons) and
  historical CHANGELOG entries.

### 🔢 Version sync

- `pom.xml` (project version → 4.1.3, artifact `code-craft-4.1.3.jar`)
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-4.1.3.jar` path in `extraResources`)
- `electron/package-lock.json` (head project version only; dependency versions untouched)
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.3
- README badges (zh/en) + 9 document headers (version and updated date)

### ⬆️ Upgrade notes

- No database changes; a normal overwrite installation is enough.
- Restart the backend for the Java changes to take effect.
- Legacy conversations keep the compatibility hoisting path and remain usable.

## [4.1.2] - 2026-11-30

> **A reliability release for skill import / export**: fixes the duplicated `---` on lines 1–2 of an
> exported SKILL.md — which makes standard clients parse an empty frontmatter and refuse to load the
> skill — plus attachment overwrite, over-long field truncation and an oversized-file guard, and two
> data losses on the export → import round trip (confidence and description).
> **Includes a database column widening (skill.description → VARCHAR(1024)); the migration runs on
> backend restart, and installing over the previous version is safe.**

### 🐛 Fixed: exported SKILL.md had an empty frontmatter

The exported file started with two consecutive `---` lines. A standard parser takes everything between the first `---` and the next one — which is empty — so `name` and `description` were lost and the skill failed to load in clients such as Claude Code.

- Root cause: Jackson YAML (SnakeYAML underneath) enables `WRITE_DOC_START_MARKER` by default and emits its own `---` document marker, while `buildSkillMarkdown()` also wrote the opening frontmatter delimiter manually;
- Fix: disable that feature on the frontmatter-only `ObjectMapper`, so the delimiter is written exactly once;
- Trade-off: we did not switch to “let the serializer write the opening `---`” — the closing delimiter still has to be appended by hand, and splitting the pair across two writers invites the same drift again;
- Regression: six new B0 assertions parse the file the standard way (line-by-line until a closing `---`); the old test helper split loosely and happened to miss this bug.

### 🐛 Fixed: export could overwrite the generated SKILL.md

If the skill asset directory (`skills/<id>/`) contained a `SKILL.md` at its root, `copyAssets` copied it into the output directory with `REPLACE_EXISTING` — overwriting the standard file written moments earlier. The directory name looked right, but the content was an unknown file, and it was counted as an asset too.

- Fix: skip `SKILL.md` at the root (case-insensitive); `references/SKILL.md` remains an ordinary reference document and is still copied;
- Symmetry: import already skipped `SKILL.md`, so both directions now follow the same rule.

### 🐛 Fixed: over-long license / compatibility aborted the whole import

- The database columns are `VARCHAR(100)` / `VARCHAR(500)`, while a third-party SKILL.md is not bound by them — a 200-character license failed the insert with `Value too long`, surfacing to the user as a raw SQL error;
- Fix: import now goes through `truncateOrNull()`, truncating and reporting via warnings;
- Same edge class: the duplicate-name suffix now reserves room for `" (2)"` before truncating, so a name that is exactly 100 characters cannot become 104.

### 🐛 Fixed: an oversized SKILL.md could OOM the backend

- `Files.readString` had no size check, so picking a directory that contains a several-hundred-MB file of the same name could exhaust the heap;
- Fix: check `Files.size` against a 5 MB limit before reading, and return a readable error instead of letting the process run out of memory.

### ✨ Improved: confidence is restored when metadata provides it

- Export has always written `metadata.codecraft.confidence`, but import hard-coded 0.5 — a skill trained up to 0.96 over dozens of runs would drop back to zero after one round trip;
- Fix: restore the value as-is (validated to 0–1; invalid values fall back to 0.5 with a warning). Only a missing key starts at 0.5;
- Trade-off: we do not infer it from `usage_count` and friends — those are usage statistics, not training results.

### ✨ Improved: description uses 1024 characters everywhere

- Export filled up to the Agent Skills limit of 1024, but the database column was 500 and import could only accept 500 — an 800-character description lost half of its content on a round trip;
- Fix: `skill.description` widened to `VARCHAR(1024)` (old databases are migrated by the ALTER at the end of schema.sql), the import limit follows, and the skill edit drawer’s input limit moves from 200 to 1024;
- Export → database → import → manual editing now all agree on 1024, so no stage truncates anymore.

### ✅ Verification

- `SkillExportServiceTest`: 60 assertions pass (new E4: a stale source SKILL.md is neither mixed in nor counted);
- `SkillImportServiceTest`: 56 assertions pass (new C6/C7/C8/C9/C10: long-field truncation, name suffix within column width, oversized-file rejection, three confidence cases, 900-character description kept intact);
- `mvn test-compile` passes; on H2 2.3.232, `ALTER COLUMN ... SET DATA TYPE VARCHAR(1024)` was verified to take effect and keep `NOT NULL`.

### 🔢 Version sync

- `pom.xml` (project version → 4.1.2, artifact `code-craft-4.1.2.jar`)
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-4.1.2.jar` path in `extraResources`)
- `electron/package-lock.json` (project version in the header only; dependency versions untouched)
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.2
- README badges (ZH/EN) + nine documents’ version headers (version and updated date)

### ⬆️ Upgrade notes

- **Database change included**: `skill.description` widens from `VARCHAR(500)` to `VARCHAR(1024)` — a widen-only, backward-compatible change; existing data is untouched;
- The migration runs from `schema.sql` at startup (`spring.sql.init.mode=always`), **so restarting the backend is enough; no manual SQL needed**;
- SKILL.md files exported by older versions (with the duplicated `---`) can still be imported (the import parser is lenient); simply export again to get the standard format;
- Installing over the previous version is safe; no uninstall required.

## [4.1.1] - 2026-11-29

> **A frontend polish release**: the editor's syntax colors move to VSCode palettes and cover a dozen
> more languages; the file tree gains a project-root node, current-file highlight, dirty dots and a
> "reveal current file" button. **No backend API, database or config changes** — safe to install over 4.1.0.

### ✨ Added: "Reveal current file" in the file tree

The IDEA *Scroll from Source* equivalent, as a crosshair button in the tree toolbar:

- Expands **every ancestor** from the root down to the target file (works through single-chain
  compressed rows), scrolls the row into view, and moves the keyboard target to it
  (so `Ctrl+C` right after acts on that file);
- Shows an explicit toast when the target is outside the current project or has been deleted,
  instead of silently doing nothing;
- The button renders disabled when no file is open (new generic `.cc-icon-btn:disabled` style,
  including a `:hover` override).

### 🎨 Improved: editor syntax colors now use VSCode palettes

- Replaces CodeMirror's `defaultHighlightStyle`, which is designed for **light backgrounds**
  (keyword `#708` purple, string `#a11` dark red, type `#085` dark green) and looks neon on the
  `#1e1e1e` dark surface;
- Uses VSCode's own theme values — **Dark+** for dark, **Light+** for light — with only 7 hues
  (keyword blue / control-flow purple-pink / type cyan / string orange / number pale green /
  function yellow / variable pale blue). **Punctuation and operators are no longer colored**;
- The highlight style lives in a `Compartment`: switching dark/light reconfigures only that slot and
  does not rebuild the editor, so undo history, cursor and scroll position survive;
- `auto` mode follows `prefers-color-scheme` live, and the listener is removed on unmount.

### ✨ Added: syntax highlighting for scripts, configs and frontend files

Fixes "only Java gets highlighted", which had two root causes:

1. **Mismapped language ids**: `.vue` / `.html` were mapped to `xml` while `languageExtension()`
   switched on `'vue'` / `'html'` — those branches **could never match**, so every frontend file
   fell through to `default: return []` (plain text);
2. **Only 8 languages in the switch**: `bash`, `powershell`, `yaml`, `ini`, `dockerfile`, `diff`,
   `c`, `cpp`, `go`, `rust`, … had no branch at all.

Changes:

- New dependencies: `@codemirror/lang-xml` (real XML / SVG) and `@codemirror/legacy-modes`
  (CM6 ships no package for scripts/configs — wrapped via `StreamLanguage`);
- `language-detect.ts`: `vue → 'vue'`, `html/htm → 'html'`, XML/SVG stay `'xml'`; labels add
  `HTML` / `Vue` / `XML`;
- Branch count grows from 8 to 20+: official packages cover js/ts/json/vue/html/xml/css/scss/less/
  md/py/java/sql; legacy modes cover **bash / powershell / yaml / ini / dockerfile / diff / c / cpp /
  csharp / kotlin / go / ruby / swift / groovy**; Rust falls back to C-like (neither ships a Rust grammar);
- Color table gains `tagName` / `attributeValue` — without them HTML/Vue/XML tag names and attribute
  values stayed uncolored, i.e. "parsed but looks unhighlighted"; markdown heading / emphasis /
  strong / link / strikethrough / quote are added too.

> Bundle cost: the editor chunk grows `662 KB → 740 KB` (gzip `238 → 264 KB`) for a dozen more languages.

### 🎨 Improved: active tab styling and file-tree current-file highlight

- **Tab bar**: the active tab used `--card`, which is *darker* than the tab strip `--card-2` in the dark
  theme — the selected tab looked "sunken in", the very reason it felt unclear. Now an accent tint +
  accent border + a 2px top marker (matching the activity bar's `is-on` language);
- **File tree current file**: `ProjectFileTree` now reads the workspace store's active tab directly, so
  the drawer / code-view sidebar / workspace "Files" tab all stay consistent (previously only the
  drawer's embedded editor tracked it, so the code view never highlighted anything). Accent tint +
  left accent bar, text keeps the normal foreground color;
- **Dirty dots**: an orange 6px dot at the end of each file row (directories excluded), also in search results.

### ✨ Added: project-root node in the file tree

- The root directory is now a real **level-0** row (as in IDEA / VS Code) and can be collapsed;
  children start at level 1, so the indent deepens naturally;
- Collapsed roots skip loading children (one less request); switching roots / refreshing expands the
  new root by default (otherwise a refresh would leave a lone root row);
- Right-clicking the root lets you create files/folders at the project root (the context menu's
  create items already only show for directories).

### 🗑️ Removed: "New file / New folder" buttons from the tree toolbar

With the root as a real row, right-clicking it covers project-root creation; keeping toolbar entries
too would be a duplicate (both remain in the context menu). The now-uncalled `createTargetDir` /
`askNewFileHere` / `askNewFolderHere` helpers were removed as well.

### 🐛 Fixed

- **Dirty flag never reset after undo**: `WorkspaceFileView` watched `computed(dirty)`, but `Ctrl+Z`
  changes `content` and `original` almost simultaneously, so the intermediate `true → false` transition
  could be coalesced away → now watches the source array `[content, original]`;
- **Stale dirty flag after reload**: a persisted `tab.dirty=true` never fired the watch when the loaded
  content matched, leaving the orange dot and the "Unsaved" badge forever → `load()` now syncs it in
  `finally`;
- **Root row could be renamed / deleted**: once the root became a real row, the context menu had no
  row-level filter — renaming it would move the working directory, deleting it would trash the whole
  project. Menu entries now use `v-if="!isRootRow(row)"`, plus a guard inside `askRename` / `doDelete`;
- **Path separator mismatch broke highlight / dots / reveal**: workspace `payload.path` comes from chat
  file links as forward slashes (`E:/a/b`) while the tree's `row.path` is backend-built with backslashes
  (`E:\a\b`); strict `===` treated one file as two → new module-level `normPath()` (comparison only)
  used by row highlight, dirty dots and post-reveal selection;
- **Reveal button greyed out while a panel tab (Files / Git / Terminal) was active**: those tabs carry no
  `path`, so reading only the active tab blanked `highlightPath` → falls back to the last file-carrying
  tab in the same pane.

### 🔢 Version bump

- `pom.xml` (project version → 4.1.1, artifact `code-craft-4.1.1.jar`)
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-4.1.1.jar` path in `extraResources`) /
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.1
- `README` / `README_EN` version badges

---

## [4.1.0] - 2026-11-29

> **A shape upgrade**: adds the "Code View" four-pane workbench (activity bar / side panel / editor /
> chat panel) and **removes the classic frontend** — v3 is now the only frontend, and the site root
> `/` 302-redirects to `/v3/`.

### ✨ Added: Code View (IDE four-pane workbench)

A segmented control (Chat / Code) is now fixed in the chat header (same control in both modes).
Switching to Code View lays out:

```
Activity bar 48px → side panel (resizable) → editor (tabs / split / terminal) → chat panel (resizable)
```

- **Activity bar**: Project / Source Control / Sessions / Agents + Settings + Account.
  Clicking the active item again collapses the panel; a badge lights up when background tasks run;
- **Side panel** reuses existing components: `ProjectFileTree`, `GitChangePanel`, a simplified
  session list (search / switch / new / status badges) and `ChatAgentPicker`.
  Full session management (rename / export / delete) stays in Chat View — no features removed;
- **Editor**: multi-tab + split + CodeMirror 6 + breadcrumbs + bottom terminal (xterm mounted
  on demand) + a status bar with the real Git branch;
- **Chat panel** reuses the same `.cc-chat` DOM (scroll position, draft and collapsed state survive
  the switch), turned from the main column into a fixed-width right pane.

**Drag-to-resize (symmetric)**:

| Pane | Drag edge | Range | Double-click reset | Guard |
|---|---|---|---|---|
| Side panel (file tree) | right edge | 190~520px | 260 | editor keeps ≥420px |
| Chat panel | left edge | 340~720px | 400 | same; relaxed when the side panel is collapsed |

Widths and collapse state persist in the `ideLayout` store (`v3.ide-layout`) and are clamped once
via an idempotent `normalize()` on restore (persisted values bypass setter clamps).

**Editor fullscreen (zen)**: editor only, exit with Esc or the floating button (not persisted).

**Shortcuts** (all except the mode switch only apply in Code View):

| Shortcut | Action |
|---|---|
| `Ctrl+Shift+L` | toggle Chat / Code view (works in both) |
| `Ctrl+B` | collapse / expand side panel |
| `Ctrl+J` | collapse / expand bottom terminal |
| `Ctrl+Alt+F` | editor fullscreen |
| `Ctrl+Alt+C` | collapse / expand chat panel |

> `Ctrl+B` / `Ctrl+J` are ignored while typing in an input or the code editor
> (prevents collapsing the side panel from the chat composer).

### 🗑️ Removed: classic frontend (v3 is the only entry)

- Deleted `frontend/` (classic source) and `src/main/resources/static/` (classic build output);
- **Root `/` and legacy SPA routes 302 to `/v3/`** (`SpaConfig`). Redirect instead of forward:
  v3's Vite `base: './'` resolves relative paths from a directory-style URL; forwarding would turn
  `./assets/` into `/assets/` → 404 white screen;
- `pom.xml` builds only `frontend-v3` (`install-node-and-npm` workingDirectory now points there);
- **Electron backend probe accepts 302**: `httpProbe` now returns `location`, and the "is this our
  backend" check is "page fingerprint **or** 3xx with location → `/v3/`". Otherwise the empty body
  of the redirect would be misread as "port taken by a foreign program" and the backend would refuse
  to start;
- Removed the account-menu "Switch to classic" button, `utils/ui-version.ts` and the
  `cc.uiVersion` preference; `scripts/sync-version.sh` no longer references `frontend/`.

### ✨ Added: single-child directory compression in the file tree

- A directory whose only child is another directory is merged into one row
  (e.g. `java/com/example/agentdeepseek`); stops at siblings / files / empty dirs / depth 6;
- The merged row's identity is the **deepest** directory: expand, context-menu create and drop
  targets all apply there;
- Guards: at most 60 directories probed per level (**counted by directories**, files don't consume
  the budget), results cached per start directory, cache cleared on `refresh()` / root change,
  failed requests stop merging at the current level.

### 🐛 Fixed

- **Persisted widths bypassed clamps**: `v3.ide-layout` overwrote refs directly, so a bad stored
  value (0 / null) meant "panel width 0 after refresh and dragging cannot recover" →
  idempotent `normalize()` on entering the chat page;
- **Three drag handlers leaked window listeners on unmount** (side panel / terminal / chat panel):
  switching views mid-drag kept rewriting hidden pane widths and left the `col-resize` cursor stuck
  → saved cleanup + `onBeforeUnmount`, shared by `pointerup / pointercancel / unmount`;
- **`Ctrl+B` / `Ctrl+J` stole keystrokes from inputs** → typing-state guard;
- **Concurrent file-tree rebuilds overwrote each other** (compression prefetch made rebuild slower):
  a stale result could hide a newly expanded level → `rebuildSeq` drops stale results;
- **`cc-code-layout` left on `<html>` after AppShell unmount** (login page title bar used the
  single-column layout).

### 🔢 Version sync

- `pom.xml` (4.1.0, artifact `code-craft-4.1.0.jar`)
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + `extraResources` jar path) / `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 4.1.0
- README / README_EN badges, docs header versions

### ⚠️ Upgrade notes

- A **full rebuild is required** (`mvn clean package` also builds the v3 frontend);
- Old bookmarks (`/chat-assistant` etc.) do not 404 — they 302 to the v3 home;
- Desktop startup address is unchanged (still the root path; `loadURL` follows the 302);
- With `-DskipFrontend=true` you must have built the frontend manually first, otherwise the jar
  contains no `/v3/` resources.

## [4.0.3] - 2026-11-29

> **⚠️ This version was re-released.** The first 4.0.3 build registered a duplicate
> main-process IPC channel (`shell:showItemInFolder` was registered twice — the project
> already had that handler). Electron throws while **loading the main process** when
> `ipcMain.handle` is registered twice, so the **app crashed on startup**.
> The duplicate handler has been removed and the same version number re-published —
> if you installed the crashing build, please download and install again.
> Functionality matches the rest of this entry; no other changes.

> **Fixes "drag to desktop does nothing" and "paste from desktop fails"**, and adds
> "Reveal in Explorer" as the practical way to get a file onto the desktop.
> Drag-out never actually worked in 4.0.1 / 4.0.2 — the required `preventDefault()` was missing.

### 🐛 Fix: dragging to the desktop did nothing (present since 4.0.1)

- **Root cause**: Electron's official `startDrag` example calls **`event.preventDefault()` first**.
  Without it, Chromium keeps running its own HTML5 drag flow and the main process's
  `webContents.startDrag` is silently ignored — `ipcRenderer.send` succeeds, the main process
  runs, but no native drag ever starts;
- Symptom: "drag out, the ghost snaps back, nothing on the desktop", with **no error at all**;
- Both 4.0.1 (when it still required Alt) and 4.0.2 (after Alt was removed) missed this;
- **Fixed** by calling `ev.preventDefault()` before `startDrag`. The browser path never reaches
  this line (`if (!api?.startDrag) return` returns earlier), so HTML5 dragging is unaffected.

### 🐛 Fix: copying a file on the desktop then pasting in the tree said "no files in clipboard"

- **Root cause**: 4.0.2 only read the `FileNameW` clipboard format. Different Electron / Windows
  versions write the same "copy file" action under different format names — `CF_HDROP` is the
  system standard name, `FileNameW` is Chromium's internal name, and only one of them may be
  readable in a given environment;
- **Fixed**: tries `CF_HDROP` → `FileNameW` → `FileName` in order and returns the first that parses;
- Also handles **two data layouts**: DROPFILES (first 4 bytes are the offset to the file list)
  and a bare UTF-16LE path list with no header — decided by checking whether the decoded offset
  falls inside the buffer;
- When nothing parses, `clipboard.availableFormats()` is logged to the main-process console so the
  next report of the same issue immediately shows which format name to try;
- The front-end error now distinguishes "nothing was copied" from "copied in the tree without
  selecting a row" — previously only the first case was mentioned, which made it look broken.

### ✨ New: Reveal in Explorer

- Right-click menu gains **"Reveal in Explorer"** (desktop client only), opening the containing
  folder with the file **highlighted**;
- **Why it exists**: the browser engine forbids writing **files** to the system clipboard
  (text / HTML / images only), so "tree `Ctrl+C` → desktop `Ctrl+V`" is **technically impossible**.
  This menu item is the substitute: open the folder, copy once yourself;
- Uses `shell.showItemInFolder` rather than `openPath` so the file is selected — in a folder with
  hundreds of entries the user doesn't have to hunt for it.

### 🔄 Copy fix

- The context-menu hint still read "hold **Alt** to drag out to the system" even though 4.0.2
  removed the modifier. Now reads "desktop: drag straight out to export; move inside the tree via
  cut → paste".

### 📌 Full state of the three paths

| Requirement | Status |
|---|---|
| Desktop → tree (drag) | ✅ Container-level drop, target is a directory row or blank area (root) |
| Desktop → tree (Ctrl+C / V) | ✅ Fixed in this release (multi-format read) |
| Tree → desktop (drag) | ✅ Fixed in this release (`preventDefault`) |
| Tree → desktop (Ctrl+C / V) | ❌ **Impossible by design**; use "Reveal in Explorer" |
| Moving files inside the tree | ✅ Right-click cut → paste (desktop drag is taken over by startDrag) |

### 🔢 Version sync

`pom.xml` (4.0.3, artifact `code-craft-4.0.3.jar`) / `frontend-v3` / `frontend` / `electron`
(including the `extraResources` jar path) / `CodeCraftMcpServer.SERVER_VERSION` /
README badges / 13 docs headers / DEV_QUICKREF and RELEASE_CHECKLIST examples / FAQ.

### ⬆️ Upgrade notes

- No schema changes; overwrite-install works;
- **Electron-side changes** (`main.js` / `preload.js`) require a **full repackage**;
- After upgrading, verify all three paths: drag out, drag in, copy-then-paste from the desktop;
- Clipboard **reading** remains Windows-only (`FileNameW` / `CF_HDROP` are Windows formats).

---

## [4.0.2] - 2026-11-28

> **Real file icons + manual completion mode + shortcuts page + system clipboard paste.**
> Text badges are replaced by the real `vscode-icons` glyphs. FIM completion gains an
> `Alt+Q` manual trigger and an auto/manual switch. Adds a keyboard-shortcuts reference page
> and support for pasting files copied in Explorer straight into the file tree.

### ✨ File icons: text badges → real glyphs

- 14 real icons fetched from Iconify's **`vscode-icons`** set (Java cup, Vue's three-segment V,
  TypeScript's T block, Markdown's M↓ frame) replace the tinted text badges;
- **Why inlined instead of installing `@iconify-json/vscode-icons`**: that package is a ~3 MB
  full JSON bundle which Rollup cannot tree-shake by property access; the 14 icons used here
  total ~8 KB;
- **Why `addIcon` offline registration is mandatory**: `@iconify/vue` fetches from
  `api.iconify.design` at runtime by default, so a packaged Electron app with no network
  would show nothing at all;
- **Three-tier fallback**: glyph → text badge → generic document icon. No filename renders blank;
- **Cost**: main chunk gzip +13.87 kB (≈6 kB iconify runtime + ≈8 kB icon data).

### ✨ Manual completion mode

- **`Alt+Q`** manual trigger, chosen for being a **single-handed** combination
  (left thumb on Alt, left ring finger on Q). `Ctrl+I` needs both hands; `Ctrl+Space`
  is almost always captured by Chinese IMEs;
- Works in **both** modes: in auto mode it skips the 350 ms debounce and requests immediately;
- New **auto / manual** toggle in the editor header, using text rather than an icon —
  when `Alt+Q` appears to do nothing, the first thing a user needs to check is the current mode;
- **Manual mode sends no requests while typing**; only `Alt+Q` triggers. Switching to manual
  shows a one-time toast with the key combination;
- Manual mode renders a **`…` placeholder** immediately: the 200–1500 ms gap between keypress
  and result with no visual feedback makes users press repeatedly;
- Mode lives in `settings.fimMode`, persisted via `persist: true`, default `auto`.

### ✨ Shortcuts reference page

- New **Settings → System → Shortcuts** (`/shortcuts`), **5 groups, 24 bindings**, each with
  a context note ("active when the file tree has focus") and edge-case remarks;
- **Single source of truth**: all data comes from `utils/shortcuts.ts`; the page only renders it.
  The usual failure of shortcut docs is code changing while the doc doesn't;
- Bindings were collected by scanning the codebase, not from memory;
- Adds `i-keyboard` (previously missing from the sprite).

### ✨ Paste from the system clipboard

- Supports copying files in Explorer/desktop and pasting them into the file tree with `Ctrl+V`;
- **Why it must run in the main process**: Windows stores this as `CF_HDROP`, and Chromium
  deliberately does **not** expose it as `clipboardData.files` — the renderer receives nothing;
- The main process reads the raw `FileNameW` buffer and parses the DROPFILES structure
  (first 4 bytes are the offset to the file list, then NUL-terminated UTF-16LE paths,
  the list terminated by a double NUL);
- `preload.js` exposes `readClipboardFiles`; the renderer reuses the existing `fsOperation('copy')`.

### 🐛 Fixes

- **`Ctrl+V` was completely dead**: paste sat behind `if (!row) return`, so with no selected row
  it returned silently. Copying a file, clicking empty space to deselect, then pasting did nothing;
- **Two drag overlays**: `.cc-composer`'s outline and `.cc-composer-drop`'s border both drew a box,
  the latter covering the whole wrapper (larger than the input). The border and background are gone;
- **Git panel badge styling broken** (regression from 4.0.1): the file tree moved to inline styles
  while the Git panel still passed a solid `background`, producing solid fill plus dark text.

### 🔄 Interaction change

- **Removed the "paste to root" button added in 4.0.1.** It existed because the root is not a row
  the context menu can target, but a toolbar button for it felt bolted on. The rule is now natural:
  **if no row is selected, `Ctrl+V` pastes into the root.**

### 🔢 Version sync

`pom.xml` (4.0.2, artifact `code-craft-4.0.2.jar`) / `frontend-v3` / `frontend` / `electron`
(including the `extraResources` jar path) / `CodeCraftMcpServer.SERVER_VERSION` /
README badges / 13 docs headers / DEV_QUICKREF and RELEASE_CHECKLIST examples / FAQ.

### ⬆️ Upgrade notes

- No schema changes; overwrite-install works;
- **Electron-side changes** (`main.js` / `preload.js` gained a clipboard IPC) require a
  **full repackage** — `npm run dev` will not hot-reload main-process code;
- **System clipboard paste is Windows-only** for now: `FileNameW` is a Windows clipboard format,
  macOS/Linux return an empty array with an explicit message;
- Behaviour change: `Ctrl+V` with no selection pastes into the project root;
- Behaviour change: file icons switched from text badges to glyphs (visible change).

---

## [4.0.1] - 2026-11-28

> **File-tree interaction fixes + drag-to-desktop working + drawer escape hatch.**
> Single click now only selects (so `Ctrl+C` finally works), double click opens.
> Adds a "paste to project root" entry point and stops the whole tree from collapsing
> after a paste. Drag-and-drop to the desktop now works — the root cause was relative
> paths being silently dropped by the main process. The drawer gets a way back to tabs.

### ✨ File tree interaction

- **Single click selects, double click opens.** Previously a single click opened the file,
  leaving no chance to select it for `Ctrl+C`. Directories still expand on single click.
- **"Paste to root" entry point.** The context-menu paste needs a row to target, and the
  project root is not a row — pasting into the root was previously impossible.
  The toolbar now shows a button **only while the clipboard is non-empty**.
- **Dropping files onto empty list space** now works, with the root as the drop target
  and a full-width dashed highlight. Previously only individual rows had drop handlers.

### ✨ Drag to desktop / Explorer

- **No modifier key required** — just drag, for both files and folders. The previous
  version required holding Alt, which is a hidden gesture users could never discover.
- **Root cause fixed: relative paths were silently discarded.** `row.path` is relative to
  the project root (the backend resolves it with `resolveInside(root, path)`), but the main
  process had `if (!path.isAbsolute(filePath)) return`, and `ipcRenderer.send` is one-way,
  so the renderer never knew. The renderer now converts to an absolute path first,
  detecting the format so it stays correct if the backend ever returns absolute paths.
- **Trade-off**: on desktop, "drag to move into another folder" no longer works — use
  cut/paste from the context menu. The browser has no `startDrag` and keeps standard
  HTML5 drag, so in-tree moving still works there.

### ✨ Right panel

- **Drawer now has a "tab mode" button.** `workspaceMode` is persisted (`persist: true`),
  and the only way back was a switch inside the appearance settings page — users could not
  find it and restarting kept them in drawer mode, effectively trapping them. The drawer
  header now offers a one-click switch back that also expands the workspace.

### 🐛 Fixes

- **Tree collapsed after every paste**: `refresh()` hard-coded `expanded.value = new Set()`,
  and five operations (create / paste / delete / restore / rename) all call it. It now keeps
  the expansion state by default and only clears it when the root itself changes.
- **Badge styling broken in the Git panel**: the previous release removed the white text
  from `.cc-ftree__badge` in favour of inline styles, but the Git panel still passed a solid
  `background`, producing solid fill plus dark inherited text — worse than before.
  Both panels now share `fileBadgeStyle()`.
- **`dragSource` residue made drag-in permanently dead**: after `startDrag` takes over,
  the DOM `dragend` may never fire, leaving the drag state set; drag-in relies on
  `if (dragSource.value) return`. One drag-out would silently break drag-in afterwards.
  The state is now cleared immediately after `startDrag`.

### 🎨 Visual

- **File-type badges reworked**: solid saturated block + 6.5px white text →
  **14% tinted background + primary-colour text + 38% border**, 18×16 → 20×16,
  6.5px → 7.5px. A row of "coloured paper" becomes a row of subtle tinted chips.
- **Drop overlay aligned with the composer**: `inset: 0` made it span the full width of
  `.cc-composer-wrap` while the composer itself is `max-width: var(--content-max)` centred.
  Added `max-width` + `margin: auto`.

### 🔢 Version sync

`pom.xml` (4.0.1, artifact `code-craft-4.0.1.jar`) / `frontend-v3` / `frontend` / `electron`
(including the `extraResources` jar path) / `CodeCraftMcpServer.SERVER_VERSION` /
README badges / 13 docs headers / DEV_QUICKREF and RELEASE_CHECKLIST examples / FAQ.

### ⬆️ Upgrade notes

- No schema changes; overwrite-install works;
- Front-end only (5 files) — **rebuild and repackage** required;
- Behaviour change: single click no longer opens files in the tree, double click does;
- Behaviour change: on desktop, dragging exports to the system; use cut/paste to move in-tree.

---

## [4.0.0] - 2026-11-28

> **Editor engine replacement + AI code completion + project-memory redesign.**
> The code editor moves from a hand-rolled pseudo-rich-text layer (`pre` + transparent `textarea`)
> to **CodeMirror 6**. Project files become writable (copy / move / delete / restore / rename / mkdir / touch).
> The directory knowledge base is **removed entirely** and replaced by a **task ledger**
> (`task_plan.md` / `progress.md` / `findings.md`).
> Adds **SKILL.md import / export** with asset directories, **AGENTS.md / CLAUDE.md** project-instruction
> support, and **FIM ghost-text completion** in the editor.

### ✨ Editor replaced with CodeMirror 6

- `CodeEditor.vue` rewritten, **net -153 lines**, gaining syntax highlighting, bracket matching,
  auto-indent, undo history, search panel and selection drawing;
- **Zero changes at the seam**: `modelValue` / `original` / `save` / `close` unchanged —
  `ProjectFileTree` and `WorkspaceFileView` not touched;
- Theme runs on CSS variables, follows light/dark automatically;
- **Why not Monaco**: the project uses Vite 8, Monaco needs workers + build plugins whose ecosystem
  lags behind mainline Vite; CM6 is plain ESM with native Vite support;
- Loaded via `defineAsyncComponent`, so CM6 (660 kB) becomes its own chunk:
  **main chunk gzip 331.55 → 188.22 kB (-43.6%)**.

### ✨ FIM ghost-text completion

- `FimService` + `POST /api/code/complete`, using DeepSeek's `/beta/completions`
  (not `chat/completions` — FIM sends `prompt` + `suffix`);
- **Credentials reuse the chat provider**: `api_key` / `base_url` / `model` read from `llm_provider`,
  no new yml config, no chance of "chat works but completion 401";
- `base_url` normalisation (`.../v1`, `.../v1/chat/completions` → `.../beta`), 12 test cases;
- Ghost text via `Decoration.widget` anchored to a document position — **no pixel measurement**;
- `ghostKeymap` registered before `indentWithTab`; ghost invalidated on any doc/selection change;
  stale responses dropped by sequence number.

### ✨ Project file panel becomes writable

- `ProjectFsController` (`/api/project/fs/*`) with seven endpoints:
  `copy` / `move` / `delete` / `restore` / `rename` / `mkdir` / `touch`;
- `delete` is paired with `restore` — deletions are recoverable rather than destructive;
- Deliberately its own controller: `ProjectController` holds read-only queries only,
  so future permission interceptors can be applied per-controller;
- `ProjectFileTree.vue` (+747): context menu, drag-and-drop move, inline rename, search hits.

### 🔄 Directory knowledge base replaced by a task ledger (net -3062 lines)

- **Removed**: `ProjectMapService` (1872), `ModuleResolver` (403), `SymbolScanner` (504),
  `ProjectMapTool` (283);
- **Added** `TaskLedgerService` (832) writing three files for cross-session recovery:
  `task_plan.md` (rewritten), `progress.md` (append-only), `findings.md` (append-only);
- **Rationale**: a code map records "what files exist" — the model can `glob`/`grep`/`tree` that itself,
  so injecting 1100 tokens every turn is a net loss; a task ledger records "how far this job got" —
  **the model cannot look that up**;
- Append-only is deliberate: rewriting always loses information.

### ✨ AGENTS.md / CLAUDE.md support

- `AgentsDocService` (424): detects the file, AGENTS.md wins, degrades to a heading list above ~4000 chars,
  re-injects only when content changed or was covered by compaction (decided from the DB, not memory);
- Sub-agents inherit it via their system prompt;
- The agent may only change it on explicit user request — edits are surfaced in the tool result;
- Front-end shows a one-time pill notice.

### ✨ SKILL.md interoperability

- `SkillExportService` (510): standard `SKILL.md` + directory. Frontmatter serialised with Jackson YAML
  (never hand-assembled), directory name must equal `name`, existing target refused rather than overwritten;
- `SkillImportService` (553): copies only the three standard subdirectories plus root files —
  **no recursion into other root subdirectories** (would copy `node_modules`), skips dotfiles;
- `SkillAssetService` (288): assets under `skills/<id>/{scripts,references,assets}`,
  directory named by ID, listing scanned from disk on every call;
- `SkillAssetsDrawer.vue`, plus changes across `SkillController` / `SkillMapper` / `SkillTool` / `SkillService`.

### 🐛 Fixes

- Ghost text leaking across file switches; spurious completion request on file open (CM6 `Annotation`);
- Completion cache key corruption from `int` sign-extension; per-request DB lookup (30 s cache);
- Placeholder API key `__MUST_CONFIGURE_API_KEY__` treated as real; `.env.*` files missing badges;
  timer surviving component unmount.

### 🧪 Tests

Seven new test classes covering every new subsystem (agents doc ×2, task ledger, skill
import/export/asset, FIM base-url with 12 cases).

### 🔢 Version sync

`pom.xml` (4.0.0, artifact `code-craft-4.0.0.jar`) / `frontend-v3` / `electron`
(including the `extraResources` jar path) / `CodeCraftMcpServer.SERVER_VERSION` /
README badges / 13 docs headers / DEV_QUICKREF and RELEASE_CHECKLIST examples / FAQ.

### ⬆️ Upgrade notes

- No destructive schema migration; overwrite-install works;
- Backend restart required (`FimService` bean + `/api/code/complete`);
- **Front end gains 14 CodeMirror dependencies**: restart `npm run dev` (Vite must re-optimise),
  rebuild for packaged builds;
- Completion requires an enabled DeepSeek provider with an API key; without one the editor behaves
  exactly as before, just without ghost text;
- **FIM supports DeepSeek only** — `/beta/completions` is currently DeepSeek-specific.

---

## [3.6.2] - 2026-11-26

> **Fixes the 400 (unknown language) error when sending messages in the 3.6.1 installer build**:
> the bundled JRE is trimmed by jlink and its module list omitted `jdk.localedata`, so every
> non-English language name fell back to its English form (`zh → Chinese`), which DeepSeek's
> `latest_reminder` language enumeration rejects. Language names now come from a built-in
> official whitelist and no longer depend on runtime locale data; illegal values already stored
> in history are dropped when the context is rebuilt.

### 🔧 latest_reminder language value now uses the official whitelist

- **Root cause**: 3.6.1 computed the language name with `Locale.getDisplayLanguage()`. A full JDK
  (dev machines) returns `中文`, but the bundled JRE lacking `jdk.localedata` returns `Chinese`.
  DeepSeek requires `language` to be the name written in that language and validates it against
  an enumeration, so the request fails with 400:
  `Invalid 'messages[x].content': unknown language 'Chinese'`;
- `LatestReminderService` adds a `LANGUAGE_LABELS` whitelist map (the 69 official values copied
  verbatim). Chinese is split by region into `中文` / `中文繁體` / `中文香港`; languages outside
  the whitelist fall back to `English`;
- `weekday` now uses built-in Chinese/English weekday tables, preventing a mismatch such as
  `language=中文` paired with `Thu` under a trimmed JRE;
- Added `sanitizeForSend()`: validates stored values (field count, date, language whitelist) and
  discards illegal ones;
- `ContextBuilder` calls that validation before synthesizing a reminder — the official docs allow
  omitting historical reminders (only lowering context cache hits), so dirty values are never
  sent to the API again.

### 📦 Packaging now includes jdk.localedata (root fix)

- `.github/workflows/release.yml` (Windows / macOS / Linux), `scripts/build.bat` and
  `scripts/build.sh`: `jdk.localedata` is appended to the jlink `--add-modules` list, together
  with `--include-locales=zh,en` to keep the artifact size in check;
- `BUILD_AND_RUN.md`, `docs/RELEASE_CHECKLIST.md` and `RELEASE_CHECKLIST_EN.md` are updated
  accordingly;
- Build scripts skip trimming when `electron/jre` already exists, so that directory must be
  deleted before rebuilding after this upgrade.

### ✅ Verification

- Measured with the same Locale snippet: a full JDK prints `中文 / 中国 / 星期四`, while a jlink
  JRE without `jdk.localedata` prints `Chinese / China / Thu`, matching the production error;
- `LatestReminderServiceCheck` 22/22 PASS (three Chinese variants, German, Norwegian falling back
  to English, `Chinese` / `Korean` dirty values rejected); `ContextBuilderTrimTest` 5/5 PASS;
  `mvn -DskipTests test-compile` passes.

### 🔢 Version sync

- `pom.xml` (project version → 3.6.2, artifact `code-craft-3.6.2.jar`)
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-3.6.2.jar` path in `extraResources`) /
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.6.2
- README / README_EN badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST packaging examples,
  FAQ version sample

### ⬆️ Upgrade notes

- No database schema migration is required; a normal over-the-top install works;
- Restarting the backend is required;
- Sessions created while 3.6.1 was installed contain dirty `latest_reminder` values
  (`...,App,Chinese`). They are dropped automatically when the context is rebuilt — do not edit
  the database by hand;
- When packaging yourself, delete `electron/jre` before trimming; otherwise the build script
  skips trimming and the old JRE still lacks locale data.

---

## [3.6.1] - 2026-11-26

> **DeepSeek user metadata + screenshot context-cache fix**: Integrates DeepSeek Chat
> Completions' `latest_reminder` role, injecting the App-side date/weekday/location/platform/
> language metadata before each user message. The metadata is persisted with the user message
> and replayed stably when history is rebuilt. Only the DeepSeek adapter emits it; other
> providers are filtered both during history construction and at the request egress. This
> release also fixes the cross-turn prefix break caused by desktop screenshot injection
> messages having different shapes in memory (text+file) and after DB rebuild (plain text).
> Backend restart required; adds a `conversation_message.latest_reminder` column that is
> migrated automatically at startup.

### 🧭 DeepSeek latest_reminder metadata

- Added `LatestReminderService`: the date uses `LocalDate.now()` in the App timezone (falling
  back to the system timezone), location is derived from the IANA timezone to a country/region,
  language is determined by location, platform is always `App`, and weekday is localized;
- The content follows the official `<date>,<weekday>,<location>,<platform>,<language>` format,
  for example `2026-11-26,星期四,中国,App,中文`;
- No IP geolocation is performed, so a proxy egress datacenter is never mistaken for the user's
  real location; the App reports timezone/locale via
  `Intl.DateTimeFormat().resolvedOptions().timeZone` and `navigator.language`;
- Old messages are not backfilled because their original location/language cannot be restored;
  the feature starts with new messages after the upgrade. The official docs allow history to
  omit older reminders.

### 🧩 Unified adapter entry and two-layer filtering

- `LLMClient` adds the `supportsLatestReminder()` capability switch and the
  `prepareMessages()` cleanup entry point;
- `DeepSeekClient` enables it only when `ProviderRegistry` resolves adapterType=DEEPSEEK.
  When an unregistered template falls back to DeepSeekClient, the capability is explicitly
  disabled so non-DeepSeek gateways never receive an unsupported role;
- `ContextBuilder` resolves the active provider before building history; unsupported providers
  never synthesize reminders;
- The main chat path and tool loop clean messages again before sending;
  `AbstractLLMClient.buildRequestBody()` provides an egress fallback. If trimming/compaction
  leaves a reminder not immediately followed by a user message, it is pruned to avoid a
  DeepSeek 400.

### 🗄️ Persistence and history rebuild

- Added the nullable `conversation_message.latest_reminder` column (LONGTEXT), migrated at
  startup with `ALTER TABLE ... ADD COLUMN IF NOT EXISTS`;
- Normal user messages and mid-task supplement messages each generate one reminder on save;
  desktop screenshot injections are not user turns and do not generate one;
- During rebuild, `ContextBuilder` synthesizes a standalone `role=latest_reminder` message
  before the owning user message. It does not add a DB row and does not change the 3.6.0
  injection-block order or frontend bubble aggregation;
- Each historical reminder is fixed with its user row, keeping the cross-turn prefix stable
  instead of changing every turn and invalidating the whole cache prefix.

### 🛠️ Provider resolution edge-case fixes

- `entryProviderCode` now follows the same priority as the main LLM selection: when
  `providerCode` is unavailable, it resolves the real provider through `providerId`. This fixes
  history construction/compaction provider selection for Agents configured with providerId only;
- `DeepSeekClient` gains a `latestReminderSupported` constructor flag, separating protocol
  fallback from a real DeepSeek platform.

### 🖼️ Desktop screenshot context-prefix fix

- Added `FileReferenceMapper.selectAssetIdsByMessageId()` to load screenshot assets for an
  injected message;
- `ContextBuilder` now rebuilds `desktop_inject` messages with the same text+file shape as the
  in-memory request, fixing the cross-turn prefix break at
  `index=390 role=user 759→671 (delta -88)`;
- Missing assets or build failures fall back to plain text without affecting the main path.
  Long sessions with many screenshots still have repeated file IO; a messageId-level cache can
  be added later.

### 🔢 Version synchronization

- `pom.xml` (project version → 3.6.1, artifact `code-craft-3.6.1.jar`)
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-3.6.1.jar` path in `extraResources`) /
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.6.1
- README / README_EN badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST packaging
  examples, and the FAQ version example

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes); the
  `conversation_message.latest_reminder` column is migrated automatically at startup and the
  build supports overwrite installation;
- Existing messages keep `latest_reminder` empty; new messages start writing it;
- Non-DeepSeek providers never receive the role; switching providers rebuilds the prefix once
  as expected;
- Third-party gateways with unregistered templates still fall back to DeepSeekClient as before,
  but will not receive this role.

---

## [3.6.0] - 2026-11-26

> **Context injection persistence and compaction adaptation**: Previously the detour hint,
> skill catalog, execution mode and project knowledge base were injected as transient SYSTEM
> messages. They were never persisted, their position drifted across tool iterations, and
> compaction could not distinguish them from the real system prompt. This release persists
> these blocks per turn, fixes their order before the current user message, stores the real
> system prompt separately on first use, and lets the compaction watermark cover old blocks.
> It also fixes the first-turn system-prompt misdetection, stale injected blocks after
> compaction, and the frontend context-size display not refreshing. Backend restart required;
> reuses the existing `message_type` column, **no database schema change**.

### 🧩 Context injection persistence (real system prompt vs injected blocks)

- Added injection types: `base_system` / `inject_detour` / `inject_skill_catalog` /
  `inject_exec_mode` / `inject_kb` / `inject_lesson`, reusing
  `conversation_message.message_type` with no new column;
- First-turn detection now uses `countRealSystemMessages` and only counts the real system
  prompt; injected blocks are no longer mistaken for an existing system prompt, fixing the
  P0 where the real system prompt was never persisted;
- `hoistSystemMessages` now hoists only the real system prompt; detour hint, skill catalog,
  execution mode and project knowledge base keep their database id order, fixed before the
  current user message;
- The real system prompt is saved on the first turn and never compacted; injected blocks are
  covered by the compaction watermark, with legacy dynamic blocks kept compatible.

### 📌 Fixed per-turn injection order

- Order: detour hint → skill catalog → execution mode → project knowledge base → user message
  (attachment notice + original text + image reference placeholder);
- Injected blocks are persisted before the user message and deduplicated by
  `turnId + message_type`; when `turnId` is absent, each turn is persisted with a WARN instead
  of being skipped by content equality;
- The tool-failure hint is now persisted as `inject_lesson`, appended after the failure and
  consumed once; the in-memory message carries `_messageType` so compaction can identify it;
- Attachment notice and image reference placeholder are persisted with the user message; the
  image binary still travels through the separate image channel and is not written into context;
- Tool definitions still live in the request-level `tools` field, not persisted or injected
  as messages.

### 🗜️ Compaction adaptation

- `selectForContext` keeps only the real system prompt plus messages after the watermark;
  old injected blocks and legacy dynamic blocks are covered by the watermark;
- `applyCompactionRecords` / `insertSummaryBefore` use `message_type` to distinguish the real
  system prompt from injected blocks; the summary is inserted after the real system prompt and
  before injected blocks;
- `replaceInMemory` now drops old `inject_*` blocks and legacy dynamic blocks inside the
  compacted range, keeping the real system prompt and the current protect-band injected blocks;
  this fixes the mismatch where the current request still carried old blocks while the next
  rebuild no longer had them, causing the estimate not to drop and the request body to differ;
- Compaction input still sends only user bodies and assistant bodies; injected blocks and tool
  results do not enter the summary.

### 🖥️ Frontend rendering and context-size refresh

- Both frontends skip `inject_` blocks: they are not rendered as chat messages and do not break
  assistant message grouping;
- User bubbles strip the attachment notice and image reference placeholder; token counts are
  estimated from the stripped body, so hint text no longer inflates the context display;
- The new frontend adds `refreshRealContextTokens`, which calls
  `/conversation/{id}/context-stats` after each turn (done / user abort / error abort), after a
  guard compaction completes, and after async compaction finishes, so the number drops
  immediately after compaction;
- The classic frontend still uses the frontend character estimate and does not call the real
  context API.

### 🧹 Legacy cleanup and P2 fixes

- Removed the language-enforcement instruction and its two injection sites; the model now
  follows the user's language naturally;
- Removed unused legacy code: `sessionLessonHintCache`, `takeLessonHintOnce`,
  `placeDynamicBlocksAtTail`, `dynamicBlockMessage`, `injectDetourHintAtTaskStart`, and the
  content-based deduplication method;
- `stripInternalMessageFields` now copies only messages containing internal `_` fields and
  reuses the rest, reducing memory/CPU overhead at the request exit for long conversations;
- Fixed the issue where content-based deduplication skipped later turns when `turnId` was
  absent; each turn is now persisted with a WARN.

### 🔢 Version sync

- `pom.xml` (project version → 3.6.0, artifact `code-craft-3.6.0.jar`)
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-3.6.0.jar` path in `extraResources`) /
  `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.6.0
- README / README_EN badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST build examples,
  FAQ version sample

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes); reuses the existing `message_type` column,
  **no database schema change**, overwrite installation is fine;
- After upgrading an old conversation, the real system prompt is re-evaluated and backfilled
  using the "real system prompt only" rule;
- Legacy dynamic blocks (`[动态运行时注入]`) remain compatible and are covered by the
  compaction watermark;
- Persisted injected blocks add SYSTEM messages to history; both frontends filter them, so they
  never appear as user/assistant bubbles;
- Port 8084 keeps running the old code until the app is normally exited and restarted.

---

## [3.5.0] - 2026-11-26

> **Context compaction: input slimming + visible status**. The compaction request used to pack
> reasoning, tool results and system messages into the prompt. A large share of each 150k-char
> batch was thinking chains and tool output that the real request had already stripped, which
> both slowed compaction down and made the 45-second timeout easy to hit. This release sends
> only "user question body + assistant reply body" to the compaction model, skips the LLM call
> for batches with no body text, and adds a `compaction_status` event plus an async compaction
> status API. The frontend can now show compaction progress and lock the conversation input.
> The 15-second guard heartbeat also moved from the reasoning stream (which accumulates) to a
> latest-state-wins event. Backend restart required; **no database schema change**.

### 🔧 Compaction input slimming (shared by async and guard paths)

- `formatMessagesForCompaction` now emits only USER / ASSISTANT `content`;
  `reasoning`, `TOOL` and `SYSTEM` messages are skipped entirely;
- If a batch has no body text after filtering, **the LLM is not called at all**
  (no empty prompt waiting for a timeout): the previous summary is returned and the
  watermark still advances;
- Added an `EMPTY_BATCH_SUMMARY` placeholder so an empty batch never returns `null`
  and aborts the whole compaction run;
- The compaction prompt now states that tool calls and thinking traces were omitted
  and must not be invented.

### ✨ Compaction status visibility (`compaction_status`)

- Guard compaction emits a new `compaction_status` SSE event: `running` at start,
  `running` every 15 seconds (with increasing `elapsedSec`), and `done` at the end;
  the heartbeat no longer goes through `reasoning_content`;
- The frontend keeps only the latest status per conversation, so "15s / 30s elapsed"
  replaces the previous line instead of accumulating;
- New endpoint `GET /api/deepseek/compaction/status` returning
  `compacting / elapsedSec / phase` (`guard` = guard compaction, `async` = async pre-compaction);
- Async pre-compaction starts after the request ends, when the SSE stream is already closed;
  the frontend polls this endpoint instead (every 2 seconds, unlocking after 3 consecutive
  false results to cover the window where the stream ended but the backend task has not
  acquired its lock yet).

### ⏸️ Conversation input locked during compaction

- New frontend: `ChatComposer` gains `compactionRunning / compactionElapsed`, shows a status
  bar, and disables the textarea, attachments, prompt optimization and send button;
- Classic frontend: reuses the `stream-indicator` bar, adds `isCompacting` to the textarea,
  attachment and optimize buttons, and adds a second guard in `sendMessage`;
- Both frontends resume polling in the request `finally`, on page refresh and on conversation
  switch (`checkChatActiveTask` / `checkAndReconnect`);
- Deleting a conversation and promoting a draft key now also clear / migrate the compaction
  state and polling timers, avoiding stale locks and idle timers.

### 🔢 Version sync

- `pom.xml` (project version → 3.5.0, artifact `code-craft-3.5.0.jar`)
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-3.5.0.jar` path in `extraResources`) / `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.5.0
- README / README_EN badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST build examples, FAQ version example

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes); **no database schema change**, overwrite install is fine;
- Compaction summaries no longer contain tool results (errors, file paths, command output),
  so historical fidelity may drop. If this causes more "amnesia", the next step is
  "tool-result folding" (keep key lines) instead of excluding them entirely;
- The conversation input is locked while async compaction runs and unlocks automatically when it
  finishes. A failed status query is treated as "not compacting" so input never stays locked forever;
- Existing summaries are preserved; the new behavior applies from the next compaction run.

---

## [3.4.9] - 2026-11-25

> **Root-cause fix for the 72-char prefix break on cross-turn first shots + LLM request context dumper**:
> After v3.4.8 fixed "assistant body persisted as NULL", cross-turn first shots were still being
> re-prefilled in full. Two warnings were captured in the log:
> `index=59 length 119→191 (diff 72)` and `index=104 length 99→171 (diff 72)`.
> The culprit was the injection that prepended a **72-character language directive** into every
> user message body: it mutates memory only (never persisted), and user messages *dynamically
> appended during the tool loop* (mid-turn supplement / desktop inject) missed the injection point.
> On the next turn the DB rebuild re-injected it → the same index changed shape → roughly 14k tokens
> after that index were recomputed as cache misses.
> This release **removes that injection entirely** and keeps language enforcement on a single
> system instruction. It also adds an **LLM request context dumper** that writes the real outbound
> messages per turn to disk (keeping the latest 3 files) so you can verify byte-by-byte whether the
> assistant body was included and whether the context broke.
> Backend restart required; **no database schema change**.

### 🔍 Problem: every cross-turn first shot breaks at a user message (+72 chars)

Two warnings on the same conversation, one per cross-turn first shot:

```
20:12:53 WARN ContextFingerprint [cache warning] message prefix break — conversation=353 turn=0
  first mismatch index=104 role: user → user, length: 99 → 171 (diff 72)
19:50:07 WARN ContextFingerprint [cache warning] message prefix break — conversation=353 turn=0
  first mismatch index=59  role: user → user, length: 119 → 191 (diff 72)
```

Both diffs are exactly **72 characters**, matching the constant inside
`ContextBuilder.injectLanguageIntoUserMessages` (`"\n\n【系统强制】你接下来必须用中文思考…"`).

### 🧩 Root cause: memory-only injection vs. user messages appended mid-tool-loop

The method walked `messages` **at request preparation time** and prepended the directive to every
user message (idempotent via a marker). It mutates memory only and **never persists**, so the
prefix-cache precondition is "the same message must be byte-identical between the in-memory state
and the DB rebuild".

But user messages **appended dynamically during the tool loop** (`supplement_inject`, `desktop_inject`)
are added *after* the request has been sent — long past the injection point:

```
turn N   : prepare (inject once) → send → … → user sends "mid-turn supplement" → added to memory (not injected)
turn N+1 : rebuild from DB → inject again → the same message gains 72 characters
         → everything after that index is re-prefilled as cache misses (~14k tokens measured)
```

Before v3.4.8 the "assistant body persisted as NULL" defect was stacked on top of this.

### 🔧 Fix: remove the user-message language injection entirely

- Deleted `ContextBuilder#injectLanguageIntoUserMessages` and the legacy entry
  `injectLanguageIntoLastUserMessage` (including Javadoc); an explanatory comment is kept in place.
- Removed both call sites:
  - `DeepSeekServiceImpl#handleStreamingPhase` (no-tool path)
  - `DeepSeekServiceImpl#prepareConversationContext` (tool-loop path)
- Language enforcement now relies on **one single system instruction** (`buildLanguageInstruction()`,
  inserted at the head of the list: fixed position, constant content). User messages always keep the
  DB original text — **no in-memory rewriting at all**.

### ✨ New: LLM request context dumper (forensics for "missing body / broken prefix")

Logs only report lengths and tokens; they cannot answer "what exactly was sent this round".
New `util/LlmContextDumper` writes the **sanitized, actually-outbound** `requestBody.messages` to disk:

| Item | Rule |
|---|---|
| File granularity | One file per user turn (all tool-loop iterations of the same turnId append to it) |
| File name | `turn-<yyyyMMdd-HHmmss>-c<conversationId>-<turnId>.txt` |
| Retention | **Latest 3 files only**; older files are deleted by filename timestamp |
| Output strategy | First iteration of a turn is **full**; later iterations only emit "new" and "changed" messages, flagged `⚠️changed (previous fingerprint: …)` |
| Per-message fields | `role / content_len / content body / reasoning_len / tool_calls / tool_call_id` |
| Summary line | `system / user / assistant (with body X / without body Y) / tool` |
| Directory | `<LOG_PATH>/context-dumps` (`runtime/logs/context-dumps` on desktop) |
| Switch | `-Dllm.context-dump.enabled=false` disables it entirely (enabled by default) |
| Cost | Fields longer than 20k chars are truncated with the total length noted; any exception is WARN-only and never blocks the main path |

### 🔢 Version sync

- `pom.xml` (project version → 3.4.9, artifact `code-craft-3.4.9.jar`)
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-3.4.9.jar` path in `extraResources`) / `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.9
- README / README_EN badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST build examples, FAQ version sample

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes); **no database schema change**, overwrite install is fine.
- **The first turn of every existing conversation will miss the cache once**: previously sent user
  messages carried the 72-char directive and no longer do, so the prefix changes as a one-time cost;
  it stabilizes from the second turn on.
- The dump directory is created automatically on first use; disable it with
  `-Dllm.context-dump.enabled=false` when you no longer need forensics.
- User messages in existing conversations were always stored as original text in the DB; this fix
  makes the **sending side** go back to the original text.

---

## [3.4.8] - 2026-11-25

> **Root-cause fix for "the session keeps restating the initial task"**:
> it was neither context bloat nor compaction failing to trigger —
> it was **assistant message bodies (content) being persisted as NULL**.
> Measured on conversation 644: 74 of 252 assistant messages (29%) had an empty body.
> When history is rebuilt, those messages degenerate to bare `tool_calls`, so the model
> cannot see what it said in the previous round and restates the task goal every round.
> This release fixes both the collection timing and the persistence variable, so the
> reply body survives in all three context modes (full / balanced / compact).
> Backend restart required; **no database schema change**.

### 🔍 The problem: even a 0-context session repeats itself

The reported symptom was "the session keeps restating the initial task". The first
hypothesis was context bloat degrading attention, but measurement ruled it out:

- conversation 644 (507 messages / 608K characters of reasoning) repeated visibly;
- conversation 676 (**brand-new, 0 context**, starting from a single user message) repeated too.

Repeating with zero context means the problem is not accumulated history but
**what gets assembled into each request**.

Querying the database produced hard evidence:

```
conversation 644 assistant messages : 252
of which content is NULL          : 74 (29%)
reasoning is non-empty for all    → thinking was intact, the body was swallowed
```

And this is how a content-less message is rebuilt into history:

```java
String content = msg.getContent();
if (content != null && !content.isEmpty()) {
    messageMap.put("content", content);   // NULL → the content field is simply omitted
}
```

So the model sees a history of "assistant turns with no body + tool results" and
**has no idea what it said or how far it got**, so it reorganises its wording and
restates the task goal every round — exactly the reported repetition.

### 🔧 Fix 1: collect the body before the tool_calls branch

The old order was "check `tool_calls` first, `return` when complete, collect the body after":

```java
// OLD
JsonNode toolCalls = delta.path("tool_calls");
if (complete) { ...save message...; return ...; }              // ← returns here
String extractedContent = ...; contentCollector.append(...);   // ← never reached
```

DeepSeek packs **the body and `tool_calls` into the same frame** during parallel tool
calls, so that frame's body could never reach `contentCollector`.

This release moves collection ahead of the branch:

```java
// NEW
String chunkContent = ctxClient.extractContentFromStreamChunk(data);
if (chunkContent != null && !chunkContent.isEmpty()) {
    contentCollector.append(chunkContent);
}

// check tool_calls (only after this point may we return early)
JsonNode toolCalls = delta.path("tool_calls");
```

### 🔧 Fix 2: persist the content that was actually computed (the core bug)

The old code computed a `content` value with three levels of fallback, then persisted
a different variable:

```java
// OLD: computed, then thrown away
String content = extracted.get("content");
if (content == null || content.isEmpty()) {
    content = contentCollector.toString();
    if (content.isEmpty()) content = fullResponseSoFar;
}
...
String collectedContent = contentCollector.toString();   // ← this is what got saved
saveConversationMessage(..., collectedContent, ...);
```

`contentCollector` only holds frames **without** `tool_calls`, so when the body shares a
frame with `tool_calls` it is necessarily empty — the body was stored as NULL.

This release changes it to `String collectedContent = content;`, making the fallback
chain actually effective.

**The `content = fullResponseSoFar` fallback is also removed**: that is raw SSE protocol
text (`data: {...}` frames concatenated) and would pollute history. When both sources are
empty it genuinely means the model only called tools without speaking, in which case
`saveAssistantReasoning` is the correct semantics.

### 🔧 Fix 3: keep the in-memory copy identical to what is persisted

`collectedContentStr` feeds the **in-memory** assistant message for the current round and
was also read from the bare `contentCollector`:

```java
// OLD
String collectedContentStr = contentCollector != null ? contentCollector.toString() : "";
// NEW
String collectedContentStr = content != null ? content : "";
```

This matters because within one tool loop `messages` accumulates in memory — if the body is
missing there, the model loses context on the **very next iteration**, without waiting for
the next user turn.

### 🔧 Fix 4: remove the duplicated body collection

Once Fix 1 moves collection earlier, the original block must be deleted in the same change,
otherwise every frame is appended twice and the body is duplicated verbatim.

### 🔢 Version bump

- `pom.xml` (project version → 3.4.8, artifact `code-craft-3.4.8.jar`)
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + the `code-craft-3.4.8.jar` path in `extraResources`) / `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.8
- README / README_EN badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST build examples, FAQ version sample

### ⬆️ Upgrade notes

- **Backend changed, restart required** (or repackage and reinstall);
- **No database schema change**, no migration; overwrite install is fine, existing
  conversations and settings are untouched;
- Bodies already stored as NULL in existing conversations are **not backfilled**
  (the data is simply not there); the new logic only guarantees no further loss;
- Context mode semantics confirmed in this release: all three modes keep
  "user message + tool calls + reply body"; they differ only in whether historical
  reasoning is passed back and whether historical tool results are summarised.

---

## [3.4.7] - 2026-11-25

> **Root-cause fix for "compaction never fires → context exceeds the 1M window and returns 400"**:
> for the same request the pre-flight estimate was 115,847 tokens while the API reported
> 1,229,069 real prompt tokens (**10.6× apart**) — the guard kept believing "only 116K, nowhere
> near the 85% threshold", so compaction never triggered and the conversation grew until DeepSeek
> rejected it at 1,048,576. Meanwhile the UI showed "56.3K" because it only counted the 5 rounds
> loaded by pagination, so users could not see the danger.
> This release switches the estimate to "max(calibrated, char-based)", breaks the calibration
> deadlock, and makes the UI show the real backend value per full / balanced / compact mode.
> Backend restart required; **no database schema change**.

### 🔍 The problem: three contradicting numbers for one conversation

Measured on a real conversation (1,635 messages):

```
Frontend "context"      56.3K        ← only the 5 rounds loaded so far
Pre-flight estimate     115,847      ← CL100K tokens × calibration ratio
Real API prompt_tokens  1,229,069    ← already beyond the 1M limit
Actual request body     2,891,302 chars
```

Two consequences:

1. **Compaction never fired**: the guard threshold is 85% of the 1M limit = 850K, while it saw
   116K — the `conversation_compaction` table stayed **empty for that conversation**;
2. **Users could not judge the risk**: the UI showed 56K while the real size was 1.23M, until
   `This model's maximum context length is 1048576 tokens` appeared.

### 🔧 Fix 1: the estimate becomes max(calibrated, char-based)

New char-based estimators that depend on no ratio at all:

```java
estimateMessagesChars(messages)   // content + reasoning_content + tool_calls + tool_call_id + structure
estimateToolsChars(tools)         // tools definition chars
estimateTotalByChars(...)         // (sum above) × 0.425
```

All five guard sites now use `max(applyRatio(raw), estimateTotalByChars(...))`:
the pre-flight check, `enforceContextGuard`, the post-compaction re-estimate, the tool-loop guard
and the tool-loop post-compaction re-estimate; `CompactionService`'s async pre-compaction is
aligned to the same basis.

Why this does not make normal conversations compact more often:

- Chinese-heavy sessions: CL100K over-estimates by ~3.4×, so `max` keeps the old value — no change;
- Code-heavy sessions: the two estimates differ by only 0.1% (1,228,000 vs 1,229,069);
- The char-based path only takes over when calibration is broken — exactly the bug being fixed.

### 🔧 Fix 2: calibration deadlock removed (three stacked defects)

| Defect | Before | After |
|---|---|---|
| Abnormal observations dropped | `observed ∉ [0.10, 2.00]` was discarded | a single one is still dropped; **2 consecutive same-direction** → rebuild as `oldRatio × observed` (= actual/raw) |
| Bounds too narrow | `[0.10, 2.00]` | `[0.03, 3.00]` (real values reach 0.073 and above 2.0) |
| Cross-provider contamination | every provider's observation was also written to the global key | **no longer synced**, each provider independent |

Observed deadlock: the ratio was pinned at the `0.10` floor → the estimate stayed at 9.4% of
reality → every observed ratio was 10.6 → discarded as "abnormal" → never corrected. After the
rebuild, `0.10 × 10.6 = 1.06` (the correct value).

Extra guard: a single rebuild may shift the ratio by at most ±20×, so a corrupted usage frame
cannot push it to the ceiling and cause the opposite failure (over-estimate → repeated
compaction → prefix cache repeatedly invalidated).

### 🔧 Fix 3: frontend shows the real context, per context mode

**Backend**: `GET /conversation/{id}/messages/page` accepts an optional `contextMode` and returns
`contextTokens` (computed for that mode) + `lastPromptTokens` (last real value) + `contextMode`;
a new lightweight endpoint `GET /conversation/{id}/context-stats` serves mode switching
(compute only, no messages).

**Per-mode rules** (aligned with the real rebuild):

| Content | full | balanced | compact |
|---|---|---|---|
| SYSTEM / USER / ASSISTANT content | ✅ | ✅ | ✅ |
| ASSISTANT `tool_calls` | ✅ | ✅ | ✅ |
| ASSISTANT reasoning | ✅ counted | ❌ empty placeholder | ❌ empty placeholder |
| TOOL results | ✅ full text | ✅ full text | history → 60-char summary, current round → full text |

Plus a 60,000-token tools floor (20–31 tool schemas; cannot be removed or trimmed).

Measured difference on the same conversation: **full ≈ 1.26M / balanced ≈ 920K / compact ≈ 360K**.

**Frontend**: `refreshContextTokens` prefers the backend value and falls back to the old
char-based estimate (backward compatible); a new `watch(chatContextMode)` refreshes instantly via
`/context-stats` — no message reload, no paging cursor reset.

### 🔧 Fix 4: three issues found during review

1. **Skip context recomputation when paging**: scrolling up does not change what will be sent,
   yet every page load re-read the whole conversation (1,635 messages / 2.8MB) — now computed
   only on the first page;
2. **Out-of-order response guard when switching modes**: rapid toggling fires concurrent requests
   and an older response may land last — the result is discarded unless the mode and conversation
   still match the current ones;
3. **Calibration rebuild factor guard**: the ±20× limit described in Fix 2.

### 🔢 Version bump

- `pom.xml` (project version)
- `frontend/package.json` / `frontend/package-lock.json`
- `frontend-v3/package.json` / `frontend-v3/package-lock.json`
- `electron/package.json` (including the `code-craft-3.4.7.jar` path in `extraResources`) / `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- `README` / `README_EN` badges, 8 docs headers (version + updated date),
  4 packaging command examples (DEV_QUICKREF / RELEASE_CHECKLIST, both languages), FAQ sample

### ⬆️ Upgrade notes

- **Backend changed — restart required** (or reinstall a new build);
- **No database schema change**, no migration needed;
- Overwrite installation is fine; existing conversations and settings are preserved;
- After upgrading, open a long conversation: the "context" number changes from an understated
  value to the real one (e.g. 56K → 1.23M); switching to "compact" lowers it immediately.

---

## [3.4.6] - 2026-11-25

> **Root-cause fix for the occasional 10-second first-token stall**: the real cause was neither
> caching, nor context size, nor server-side queueing — it was **dropped TCP SYN packets plus the
> kernel's SYN retransmission** (Windows backs off 1s→2s→4s→8s, so losing a few packets costs
> 1–11 seconds), and the connection **eventually succeeds without throwing**, which is why the logs
> contain no retry records at all. This release adds "healthy IP preference": probe and exclude bad
> IPs ahead of time so Netty only uses ones that connect in milliseconds.
> Backend restart required; **no database schema change**.

### 🔍 The problem: why 10 seconds, and why no error in the logs

**Measurement method**: 20 **brand-new** TCP connections to `api.deepseek.com:443`,
plus 20 pings to the same host.

```
TCP connect time (ms):
  48,48,49,49,49,49,49,49,50,50,50,50,50,50,50,51,56   ← 17 normal (~50ms)
  1057                                                 ← 1 stuck for 1 second
  11073                                                ← 1 stuck for 11 seconds

ping same host ×20: 0% loss, 7–9ms
Windows TCP params: Initial RTO = 1000ms, Max SYN Retransmissions = 4
```

**Findings**:
- **ICMP never drops, but TCP SYN does** (different queues/priorities on the two paths)
- Lost SYNs are retransmitted by the **kernel**, backing off `1s → 2s → 4s → 8s` (cumulative 1/3/7/15s)
- The connection **eventually succeeds**, so no `ConnectTimeoutException` is raised →
  no application-level retry, no error log
- The user only sees "first token takes 10 seconds" (this release's instrumentation measured
  `TTFB=10550ms`, of which **local preparation was only 9ms** and **network+server was 10541ms**)

**Why it happens "occasionally" rather than always**:

```
DNS returns several CDN IPs for one host and rotates their order (two consecutive lookups
returned them reversed):
  103.220.64.100, 171.214.25.232
  171.214.25.232, 103.220.64.100

Netty's DefaultNameResolver → InetAddress.getByName() → takes only the FIRST IP, no Happy Eyeballs
```

So whenever DNS happens to put the bad IP first, the full retransmission window is paid;
when a good IP is first, the connect costs 50ms.

**Already ruled out by measurement** (so future investigations don't repeat them):
DNS (9–563ms), port exhaustion (16384 ephemeral ports), TIME_WAIT pile-up (only 9 in total),
IPv6 (no AAAA record), hosts file / system proxy (direct), rate limiting (`maxWaitMs=5s` and it
throws), request body size (673K chars still 308ms), cache hit rate (the slow ones showed 99.0–99.2%).

### 🔧 Fix: healthy IP preference (no timeout shortening, no hardcoded IPs)

1. **New `LlmEndpointHealthRegistry`**: keeps "all IPs / healthy IPs" per host,
   healthy ones sorted by **probe latency ascending** (fastest first);
2. **New `LlmEndpointHealthChecker`**: `@Scheduled` probes **every** IP of every tracked host
   concurrently every 60 seconds (1.5s per-IP timeout, dedicated `llm-ip-probe-*` pool so Reactor
   threads are never blocked);
3. **New `HealthyAddressResolverGroup`**: custom Netty resolver whose `doResolve` prefers healthy IPs;
   **falls back to default resolution verbatim when no probe data exists** (identical to not having the feature);
4. **`LLMWebClientManager`**: registers `host:port` when creating a WebClient and installs
   `.resolver(new HealthyAddressResolverGroup(...))`;
5. **One-switch rollback**: `llm.resolver.prefer-healthy=false` (takes effect on restart, no code rollback).

### ⚠️ Two parameters deliberately left unchanged (also an important conclusion)

| Parameter | Kept at | Why |
|---|---|---|
| `maxIdleTime` | **20s** | Shortening it or widening the recycle window only changes *how often* you hit a bad IP, not *why* it's bad |
| `CONNECT_TIMEOUT_MILLIS` | **10000** | **Must not be reduced**: the worst case needs 15s (`1+2+4+8`); setting it to 3s **cuts off SYNs that are still being retransmitted**, turning "occasionally slow for 11s" into "usually cannot connect" |

> `CONNECT_TIMEOUT` was briefly set to 3000ms and then reverted — this is documented in code comments
> so nobody repeats it.

### 🔢 Version bumps

- `pom.xml` project version → 3.4.6 (artifact `code-craft-3.4.6.jar`)
- `frontend/package.json` + `frontend/package-lock.json`
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + `code-craft-3.4.6.jar` reference) + `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.6
- README / README_EN badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST build command examples,
  FAQ version sample

### ⬆️ Upgrade notes

- **No database schema change**; overwrite install is fine
- **Backend restart required** (the probe task runs its first round 8 seconds after startup, then every 60s)
- Verify by searching `[LLM-IP]` in the logs:
  - `host=api.deepseek.com 探测完成：健康 2/2，首选=xxx` → both IPs healthy
  - `健康 1/2，首选=xxx` → **a bad IP was detected and excluded** (this is exactly the value of this release)
- If anything looks wrong, set `llm.resolver.prefer-healthy=false` and restart to fall back to default resolution

---

## [3.4.5] - 2026-11-24

> ⚠️ **v3.4.4 was never released**: the first tag failed CI because the jackspeak dependency in electron/package-lock.json was accidentally rewritten (PowerShell regex overload ambiguity). This release contains the identical functional changes plus the lock fix.

> **Cross-turn first-token cache-break fix**: a user's "mid-task supplement" message was injected into
> memory only and never persisted, so the next turn's rebuild dropped it — every message after it
> shifted one position earlier, and everything from that index on was re-prefilled as a cache miss.
> Measured first-token latency was 10.3–10.7s, while in-turn follow-up requests stayed at 226–412ms.
> This release persists the message and stops both frontends from rendering a bubble, plus adds
> segmented TTFB instrumentation. Backend restart required; **no database schema change**
> (reuses the existing `message_type` column).

### 🔍 Problem: one unpersisted user message breaks the cross-turn prefix

The old `/deepseek/supplement` path:

- `SupplementStore` enqueues → the tool loop polls it on the next iteration;
- it is turned into a `role=user` message "【用户中途补充需求】…" and added **into memory only**;
- within the turn its position is stable, so caching works (`iteration≥1` hits 93–98.6%);
- but on the next turn `buildMessagesFromHistory` rebuilds from the DB, **that message no longer
  exists**, and every message after it shifts one position earlier → everything from that index on
  mismatches and is re-prefilled.

**Measured evidence** (conversation 321, reproduced twice in the same conversation):

| Break point | Hit rate | TTFB |
|---|---|---|
| `index=11` `role: user → assistant` | 74.3% (hit 38272 / miss 13194) | **10321ms** |
| `index=77` `role: user → assistant` | — | **10676ms** |
| in-turn `iteration≥1` | 93–98.6% | 226–412ms |

The `index` moved from 11 to 77 because a full 35-iteration tool loop ran in between — the break
always follows that supplement message.

### 🔧 Fix

1. New `MessagePersister.TYPE_SUPPLEMENT_INJECT` (`supplement_inject`) +
   `saveSupplementUserMessage(conversationId, content, turnId)`: **persist first, then inject**;
2. Persistence failure does not block the main path (the supplement still applies this turn);
   a WARN is logged for follow-up;
3. `ConversationMessageMapper.selectNthUserMessageIdFromTail` now excludes `supplement_inject` too —
   otherwise the supplement would count as a "turn boundary" and empty rounds would appear when
   paging up;
4. **No bubble in the frontends** (same mechanism as `desktop_inject`): `processMessageGroups` in
   both `frontend/src/api/conversation.ts` and `frontend-v3/src/api/conversation.ts` returns early
   in the `role === 'user'` branch. Persistence exists only to keep the rebuild position stable,
   not to display the text as user speech.

### 📊 Segmented TTFB instrumentation

The `[Perf]` log now reports segments instead of one total:

```
[Perf] conversationId=321, iteration=0, first byte received, TTFB=10352ms
  | local=45ms[dynamicBlock=2 sanitizeSerialize=18 fingerprint=12 reasoningPad=13]
  | network+server=10307ms  ⚠️ network segment abnormal(...)
```

Five probes: after dynamic-block reordering / after sanitize + serialization / after prefix
fingerprinting / after reasoning padding / `doOnSubscribe` (actual send start). A network segment
≥5000ms gets a ⚠️ marker, separating "stuck in connect" from "stuck on server" so the next
investigation doesn't have to infer from request intervals.

### ⚠️ One located but intentionally untouched issue

The 10.3s TTFB has a **second, independent cause** unrelated to caching: the connection pool
recycles connections after `maxIdleTime=20s` and reconnects under `CONNECT_TIMEOUT_MILLIS=10000`.
Already ruled out by measurement: DNS (9–563ms), TCP (10–90ms), IPv6 (no AAAA record), hosts file,
system proxy, rate limiting (5s and throws), request body size (673K chars still 308ms).
Tuning will follow once the segmented data confirms "connect vs server"; this release only observes.

### 🔢 Version bumps

- `pom.xml` project version → 3.4.5 (artifact `code-craft-3.4.5.jar`)
- `frontend/package.json` + `frontend/package-lock.json`
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + `code-craft-3.4.5.jar` reference) + `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.5
- README / README_EN badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST build command
  examples, FAQ version sample

### ⬆️ Upgrade notes

- **No database schema change** (reuses the `message_type` column added in 3.4.3)
- **Backend restart required**; frontends must be rebuilt (both were changed)
- Overwrite install is fine; after the fix, the turn following a supplement no longer re-prefills
  everything

---

## [3.4.3] - 2026-11-24

> **Lesson-hint repeat-injection fix**: the previous release moved the hint to the tail of the message
> list and fixed the prefix break — but the cache was write-only, so the same hint was re-attached to
> **every following request**, forcing the model to declare "this lesson is irrelevant to the current
> task, skipping" on each turn. This release switches to "consume once + TTL fallback" and softens the
> wording. Backend restart required; no database schema change.

### 🔍 Problem: one stale hint pollutes every later turn

After v3.4.2 introduced `sessionLessonHintCache` (conversationId → hint text):

- `injectLessonHint` only ever called `put` — **there was no `remove` anywhere**;
- `placeDynamicBlocksAtTail` called `get()` on every request and appended the text.

So once a tool failure matched lesson X, that hint stayed forever and was carried by
**every subsequent request**. Its wording — "judge whether it applies, then follow it" —
acted as a hard instruction: whenever the lesson had nothing to do with the current task,
the model emitted an explicit "that lesson is about X, irrelevant here, skipping" paragraph,
repeatedly, on every turn.

### 🔧 Fix

1. Added `sessionLessonHintAt` (conversationId → write timestamp) plus `LESSON_HINT_TTL_MS` (10 min);
2. Added `takeLessonHintOnce(conversationId)`: **take-and-remove**, stale entries dropped;
3. The request exit point now calls `takeLessonHintOnce`, so the hint rides only the turn that
   triggered it;
4. Softened the wording to "historical reference … ignore it silently when irrelevant, do not
   mention whether you used it", removing the forced self-report while keeping the
   `lesson action=feedback` nudge.

### 📊 Prefix cache untouched

Dynamic-block position is unchanged (still appended at the **very end** by
`placeDynamicBlocksAtTail`). This change only affects *whether* the block is carried and its wording;
message ordering is untouched, no new prefix break is introduced, and `ContextFingerprint` keeps
skipping these blocks via the `[动态运行时注入]` marker.

### 🔢 Version sync

- `pom.xml` project version → 3.4.3 (artifact `code-craft-3.4.3.jar`)
- `frontend/package.json` + `frontend/package-lock.json`
- `frontend-v3/package.json` + `frontend-v3/package-lock.json`
- `electron/package.json` (`version` + `code-craft-3.4.3.jar` reference) + `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.4.3
- README / README_EN version badges, 8 docs headers, DEV_QUICKREF / RELEASE_CHECKLIST build examples,
  FAQ version sample

### ⬆️ Upgrade notes

- Backend injection logic only — **no database schema change**, no API behaviour change
- **Backend restart required** (a running instance keeps the old cache and wording)
- In-place upgrade is fine; the stale hint disappears from the first turn after restart

---

## [3.4.2] - 2026-11-24

> **Lesson-hint injection fix**: the hint injected after a tool failure is no longer inserted into
> the middle of the message list — it is re-placed at the very end before each request.
> This is the 13th and last known prefix-break source.
> Backend restart required; no database schema change; no API behaviour change.
> ⚠️ The first turn after upgrading breaks once (the hint moved); stable afterwards.

### 🔍 Problem: one tool failure cost 100K+ chars of re-prefill

`injectLessonHint` searches the lesson library after a tool failure and injects a system hint.
Old code:

```java
int insertIdx = 0;
for (int i = 0; i < messages.size(); i++) {
    if (!"system".equals(messages.get(i).get("role"))) { insertIdx = i; break; }
    insertIdx = i + 1;
}
messages.add(insertIdx, hintMsg);   // after all system messages, before the first non-system
```

Three fatal points:

1. **It inserts instead of appending** — every later message (including the current 11772-char user
   message) is pushed back by one slot;
2. **It is not persisted** — on the next turn's rebuild the hint disappears and the slot collapses;
3. So the "inserted turn" and the "next turn" are completely misaligned at that point.

Measured (conversation 550, v3.4.1):

```
12:57:17.856  lesson hint injected: tool=file_explorer, lessonId=1731, type=SOLUTION
12:57:18.256  [cache warning] system prompt prefix changed: 5bdca545 -> 1500fafb
12:57:18.258  [cache warning] message prefix broken at index=2  role: user -> system,
              length 11772 -> 362 (delta -11410)
```

A single failed file read forced everything after index=2 to be re-prefilled.

### 🔧 Fix: fold it into the "dynamic block" mechanism

- New session-level `sessionLessonHintCache` (conversationId → hint text); injection now **only writes
  the cache** instead of choosing a position itself;
- `placeDynamicBlocksAtTail` gains a third dynamic block: exec mode → knowledge snippet → lesson hint,
  **fixed order, always the very last message**;
- The `[动态运行时注入]` marker is reused, so `ContextFingerprint` skips it automatically (no false alarms);
- Across turns the same text is read back from the cache, position constant → the prefix is never cut.

### 📊 All non-persisted runtime injections now follow two rules

| Type | Position | Members |
|---|---|---|
| Static | appended to the first system message / `add(0)` | compact note, skill catalog, detour hint, language instruction |
| Dynamic | re-placed at the absolute tail before every request | exec mode, knowledge snippet, lesson hint |

### 🔇 Incidental fix

In v3.4.1 the javadoc of `ContextFingerprint.checkMessages` was pushed onto a new constant, leaving
the method undocumented. Restored here (comment-only change, no behaviour difference).

### ⬆️ Upgrade notes

- Backend restart required; no database schema change; no API behaviour change.
- **⚠️ The first turn after upgrading breaks once**: the hint moves from the middle to the tail.
- Afterwards, a new hint in the same session only affects a few hundred chars at the tail.

## [3.4.1] - 2026-11-24

> **Injection pipeline fix**: the execution-mode instruction, the compact-mode explanation and the
> project-knowledge snippet are now actually delivered to the LLM (previously they were only
> appended to a message list that was never sent). Injections are also split into "static" and
> "dynamic" with different placements: static ones are appended to the first system message,
> dynamic ones are moved to the very end of the list before each request.
> Backend restart required; no database schema change; no API behaviour change; overwrite
> installation is fine.
> ⚠️ The first turn after upgrading breaks once (the system header gains mode and knowledge
> sections); stable afterwards.

### 🔍 Problem: three injections never reached the LLM

During `handleChat`, three blocks were appended to `historyMessages`: the execution-mode
instruction, the compact-mode explanation, and the project-knowledge snippet (`injectBootstrap`).

That list **never enters `apiRequest`** — the real request is issued by
`executeSemiStreamingToolCycle`, which rebuilds messages from the DB and injects its own blocks.
As a result:

- the model did not know whether it was in manual or auto mode;
- it did not know historical tool results had been summarised, nor that `query_tool_history` exists;
- it could not see the `.codecraft/INDEX.md` module index.

(`historyMessages` was only used for token estimation.)

### 🔧 Fix: inject on the real request path, split by static / dynamic

**Static blocks (absolutely fixed position, appended to the first system message, fixed order)**

1. compact-mode explanation (contains conversationId, constant within a session)
2. skill catalog (already made static in v3.3.10)
3. detour hints (session-level cache persisted to disk, hardened on 2026-11-17)
4. language instruction (constant, `add(0)` to the head)

**Dynamic blocks (re-placed at the very end of the list before every request)**

1. execution-mode instruction (manual/auto can switch)
2. project-knowledge snippet (`INDEX.md` is maintained asynchronously by `maintainAfterTask`)

How dynamic blocks are handled:

- new `placeDynamicBlocksAtTail()` runs at the request exit (every iteration): it **removes the old
  block by marker**, then **appends the new one at the end** in a fixed order;
- why not insert before the last user message: these blocks are not persisted, so after a cross-turn
  rebuild they are absent from history; anchoring them in the middle makes their position diverge
  completely between turns, pushing the break point into the middle of the previous turn
  (measured on 2026-11-17 with detour hints: the following 14 tool results ≈140K chars were wasted,
  TTFB 14–25 s);
- only the "absolute tail" keeps the position stable both across turns and inside a turn: when the
  content changes, only the "dynamic block + current user message" is re-prefilled;
- cost: a small extra prefill per request (≈100 chars for mode, 1–3K for the knowledge snippet),
  far cheaper than an occasional full break.

**Extra session-level snapshot for the knowledge snippet**: `resolveKbSectionSnapshot()` caches the
first snippet per conversation, because `INDEX.md` is updated asynchronously after each task — any
change would shift the system header. The snapshot keeps it byte-identical within a session; new
sessions pick up the latest version naturally.

### 🔇 Monitoring adjustment

`ContextFingerprint.checkMessages` now skips `[动态运行时注入]` blocks: they are fixed at the tail and
move every turn, so counting them would raise a warning on every request and drown the real break
points in noise.

### ⬆️ Upgrade notes

- Backend restart required (Java change).
- No database schema change; no migration.
- No API behaviour change; the frontend needs no update.
- **⚠️ The first turn after upgrading breaks once**: the system header gains mode and knowledge
  sections, shifting the whole prefix; stable afterwards.
- Knowledge-base refresh policy: within a session the first snapshot is reused; new sessions read
  the latest version.

## [3.3.10] - 2026-11-24

> **Static skill catalog release**: removes the changing statistics and the ordering key from the
> skill catalog, making this system-header text **byte-for-byte stable** so the system prefix no
> longer breaks after a `skill report`.
> Backend restart required; no database schema change; overwrite installation is fine.
> ⚠️ The first turn after upgrading still breaks once (the catalog format changed); afterwards it
> stays stable as long as skills are not added or removed.

### 🔍 Problem: the skill catalog was the only dynamic source in the system header

Each catalog line used to look like:

```
- 【skill name】(ID:15 | confidence 96% | used 22 times) triggers: ... | ...
```

and the list was **sorted by confidence descending**. This catalog is appended to the **end of the
first system message**, i.e. at the very front of the cached prefix:

- one `skill action=report` call changes confidence and usage count for the next turn;
- a confidence change can also **swap the order of two skills**, reordering the whole catalog text.

Old logs confirm it: on 2026-11-17, conversation 389 emitted the
`[缓存告警] 系统提示词前缀变更` warning 8 times in a row, all at `iteration=0` (first shot of a new turn).

### 🔧 Fix: render only stable fields + deterministic ordering

- Catalog lines no longer print "confidence xx%" or "used n times"; only name / ID / trigger words / description remain.
- Ordering changed from "confidence desc" to **id asc** — dropping the numbers alone is not enough:
  if ordering still depends on confidence, one report can swap two lines and change the whole text.
- Budget-truncation note changed from "listed top N by confidence" to "listed top N"; comments updated.
- **Unchanged**: elimination rule (confidence below 10% never enters the catalog), 3500-char budget,
  and the full `skill action=list` capability.

### 📉 Cost and benefit

- Cost: the model no longer sees "used 22 times, confidence 96%". The marginal value of those
  statistics for skill selection is far smaller than the cache cost (one full break = 100K+ tokens
  billed as cache miss).
- Benefit: with an unchanged skill set, the system header is byte-identical, so the first shot of
  every turn keeps hitting the cache.

### ⬆️ Upgrade notes

- Backend restart required (Java change; no config-format change).
- No database schema change; no data migration.
- No API behaviour change; the skill management page still shows confidence (it reads the DB value).
- **⚠️ The first turn after upgrading breaks once**: the catalog format changes, shifting the whole
  system header; stable afterwards.
- Monitoring kept: `[缓存告警] 系统提示词前缀变更` still guards against any future dynamic source in the header.

## [3.3.9] - 2026-11-24

> **Cross-turn first-shot cache break fix**: eliminates the prefix invalidation caused by the
> same TOOL message having two different shapes (in-memory vs rebuilt-from-DB).
> Measured evidence (conversation 550, installed v3.3.8): the first request of a new turn was
> 585017 chars, and the per-message fingerprint reported
> `index=190 role: tool → tool, length 210 → 336 (delta 126)` — exactly the
> `formatToolResult` wrapper length "113 + tool-name length" (`file_explorer` = 13 → 126).
> After the fix, rebuilt history sends the same raw tool result that was sent during the turn,
> so the prefix no longer flips because of a display wrapper.
> ⚠️ **Every existing conversation will break its prefix once more after upgrading** (the sent
> bytes change) — a one-off cost. Backend restart required; no database schema change;
> overwrite installation is fine.

### 🔍 Root cause: one TOOL message, two shapes

- **What the model receives during the turn**: `ToolExecutor#buildToolMessages` writes
  `content`, which is the **raw tool result** trimmed by `ToolResultBudget` — no wrapper.
- **What gets persisted**: `DeepSeekServiceImpl#appendToolResultMessages` calls
  `saveToolMessage(formatToolResult(toolContent, toolName))`, and
  `MessagePersister#saveToolMessage` stores it in the **reasoning column** (content is always
  null). `formatToolResult` prepends `\n\n` + 48 × `-` + `工具调用:` + 48 × `-` + `\n` +
  `> **tool-name**\n` and appends two newlines.
- **What rebuilding reads**: the TOOL branch in `ContextBuilder` uses
  `msg.getReasoning() != null ? ...` — i.e. the **wrapped** text.
- **Consequence**: inside one turn (iteration ≥ 1) messages only ever grow in memory and never
  pass through the DB, hence a 95%+ hit rate; across turns, rebuilding makes the bytes differ
  from the first TOOL message added by the previous turn onward, and everything after that point
  is re-prefilled as cache miss.

### 🔧 Fix: strip the display wrapper while rebuilding (zero DB / frontend changes)

- New constant `TOOL_RESULT_WRAPPER_PREFIX`, byte-for-byte identical to the fixed header of
  `ToolLoopManager#formatToolResult`.
- The TOOL branch now calls `stripToolResultWrapper(content)`: skip the fixed header and the
  whole `> **tool-name**` line, then remove exactly two trailing newlines.
- **Reversibility**: the wrapper is pure concatenation of "fixed header + raw content + two
  newlines", so stripping restores the original bytes exactly (an empty result becomes `""`).
  Messages that do not start with the wrapper header (legacy data, other write paths) are
  returned untouched — no collateral damage.
- **Trade-off**: the alternative "persist the raw content instead" was rejected — it requires
  schema changes, historical data migration and frontend adjustments, far riskier than
  stripping a string on the rebuild side. The wrapped text stays in the DB, so the frontend
  tool cards keep their dashed frame and tool name.

### 📊 Measured data (conversation 550)

- Cross-turn first-shot request body: 494041 → 585017 chars (previous turn added ~90K chars)
- Break point: `index=190` (0-based), i.e. the first TOOL message added by the previous turn
  (DB `id=91423`, `created_at=11:36:02`)
- That message: in-memory length 210 (raw content 162 chars) → rebuilt length 336 (reasoning
  288 chars), delta **126** = `2 + 101 + 1 + (4 + 13 + 3) + 2`
- The 190 messages before it were byte-identical (all rebuilt from earlier turns' DB rows)

### 🔢 Version sync

- `pom.xml` project version → 3.3.9
- `frontend/package.json` + `frontend-v3/package.json` + both `package-lock.json` files
- `electron/package.json` (`version` + `code-craft-3.3.9.jar`) + `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.3.9
- README / README_EN badges, 8 docs headers (version → 3.3.9, date stays 2026-11-24)
- DEV_QUICKREF / RELEASE_CHECKLIST build command samples, FAQ version sample

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes; no config-format change).
- **No database schema change**: no new tables, no new columns, no persisted field changes;
  no data migration needed.
- **No API behaviour change**: response bodies are untouched; the frontend needs no update.
- **Overwrite installation is fine**.
- **⚠️ The first request after the first restart is still a cache miss once**: the payload of
  historical TOOL messages changes from "wrapped" to "raw", shifting the whole prefix; steady
  hits resume from the second turn.
- **Monitoring kept**: the `[缓存告警] 消息前缀断裂` warning stays, to catch any future source of
  prefix flips.

## [3.3.8] - 2026-11-24

> **Observability release for prompt-cache prefix breaks**: this version **changes no request
> content** — it only adds monitoring.
> Symptom being chased: inside one tool loop, `iteration>=1` requests keep a cache hit rate of
> 95%+, yet the **first request of every new turn** drops to 16.5% (measured 186379 prompt_tokens
> with only 30720 cached; 155659 tokens re-prefilled from scratch, 18 seconds to first token).
> The header (system prompt / tool definitions) was verified unchanged, and the existing
> monitoring was blind to "a historical message was rewritten while rebuilding" —
> this release adds per-message prefix fingerprints so the log names the exact index, role and
> length delta.
> **Backend restart required**; no database schema change; overwrite installation is fine.

### 🔍 Added: per-message prefix fingerprint (locates the rewritten message)

- **Two blind spots of the old monitor**: `extractSystemPromptForFingerprint` returned on the
  **first** system message; `tools` had its own fingerprint; **history messages took part in no
  fingerprint at all**. The result: system unchanged, tools unchanged, not a single warning in
  the log, while the cache broke somewhere in the middle of the history.
- **How it works**: before every request each message is reduced to `(role, length, hash)` over
  `role + content + tool_call_id + tool_calls + reasoning_content` and stored in a
  per-conversation list. The next request compares message by message: a fully matching prefix
  is treated as normal growth (no log), and the first mismatch raises a WARN with
  `index / role / length delta / hash`.
- **Why compare against "the previous request" instead of turn boundaries**: every tool-loop
  iteration passes through the same point, so two adjacent requests are naturally
  "prefix + append". As soon as a turn rebuild rewrites history, the very first difference is
  exactly the rewritten message — no turn-boundary bookkeeping needed, and in-turn breaks are
  not missed either.
- **What the warning looks like** (the length delta is the tell):
  `[缓存告警] 消息前缀断裂 —— 会话=549 轮次=0 首条不一致 index=112（从 0 计）
  role: tool → tool，长度: 16126 → 16251（差 +125）`.
- **Cost and bounds**: read-only observation, every exception swallowed so the main path is
  never affected; at most 4000 messages per conversation and 800 conversations, cleared
  wholesale on overflow. One comparison over 300 messages costs about 1~2ms — negligible per
  request.

### 🔧 Fix: system fingerprint covered only the first message → now the whole leading system block

- **Old behaviour**: the extractor returned on the first `role=system` message.
  Tracing the injection sites showed that the skill catalog, execution-mode instruction and
  compact instruction are all **appended to the first system message** (the loop breaks on the
  first system message), while the project knowledge summary and the language directive are
  **appended to the end of the message list**.
- **New behaviour**: concatenate every leading system message (stop at the first non-system) as
  the fingerprint input. This covers the real header without generating a false warning on every
  tail injection.
- **Trade-off**: "include every system message" was rejected — it would warn on the tail
  injection of every single turn and drown the changes that actually matter.

### 📌 Note: no behavioural change in this release

- Everything added here is observability: message content, injection order and request bytes are
  untouched.
- Two non-causes were ruled out during the investigation and are recorded here to avoid repeat
  work: ① working-directory injection (the knowledge summary is appended at the tail, so it can
  only miss a small trailing segment, milliseconds); ② context compaction (conversation 549 has
  **zero** rows in `conversation_compaction`, so the request guard never compacted and no
  summary drifted).

### 🔢 Version sync

- `pom.xml` project version → 3.3.8
- `frontend/package.json` + `frontend-v3/package.json` + both `package-lock.json` files
- `electron/package.json` (`version` + `code-craft-3.3.8.jar`) + `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.3.8
- README / README_EN badges, 8 docs headers (version + updated date 2026-11-24)
- DEV_QUICKREF / RELEASE_CHECKLIST build command samples, FAQ version sample

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes; no config-format change).
- **No database schema change**: no new tables, no new columns, no persisted field changes.
- **No API behaviour change**: request and response bytes are unchanged; the frontend needs no
  update.
- **Overwrite installation is fine**.
- **Log change**: a new `[缓存告警] 消息前缀断裂` WARN appears on a cross-turn request whose
  history was rewritten; healthy conversations only log at DEBUG when the message count shrinks.

## [3.3.7] - 2026-11-23

> **Context compaction guard consolidation**: fixes two problems — "compaction never
> finishes yet is retried on every request", and "the compactor thinks it is fine while the
> real request is already over the limit".
> Three root causes: ① `loadState` concatenated every legacy interval-style record
> (one measured session had **236 active rows totalling 867K characters**), and that whole
> text was injected into the next compaction prompt, so prefill could never finish within
> 45 seconds → failure writes nothing → watermark never advances → the next request retries,
> forever; ② compaction decisions lived in three places with three different accounting
> rules (whether tools / dynamic injections were counted differed per site); ③ context
> rebuilding **read the entire conversation from the database** on every request
> (31,426 rows / 44.1M characters measured) — compaction reduced what was sent to the model
> but not what was read from the DB.
> **Backend restart required**; no database schema change; overwrite installation is fine.

### 🔧 Fix: endless "compaction never finishes but is retried every request"

- **Root cause**: for backward compatibility with the legacy interval-style records,
  `CompactionService.loadState` concatenated all `superseded=0` summaries with **no size
  cap**. One measured session produced an **867K-character** summary, and every compaction
  attempt injected it in full (plus a 150K-character batch), which always exceeded the
  45-second timeout. A failed attempt writes nothing and does not advance the watermark,
  so the next request triggers again — burning tens of seconds each time. The giant summary
  also pushed the context near the threshold by itself.
- **Oversized-summary merging**: `doCompact` now pre-checks the summary size. Above 30K
  characters it first merges the old summary itself in 150K-character batches, then compacts
  history; the merged result is persisted together with this run and legacy rows are
  superseded.
- **Hard summary cap**: every batch output goes through `enforceSummaryLimit` (30K chars,
  truncated keeping the newer facts and aligning to a newline). This is mandatory: merging
  does **not** advance the watermark, so without a hard cap the cooldown (based on
  "characters added after the watermark") never applies and the system degrades into
  "merge once per request".
- **Failure circuit breaker**: after 3 consecutive failures a conversation enters a 10-minute
  breaker (treated as "recently compacted") instead of waiting for another LLM timeout on
  every request.
- **Per-conversation mutex**: synchronous compaction and async pre-compaction share a
  conversation-level lock, so two requests cannot start from the same watermark, call the
  LLM twice and supersede each other.

### 🔧 Fix: three inconsistent accounting rules for compaction

- **The three old rules**: async pre-compaction (no tools, no dynamic injections),
  `ContextBuilder` build phase (no tools, no injections, and evaluated before injection),
  and the tool-loop guard (tools + injections included). Tool schemas alone are ~60K tokens
  in this project, and skill catalog / knowledge base / attachment injections add tens of
  thousands more characters, so the first two sites systematically under-counted — leading
  to "compactor says fine, guard says over limit", and in the opposite direction "just
  compacted yet judged over limit again", rewriting the prefix repeatedly.
- **Unified request-time guard**: evaluated at the end of `prepareConversationContext`,
  after every injection and after `tools` is built, using
  `estimateTotalRaw(messages, tools)` with the provider calibration ratio.
  `ContextBuilder` no longer compacts on its own (it only keeps the trim fallback when
  compaction is disabled).
- **Async pre-compaction now matches**: it receives `toolsRawTokens` and the **session's
  effective contextMode**. Previously it used the global `isStripHistoryReasoning()`, while
  the real request follows "request param > sys_config > global" — any mismatch over- or
  under-counted the entire historical reasoning.
- **compact mode specifics**: the estimate only counts tool results **before the last user
  message** as summaries (same boundary as `ContextBuilder#compactHistoryMessages`), while
  current-turn tool results stay at full length.

### ✨ New: visible compaction progress + SSE heartbeat

- **Event first, then compact**: the prepare phase now only decides whether compaction is
  needed; the actual work moved to the head of the Flux — it emits
  "🧹 上下文接近上限，正在整理历史上下文…" first, then compacts on `boundedElastic`.
  Previously compaction blocked before the SSE stream existed, so users stared at a silent
  "connecting" state for tens of seconds.
- **15-second heartbeat**: long compactions emit "⏳ 仍在整理上下文…（已用 N 秒）" to survive
  reverse-proxy 60-second idle timeouts; the heartbeat stops immediately when compaction
  finishes (complete / error / cancel), leaving no dangling timer.
- **Re-sanitize after compaction**: compaction can break `assistant(tool_calls)` / `tool`
  pairing, so the message list goes through `ToolCallSequenceSanitizer` again (idempotent)
  before sending.

### ⚡ Performance: incremental context rebuild by watermark

- **Root cause**: `buildMessagesFromHistory` called `selectByConversationId` and loaded the
  entire conversation on every request (31,426 rows / 44.1M characters measured), then
  discarded everything at or below the watermark in memory — compaction reduced what was
  sent to the model but not the DB read volume.
- **New `selectForContext`**: filters in SQL with `role='SYSTEM' OR id > watermark`
  (SYSTEM never participates in compaction) and hits `idx_conversation_id` plus the primary
  key. Both `ContextBuilder` and `asyncPrecompress` use it; the summary is re-inserted
  before the first non-SYSTEM message, producing exactly the same sequence as the full path:
  `system + summary + messages after watermark`.
- **No duplicate tokenization**: with compaction enabled only the request-time guard
  tokenizes (previously the same request was tokenized twice; a CL100K pass over hundreds of
  thousands of tokens costs hundreds of milliseconds).

### 🔧 Fix: minimum-gain gate (no more "compact 2 messages, rewrite the prefix")

- **Symptom**: the compaction upper bound is "the second-to-last user message", which moves
  forward with every new question. Without a gain check, each new turn compacts the tiny
  window that just became compressible — one measured record (`start=81030, end=81031`)
  covered **2 messages** but produced a 1308-character summary. Rewriting the prefix costs
  far more than the saved tokens and looks like "context gets scrambled / repeated amnesia".
- **Dynamic threshold**: `max(30K chars, effective limit × 5% ÷ 0.425)` — about 118K chars on
  a 1M window, dropping to 30K on 128K relay providers so small windows do not inherit the
  large-window absolute threshold and stall forever.

### 🔢 Version bump

- `pom.xml` project version → 3.3.7
- `frontend/package.json` + `frontend-v3/package.json` + both `package-lock.json`
- `electron/package.json` (`version` + `code-craft-3.3.7.jar`) + `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.3.7
- README / README_EN badges, 8 docs headers (version + updated date 2026-11-23)
- DEV_QUICKREF / RELEASE_CHECKLIST packaging examples, FAQ version sample

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes; no config format change).
- **No database schema change**: `conversation_compaction` columns are unchanged; legacy
  multiple active rows are merged in batches on the first compaction (that run may take
  tens of seconds longer — a one-time self-healing cost).
- **Overwrite installation**: the Electron installer can be installed over the old version.
- **API behaviour change**: compaction moved from "before the SSE stream" to "before the
  first token", so the frontend receives one `reasoning` event (progress notice) plus
  periodic heartbeat events; message and tool event ordering is unaffected.

---

## [3.3.6] - 2026-11-19

> **Context compaction rewrite (Approach B)**: fixes two symptoms — the model repeating
> "好。执行。" (fine, execute) in long contexts, and the model forgetting the current task
> after a compaction and continuing old work.
> The root cause was that **compaction never succeeded**: the old implementation sent the
> entire compressible range in a single LLM request. At 600K context tokens the pending
> history is already several hundred thousand tokens, prefill alone takes tens of seconds,
> and the 20-second timeout always fired — in a measured session on 11-19, **122 requests
> produced zero successful compactions**, context grew from 540K to 920K tokens, and the
> model started token-level repetition (77 occurrences of "好。" inside a single 1288-char
> reasoning block).
> **Backend restart required**; no database schema change; compaction records stay
> backward compatible (multiple legacy active rows are merged on read).

### 🔧 Fix: compaction could never finish, causing model degeneration

- **Root cause**: `CompactionService.compact` concatenated the whole
  "watermark → protection band" range into one compaction prompt. In the measured session
  that range was 1.74M characters — the compaction request alone was 400K~500K tokens,
  which cannot be prefilled within the 20-second timeout. Every attempt threw, was caught,
  returned -1, wrote no record, and was retried next round — **an endless failure loop**,
  so the context could only grow.
- **Batched compaction (Approach B)**: the range is split into batches of 150K characters
  (also bounded by `batch-size` rounds), and each batch produces a **cumulative** summary
  (the previous summary is fed into the next batch).
  Critical invariant: **nothing is written until every batch succeeds** — from the model's
  point of view the prefix changes once, so there is exactly one cache miss instead of one
  per batch. Any failed batch aborts the whole attempt with zero database side effects.
- **Cumulative summaries no longer lose history**: the old `toCompress` excluded previous
  summaries (negative ids), yet the old records were then marked `superseded` — so a 40-day
  history folded into a 2500-char summary silently dropped everything the earlier summaries
  carried (one measured record claimed 17,055 messages while only ~25 were actually read).
  New implementation feeds the previous summary back in; summaries only grow.
- **All boundaries are message ids**: the old code computed `compressStart/compressEnd` as
  indexes into the API message list, then walked the DB message list with those indexes.
  The two lists can never be the same length (TOOL messages get skipped, the sanitizer drops
  messages), so ranges were always misaligned — and it failed **silently**. The new code
  locates ranges purely by `id > watermark` and `id < Nth-user-from-tail`.
- **Off-by-one fixed**: `selectNthUserMessageIdFromTail` uses `OFFSET 0` for the newest user
  message, while the range uses `id <` (exclusive), so passing `protectRounds` protected one
  extra round. Now `protectRounds-1`.
- **System prompt never compressed**: SYSTEM messages are excluded from compaction and kept
  as-is on rebuild — identity, tool rules and working directory can never enter a summary.

### 🔧 Fix: compaction summary was executed as if it were the current instruction

- **Summary role changed from `system` to `user`**: the old code injected the summary as a
  SYSTEM message and `hoistSystemMessages` moved it right below the system prompt — the model
  treated it as a system-level requirement, which is exactly "forgets the current question,
  keeps doing old work".
- **Downgrade disclaimer added**: the summary body is prefixed with
  "historical conversation summary · background reference only / unrelated to the current
  round / plans and todos inside are past tense and must not be executed / if it conflicts
  with the latest question, the latest question wins".
- **Compaction prompt no longer uses present tense**: the old prompt demanded
  "## In Progress" and "## TODO", effectively turning past state into current instructions.
  The new prompt allows objective factual records only (past tense, no imperatives, no plans
  or suggestions), keeping file paths / IPs / commands / config values / errors / conclusions.

### 🔧 Fix: compaction cooldown could push the context into a 400

- **Cooldown switched from rounds to characters**: one tool loop round may contain a few
  messages or hundreds. Round-based cooldown lets large rounds blow past the window limit
  during the cooldown window. Now the next compaction is allowed once
  "400K characters (~170K tokens) have accumulated after the watermark".
- **Cooldown only applies to async pre-compaction**: the synchronous / emergency path
  (context already past the compact threshold) must ignore the cooldown — otherwise, right
  after a compaction, a context that grows to 85% would be skipped and then hit 100% and fail.
- **`batch-size` is finally used**: the setting was defined but never referenced anywhere in
  the project; it now bounds how many rounds one batch may merge.

### 🔢 Version sync

- `pom.xml` project version → 3.3.6
- `frontend/package.json` + `frontend-v3/package.json` + both `package-lock.json`
- `electron/package.json` (`version` + `code-craft-3.3.6.jar`) + `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION` → 3.3.6
- README / README_EN badges, 8 docs headers (version + updated date 2026-11-19)
- DEV_QUICKREF / RELEASE_CHECKLIST packaging examples, FAQ version sample

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes + `application.yml` adjustments).
- **No database schema change**: `conversation_compaction` keeps its columns; legacy
  multiple active rows are merged into one summary on read (no content lost), and each new
  compaction inserts one row and supersedes the rest.
- **Overwrite install is fine**: the Electron installer can simply be installed over the
  previous version.
- **Note on historical conversations**: summaries damaged by the old logic (huge covered
  range, tiny content) are not repaired automatically — the new logic only guarantees that
  future compactions stop losing content.

---

## [3.3.5] - 2026-11-18

> **Billing accuracy release (DeepSeek official peak/off-peak pricing)**: fixes
> "the cost dashboard estimate is much lower than the actual bill". Two root causes:
> ① the price table was stale (`deepseek-flash` output price was only 50% of the official
> off-peak price; `deepseek-v4-pro` was far below official for all three items);
> ② the project had **no concept of peak/off-peak** — DeepSeek charges two prices
> (peak: weekdays 09:00–12:00 & 14:00–18:00 Beijing time; off-peak: everything else
> including weekends/holidays; off-peak = 50% of peak).
> **Backend restart required**; 3 new DB columns (auto-migrated at startup);
> **DeepSeek official only** — all other providers (incl. Volcengine Ark) behave exactly as before.

### ✨ New: DeepSeek official peak/off-peak pricing

- **Price table corrected to official values** (`application.yml` → `llm.pricing.models`, fetched 2026-11-18):

  | Model | Item | Old | Off-peak (new) | Peak (new) |
  |---|---|---|---|---|
  | deepseek-flash | hit / miss / output | 0.02 / 1.0 / **2.0** | 0.02 / 1.0 / **4.0** | 0.04 / 2.0 / 8.0 |
  | deepseek-v4-pro | hit / miss / output | **0.025 / 3.0 / 6.0** | **0.15 / 4.5 / 13.5** | 0.30 / 9.0 / 27.0 |
  | deepseek-v4-flash (legacy name) | hit / miss / output | — | 0.02 / 1.0 / 4.0 | 0.04 / 2.0 / 8.0 |

- **Period resolution** (`PeakPeriodPolicy`): Beijing time (`Asia/Shanghai`, explicit zone,
  never the JVM default), weekday windows 09:00–12:00 / 14:00–18:00 (half-open),
  weekends and public holidays are off-peak all day.
- **Automatic holiday calendar** (`HolidayCalendar`): 3 layers — built-in
  `resources/holidays/cn-holidays.json` (2026 official schedule, offline fallback), local cache
  `data/holiday-cache/cn-<year>.json`, optional remote `holiday-cn` (startup warm-up + daily
  03:00 refresh; **the billing hot path never touches the network**). `extra-holidays` /
  `extra-workdays` can override. Make-up workdays are declared per provider profile
  (`honorMakeupWorkdays`), default **literal reading of the official page** (weekends always off-peak).
- **Billing snapshot persisted**: `llm_token_usage` gains `pricing_period` (peak / off-peak),
  `pricing_version`, `unit_price_snapshot`. **Historical rows are never recomputed**
  (rewriting history would falsify the then-current bill); `pricing_version` separates the batches.
- **Cost breakdown grouped by (model, period)**: `TokenUsageService.enrichSummary` now sums
  per-group token volumes priced with that group's period price, so peak and off-peak are
  never mixed under a single reference price.
- **Provider-profile driven (extensible, not scattered)**: peak rules live in
  `ProviderProfile.PeakPricingSpec`, registered alongside `pricingMode` / `usageProtocol`;
  the billing chain has a single entry
  `TokenUsageParser.resolveProviderContext(provider)` → `PeakPeriodPolicy.isPeak()` →
  `TokenPricingConfig.resolveFor(model, isPeak)`.
  **Future providers only need a few lines in `ProviderRegistry` plus `peak-*` prices — no billing code changes.**
- **New API** `GET /api/token-usage/pricing-context`: current period, next switch time,
  windows and per-model prices (in-memory read, no DB/network).
- **Frontend (classic + v3)**: the cost dashboard shows "Current: Peak · switches to off-peak at 18:00";
  time is rendered in the platform timezone (no local conversion).

### 🛡️ Compatibility & rollback

- **Other providers unaffected**: providers without a peak spec keep `enabled=false`;
  models without `peak-pricing` get the original `PriceItem` object → amounts **bit-identical**
  (Volcengine Ark QUOTA plans still never estimate money).
- **Existing tests unchanged**: `TokenUsageParser` keeps a 3-arg compatibility constructor
  (internally a "master switch off" policy).
- **Two rollback switches** (no code change):
  `llm.pricing.peak-period.enabled: false` (global off-peak) / per-model `peak-pricing: false`.
- **Dual migration safety**: both `schema.sql` and startup `DeepSeekServiceImpl` attempt
  `ADD COLUMN IF NOT EXISTS`.

### 🧪 Verification

- `PeakPricingTest`: **37 passed / 0 failed** (7 boundaries, weekends, holidays, make-up-day
  modes, UTC timezone conversion, master switch, dual prices/multiplier, cacheWrite not
  double-scaled, next switch, global config inheritance).
- `mvn -DskipTests compile`: 378 Java files + both frontends **BUILD SUCCESS**.

### ⚠️ Known limitations

- Historical rows are not recomputed (by design).
- Chat page (`ChatComposer` / `CodeAssistantView`) does not show the period badge yet.
- The missing `usage` frame on tool-call iterations (`takeWhile` early cancel) is an
  **independent issue**, untouched in this release.
- Built-in holiday table covers 2026 only; 2027 relies on the remote source or `extra-holidays`.

### 🔁 Version sync

- `pom.xml` project version → 3.3.5
- `frontend/package.json` + `package-lock.json`
- `frontend-v3/package.json` + `package-lock.json`
- `electron/package.json` (`version` + `code-craft-3.3.5.jar`) + `package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- `README.md` / `README_EN.md` badges

## [3.3.3] - 2026-11-17

> **Performance-regression release**: fixes the P0 regression where long-context conversations saw
> first-token latency degrade from 10 seconds to 30~60 seconds, plus three high-frequency faults:
> "edit-file tool occasionally hangs", "session never ends after content finishes", and
> "auxiliary calls charged to the wrong provider account".
> The core issue is a chain reaction that **broke the prompt prefix cache entirely**:
> token estimation inflated by 3.4x → every turn falsely judged as over-limit → unnecessary
> compaction/trimming → request prefix reassembled each turn → DeepSeek context cache 100% miss.
> This release **requires a backend restart** (frontend changes require reloading the page);
> no database schema changes, one auto-created cache file is added, in-place upgrade works.

### 🔥 Fixed: first-token latency degraded from 10s to 30~60s on long contexts (user-reported, P0)

- **Symptom**: once a conversation exceeded ~100K tokens, the first request of each turn
  (`iteration=0`) took 24~41 seconds to first byte, while in-turn tool iterations
  (`iteration>=1`) only took 1~3 seconds. Database measurement showed `cache_hit_tokens` for
  `iteration=0` in `llm_token_usage` dropping from 98.8% to **0**.
- **Root cause (four compounding links)**:
  1. **Token estimation inflated by 3.4x**: `TokenEstimator` used a fixed character coefficient for
     Chinese + code, measured at 438,225 estimated vs 130,290 actual (3.36x);
  2. **Inflated estimates → false over-limit → unnecessary compaction/trimming**:
     `ContextBuilder` compacted at the 85% threshold, and trimming only modified memory without
     writing back to the DB, guaranteeing prefix breakage on the next rebuild;
  3. **Detour-hint injection position drifted every turn**: injected into the "last user message"
     or as a new system message, invalidating every history message after the insertion point;
  4. **SYSTEM message ordering was scrambled**: system messages were scattered in the middle when
     rebuilding history, differing from the previous request's ordering.
- **Fix (four layers)**:
  1. `TokenEstimator` gained **per-provider online calibration**: deriving the ratio from the real
     `usage.prompt_tokens` (sliding average α=0.3, observation band [0.10, 2.00]), hooked into
     `persistTokenUsageSafely` — the only place the true value is available. Estimation scope is
     unified as "messages + tools" (the ~60K-token tool schema floor must be included);
     when the usage frame is lost, calibration falls back to "request body chars × 0.425";
  2. **Trimming removed in favor of pure compaction persisted to the DB**: compaction triggers at 85%,
     forced compaction at 95%, and the prefix is always rebuilt from `conversation_compaction`
     records, guaranteeing cross-turn consistency; the compaction range skips leading system
     messages and preserves real system messages inside the range;
  3. Detour hints are now **injected into the first system message** (text cached per conversation
     byte-for-byte, position fixed), and that text is **persisted across processes** to
     `<userData>/runtime/detour-hint-cache.json` (24h TTL), eliminating
     "restart → re-search → different text → full miss";
  4. `ContextBuilder` gained `hoistSystemMessages()`, moving all system messages to the front
     while preserving their relative order.
- **Verification (same conversation, measured)**:
  - Before: `iteration=0` fully missed (`input=154490 (hit 0 / miss 154490)`, cost ¥0.155), while
    `iteration>=1` hit 99.7% (¥0.007/call) — a **21x** difference;
  - After: `ContextFingerprint` reported zero warnings (system/tools fingerprints stable throughout),
    `iteration=0` TTFB dropped to **357~443ms**, context size grew monotonically without jumps;
  - Self-test `TokenEstimatorTest`: **25 passed / 0 failed**.

### 🔥 Fixed: edit-file tool occasionally hangs (user-reported)

- **Symptom**: `file_writer` calls hung for tens of seconds to minutes; 222ms when cache hit.
- **Root cause**: post-edit processing unconditionally ran `mvn spotless:apply` and
  `mvn javaformat:format`, but this project's `pom.xml` never declares either plugin — the commands
  were guaranteed to fail, yet Maven startup + pom parsing + plugin coordinate resolution
  (no local cache / flaky network) could take tens of seconds each; two of them stacked → hang.
  Same risk: `npx --yes prettier` auto-downloads when prettier is absent locally.
- **Fix**:
  - `Formatter.formatJavaFile` now reads `pom.xml` first and skips Maven entirely when the plugins
    are not declared;
  - `Formatter.formatWithPrettier`: `npx --yes` → `npx --no-install` (no network downloads);
  - `Diagnostic.execCommandWithOutput` now reads output on a dedicated daemon thread, leaving the
    main thread to `waitFor(timeoutMs)`, making the timeout actually effective.
- **Verification**: two consecutive `file_writer` calls returned instantly after jar replacement.

### 🔥 Fixed: session never ends after content finishes (user-reported)

- **Symptom**: content was fully streamed, yet the frontend still showed "generating" and required
  a manual stop.
- **Diagnosis**: backend logs showed `后台任务完成` and `流式响应完成` firing normally (35 seconds
  before the user manually stopped) → **backend was fine; the problem was the frontend read layer**.
- **Root cause**: frontend `await reader.read()` had no timeout protection; under HTTP/2 / Electron
  the server had closed the connection but `read()` stayed pending → the generator hung → `finally`
  never ran.
- **Fix**: both frontends (`frontend-v3` and `frontend`) add a **90-second idle timeout guard** in
  `sse-client.ts` (`Promise.race` + `reader.cancel()` + normal `yield complete`);
  user-initiated stops go through the `signal.aborted` branch and are unaffected.

### 🔥 Fixed: auxiliary calls charged to the wrong provider account (user-reported)

- **Symptom**: with an Agent bound to Volcengine Ark (`huoshan`), auxiliary calls
  (compaction / review / sub-agent / retrospective) were charged to the DeepSeek official account.
- **Root cause**: default provider selection relied on `sort_order`, and `deepseek` and `huoshan`
  share the same `sort_order`; auxiliary call paths did not force-pass the session's `providerCode`
  and silently fell back to the default provider when empty.
- **Fix**: 7 auxiliary call paths (compaction / review / sub-agent / retrospective / detour
  extraction / normalization / prompt optimization) now **refuse to fall back** when `providerCode`
  is empty and throw an explicit error, forcing upstreams to pass the real provider.

### ⚙️ Changed: context limit raised to 1M (per user preference)

- `application.yml` `provider-max-context-tokens.huoshan`: `400000` → **`1000000`**, so compaction
  triggers at **850K** (`compact-threshold=0.85`), aiming to compact less and preserve the prefix
  cache.
  > Trade-off: a full 850K-token prefill takes ~105 seconds vs ~15 seconds at 340K.
  > Adjust back to `400000` if faster recovery is preferred.

### 🔧 Other fixes

- **Conversation message page API** gained `compactedUpToMessageId` / `compactedSummaryTokens`;
  both frontends now exclude compacted messages and add summary tokens, unifying context-usage
  accounting (the frontend previously showed 171K vs an actual ~50K, ~3.4x too high).
- **Empty-round retry cap lowered from 3 to 1**: empty replies come from the model "thinking then
  stopping" on very long contexts (`finish_reason=stop`, `completion_tokens=1850` /
  `reasoning_tokens=1817`, empty content), not `max_tokens` truncation; retrying does not guarantee
  success while each retry perturbs the prefix → guaranteed miss → 41 seconds wasted per attempt.
- **Compaction LLM call timeout** tightened from 60s to 20s.
- **Compaction interval debounce** (`MIN_COMPACT_INTERVAL_MS=120s`) prevents duplicate compaction.
- **Sub-agent panel** now only lists `running` entries.

### ⚠️ Upgrade notes

- **Backend restart required** (token calibration, compaction strategy, and the persistent
  detour-hint cache all initialize at startup).
- **Update backend and frontend together** (SSE idle timeout and compaction-boundary fields live
  in the frontend).
- No database schema changes; `<userData>/runtime/detour-hint-cache.json` is created on demand
  (safe to delete, it will be rebuilt on the next request).
- **This release will experience one "first miss after restart"**: the first request after upgrading
  needs to rebuild the cache baseline; subsequent restarts no longer miss
  (text is persisted; only 24h TTL expiry causes another single miss).

---

## [3.3.2] - 2026-11-16

> **Single-fix release**: resolves a reproducible HTTP 500 on the "Device Link → Agent Authorization"
> endpoint. The root cause is a **legacy narrow column definition**: `agent_avatar VARCHAR(20)` cannot
> hold the URL of an image avatar.
> This release **requires a backend restart**; it includes an automatic widening migration for
> existing databases, so no manual SQL is needed and in-place upgrade works.

### 🔥 Fixed: "Agent Authorization" under Device Link always returned HTTP 500 (user-reported, P0)

- **Symptom**: on the v3 "Device Link" page, selecting an agent and clicking authorize popped up
  "Service error HTTP 500 Internal Server Error" for
  `POST /api/p2p/agent-auth/grant/{peerId}`. Cancel and list-authorizations worked fine;
  **only the authorize step failed**.
- **Root cause (one column too narrow, whole chain collapses)**:
  - `p2p_agent_authorization.agent_avatar` was defined as **`VARCHAR(20)`**, while both
    `agent_config.avatar` and `sys_user.avatar` are **`VARCHAR(255)`** — this table was designed
    when avatars were assumed to be emoji only, and nobody widened it later.
  - The user switched the agent avatar to an **image**, stored as a URL:
    `/api/avatar/file/f4fe889fb991454496e272fbc6ede39b.jpg`, **53 characters** long.
  - On authorize, `grantAuthorization` writes that avatar URL into `agent_avatar` as a redundant
    field, so the database threw
    `Value too long for column "agent_avatar CHARACTER VARYING(20)"`
    (H2 error code `22001-232`), which was uncaught → surfaced as HTTP 500.
  - **Why other endpoints were unaffected**: `getMyAuthToPeer` / `getPeerAuthToMe` only **read**,
    and `cancelAgentAuth` only runs `UPDATE status='cancelled'` (never touching the avatar column),
    so only the authorize write path hit the column width.
  - **Why the logs had no clue**: `app.log` contained only startup records, and `trace.db` had
    **zero** `MERGE INTO p2p_agent` entries — the evidence could only be obtained by reproducing
    against the database directly.
- **Fix (three changes + one safety net)**:
  1. `P2pAgentAuthorizationMapper.createTableIfNotExists` — the table now declares
     `agent_avatar` as `VARCHAR(255)`, aligned with `agent_config.avatar` / `sys_user.avatar`;
  2. added `widenAgentAvatar()` — an idempotent ALTER:
     `ALTER TABLE p2p_agent_authorization ALTER COLUMN agent_avatar VARCHAR(255)`;
  3. `P2pAgentService.init()` calls that migration (wrapped in try-catch; failure only warns and
     never blocks startup). **This is the key for existing users** —
     `CREATE TABLE IF NOT EXISTS` does nothing to an existing table, so without this explicit
     widening an upgraded old database would stay at `VARCHAR(20)` and keep returning 500;
  4. corrected two sibling definitions so a freshly created database cannot regress:
     - `agent_avatar VARCHAR(20)` → `VARCHAR(255)` in `P2pAgentService.migrateAuthTable()`;
     - `avatar VARCHAR(20)` → `VARCHAR(255)` in the `agent_config` DDL inside `DeepSeekServiceImpl`.
- **Verification (before/after, measured on the same database)**:
  - before the fix, running that same MERGE with the real 53-character avatar URL:
    `Value too long for column "agent_avatar CHARACTER VARYING(20)": "...jpg" (53)` ❌
  - after widening, the same SQL: **executed successfully, 1 row affected** ✅
  - idempotency: repeating `ALTER COLUMN ... VARCHAR(255)` did not error ✅
  - column width re-check: `agent_avatar` = **255** in `INFORMATION_SCHEMA` ✅
  - `mvn -DskipTests compile` → `BUILD SUCCESS` ✅
- **Blast-radius check**: scanning every `avatar` column in the database found only this one at 20;
  `agent_config.avatar` (255) and `sys_user.avatar` (255) were already fine.
  The table's other columns `agent_name VARCHAR(100)` and `agent_description VARCHAR(500)` match the
  limits of their `agent_config` sources, so there is no overflow risk there.

### ⚠️ Upgrade notes

- **A backend restart is required** for the fix to take effect (the migration runs in
  `@PostConstruct init()`).
- Existing databases are widened automatically, **no manual SQL needed**. In environments where DDL
  is restricted, run once manually:
  `ALTER TABLE p2p_agent_authorization ALTER COLUMN agent_avatar VARCHAR(255)`
- No other schema changes, no data migration, in-place upgrade works.

---

## [3.3.1] - 2026-11-16

> **Stability release**: fixes 20 functional defects found in the previous two review rounds. Two of
> them are **directly user-visible failures** (chat input growing abnormally tall, session list not
> refreshing after deletion), four are silent **state leaks / data misplacement**, and three are
> **unclamped parameters** causing integer overflow and DoS exposure.
> This release **requires a backend restart and a frontend reload**; no database changes, no migration,
> in-place upgrade works.

### 🔥 Fixed: chat input grows abnormally tall after sending, only recovers after typing again (user-reported, P0)

- **Symptom**: on the v3 chat page, after typing a long message (taller than 200px) and sending it,
  the input box **stays at maximum height** until any further character is typed.
- **Root cause (Vue reactivity timing)**: in `ChatComposer.vue`,
  `watch(() => props.modelValue, () => autoResize())` used the default `flush: 'pre'`, which runs the
  callback **before the DOM is updated**. On send, `ChatView` first `emit('send')` then
  `draft.value = ''`; the watch fires immediately and `autoResize()` reads a textarea whose
  **DOM value is still the long text**, so `el.style.height = min(scrollHeight, 200) = 200px` is
  written permanently. Then the DOM is cleared, but `autoResize` has already finished and
  **nothing corrects it** → the box stays at 200px. With short text the computed height is 54px,
  which is why it only happened "sometimes".
- **Fix**:
  - `watch` changed to `{ flush: 'post' }` so `scrollHeight` is read after the DOM updates;
  - the callback also wraps `nextTick(autoResize)` to cover multiple value changes within one tick;
  - added `onMounted(() => autoResize())` for components created with a pre-filled draft;
  - added `watch(() => props.rows, ...)` so switching between empty state (rows=3) and in-session
    (rows=2) recomputes the height.

### 🔥 Fixed: session list not refreshing after deletion, only cleared by a browser refresh (user-reported, P0)

- **Symptom**: after deleting a session it **remained in the sidebar**; clicking it revealed a 404.
  Only a full browser refresh removed it.
- **Root cause (concurrent de-duplication returned the "stale" result)**: `App.vue`'s
  `loadConversations()` unconditionally returned the in-flight promise whenever
  `conversationsInFlight` was non-null. This timing is easy to hit when deleting — streaming
  finalization, background polling, or session switching may all have a `loadConversations` in
  flight — so the `await loadConversations()` after deletion received the result of the request
  issued **before** the deletion, writing the deleted session back into the list.
- **Fix**: added a `force` parameter so post-write refreshes can **bypass de-duplication**:
  - with `force=true` it first awaits the in-flight request (swallowing its error), then issues a new one;
  - if a newer request starts while waiting, it is reused (it is necessarily fresher);
  - `force=true` applied to 7 write paths: session deletion, end of a conversation round
    (affects ordering), new session acquiring its real id, agent switching (3 places), and
    delegate navigation that must confirm the session exists;
  - the 3 **first-paint** loads intentionally keep no `force` (the list is empty then, so the
    "one request per concurrent refresh" benefit is preserved).

### 🔥 Fixed: `file_writer` required-parameter field name mismatch blocked every schema-correct call (P0)

- **Symptom**: calling `{"action":"write","file_path":"...","content":"..."}` exactly as the tool
  schema specifies always produced "missing required parameter: path" and the tool never ran.
- **Root cause**: `ToolExecutor.REQUIRED_PARAMS` registered `path` for `write`/`edit`, while
  `FileWriterTool` actually reads `args.path("file_path")` (and the schema declares `file_path`).
  `isNonEmpty` has no alias handling, so the mismatch rejects the call outright. Only `delete`
  genuinely reads `path`.
- **Fix**: table changed to `write` → `["file_path","content"]`, `edit` →
  `["file_path","old_text","new_text"]`, `delete` keeps `["path"]`. Verified live: rejected before
  the fix, executed normally after.

### 🔥 Fixed: `iteration` not incremented, `maxIterations` guard defeated, unbounded recursion possible (P0)

- **Symptom**: re-entering the tool loop from truncation continuation, supplementary-requirement
  injection, or the `concatWith` fallback did not increase the iteration counter, so long tasks
  could recurse indefinitely.
- **Root cause**: those three recursive calls in `DeepSeekServiceImpl` passed `iteration` instead of
  `iteration + 1` (the five normal tool-execution paths all use `+1`).
- **Fix**: all three paths now pass `iteration + 1`. The judge-expansion branches (passing
  `iteration` while raising `newMaxIterations`) are correct by design and were left untouched.

### 🐛 Fixed: `AbortError` indiscriminately reported as "request timeout", misdirecting users to the backend

- **Symptom**: when the user cancelled a request (or a component unmounted, or a request was
  superseded), the UI showed "request timed out, please check that the backend is running",
  pointing diagnosis in the wrong direction.
- **Root cause**: both frontends' `http-client` mapped **any** `AbortError` to "timeout". In reality
  `AbortError` has two sources: (1) this module's own timeout timer, and (2) the caller's own
  `AbortController` (cancel / unmount / preemption) — the latter has nothing to do with the backend.
- **Fix**:
  - `frontend-v3`: `rawFetch` determines the source in its catch block via
    "is the external signal aborted" and records it in a `WeakSet`; `normalizeError` then reports
    "request cancelled" instead of "request timed out". Signal state is used rather than tagging the
    error object because the `DOMException` thrown by `fetch` is not guaranteed to be the same
    instance across hosts.
  - `frontend` (classic): the catch block checks `options.signal?.aborted` to distinguish the two
    cancellation semantics.

### 🐛 Fixed: per-session sharded state left unclear / unmigrated, causing stale badges and broken pagination

- **Symptom**: after deleting a session the status bar still showed the "N rollback-able rounds"
  badge; after a draft session became real, the "AI browser" entry disappeared and the first
  scroll-up could load duplicate or empty older history.
- **Root cause**: `App.vue`'s `dropConversationState` failed to clear 7 per-session sharded states,
  and `migrateConversationKey` failed to migrate 5. Both share one root cause —
  **"collection state only has add/set, no delete/migrate"**.
- **Fix**:
  - `dropConversationState` now also clears `snapshotCountMap`, `snapshotHintMap`, `cursorMap`,
    `hasMoreMap`, `browserTabsMap`, `conversationAgentMap`, `conversationTitleMap`;
  - `migrateConversationKey` now migrates the first five (the latter two are written directly by
    `loadConversations` under the real id and never hold valid values under a draft key, so they are
    intentionally excluded);
  - both functions now state in comments that any new per-session-keyed ref must be registered in
    both places, preventing a repeat of the same omission.

### 🐛 Fixed: AI browser tab polling timer not cleared on unmount

- **Symptom**: with hot module replacement repeatedly recreating the component, one 4-second polling
  timer leaked per cycle, accumulating into continuous idle backend requests.
- **Root cause**: `App.vue`'s `onBeforeUnmount` cleared `delegateClock` and `subAgentTimers` but
  missed `browserPollTimer` (the same class of omission as the "sub-agent overlay never disappears"
  fix in the previous round).
- **Fix**: added `stopBrowserPoll()` to `onBeforeUnmount` and documented the three timer kinds inline.

### 🐛 Fixed: integer overflow in user-list pagination `offset`

- **Symptom**: a large `page` value produced anomalous results or a database error.
- **Root cause**: `UserServiceImpl.listUsers` computed `int offset = (page - 1) * pageSize`, while
  `UserController` takes `page`/`pageSize` straight from `@RequestParam` with **no upper bound**.
  With `page=2147483647, pageSize=100` the product overflows to negative → `LIMIT -214748..., 100`.
- **Fix**: `pageSize` clamped to `[1, 200]`, `page` at least 1, and `offset` computed in `long` then
  clamped to `Integer.MAX_VALUE` (an out-of-range page returns an empty page with a correct total
  instead of throwing, keeping the pagination contract stable).
- **Note**: `FileAssetService` (cap 200) and `LessonService` (cap 100) already had clamping; this
  completes the only missing entry point.

### 🐛 Fixed: P2P history pagination without any bound

- **Symptom**: a huge `limit` could pull the entire chat-history table in one call.
- **Root cause**: `P2pController.getHistory` passed `offset`/`limit` straight through, reaching SQL
  unchanged via `P2pChatService`. The peer channel is an externally connectable surface, making this
  a memory/bandwidth amplification vector.
- **Fix**: clamped in the service layer — `offset` at least 0, `limit` clamped to `[1, 200]`
  (placed in the service, not the controller, so future callers are protected too).

### 🐛 Fixed: 7 thread pools missing `@PreDestroy`, leaking across context rebuilds

- **Symptom**: after hot deployment or repeated `@SpringBootTest` refreshes, idle threads and queued
  tasks kept accumulating.
- **Root cause**: the threads are daemons (so JVM exit is not blocked), but nothing closed the old
  pools when a Spring context was rebuilt. The previous round only added shutdown to
  `CompactionService`.
- **Fix**: added 6 missing `@PreDestroy` methods:
  - `DeepSeekServiceImpl` — the `bg-task-` pool; disposes in-flight task subscriptions before
    shutting down, and clears `taskSubscriptions` / `judgeGrantedIterations`;
  - `AgentForkManager` — the `sub-agent-` pool (`corePoolSize=20` never reclaimed, the most visible
    accumulation); also clears its 4 tracking maps;
  - `LessonRecorder` / `LessonReviewService` / `LessonDetourService` / `LessonNormalizerService` —
    four single-thread pools.
  Uniform pattern: `shutdownNow()` + `awaitTermination` (3–5s) + interrupt-flag restoration.

### 🐛 Fixed: update-asset selection ignored Windows architecture

- **Symptom**: if a release shipped both x64 and arm64 exes, an ARM machine would receive the x64
  installer (it installs but performs badly or fails to run), silently and with no way for the user
  to tell.
- **Root cause**: the `win32` branch of `pickAsset` in `electron/update-utils.js` **ignored `arch`
  entirely**, taking simply the first exe that looked like a setup. `update-manager` also called it
  without passing `platform`/`arch` (relying on defaults).
- **Fix**:
  - `platform`/`arch` now default to `process.platform` / `process.arch`;
  - the Windows branch gained three-tier matching: exact architecture suffix → generic package
    without any architecture suffix (compatible with current naming) → first as a last resort;
  - the Linux branch gained the same architecture-suffix matching.
  - Verified across 7 scenarios (dual-arch x64/arm64 machines, a single generic package, macOS,
    Linux) — all selected correctly.
- **Note**: the current release has only one architecture (taking the "generic package" branch); this
  change is groundwork for future multi-architecture releases.

### 🐛 Fixed: tool result still exceeded budget under a tiny budget

- **Symptom**: with a budget of 300 the output was 304 bytes, and the trailing fallback could push
  the result over budget again.
- **Root cause**: the tiny-budget branch omitted two `SEP` separator costs, and the trailing
  `Math.max(MIN_HEAD, ...)` could push the already-compressed head back up to the minimum.
- **Fix**: replaced with exact clamping; verified 300 → 300.

### 🐛 Fixed: history summary marker collided with the compact prefix, permanently skipping compacted messages

- **Symptom**: history messages compacted by `compactHistoryMessages` were misidentified as
  "already summarized" and permanently skipped, disabling subsequent trimming.
- **Root cause**: `ContextBuilder.TRIM_SUMMARY_MARK` was `"[工具 "`, while `compactHistoryMessages`
  generated the same `"[工具 ..."` prefix — the two collided.
- **Fix**: the marker is now `"[CC-TRIM][工具 "` (unique prefix), and the duplicated "工具" assembly
  at the generation site was corrected.

### 🐛 Fixed: `tool_calls` estimated at a flat 15 tokens, severely underestimating large file writes

- **Symptom**: writing large files was underestimated by roughly 1400× (15 vs 21028 measured),
  breaking trimming decisions and causing API 400 errors.
- **Root cause**: `TokenEstimator` always counted `tool_calls` as a flat 15 tokens, ignoring the
  actual argument size.
- **Fix**: added `estimateToolCalls()` estimating from the real JSON length. Added 6
  `TokenEstimatorTest` cases plus a reverse verification (temporarily reverting to the flat 15 made
  3 assertions fail, proving the test is effective).

### 🐛 Fixed: `int` overflow in log-search pagination

- **Symptom**: large page numbers silently returned an empty page (no error, hardest to diagnose).
- **Root cause**: `page * size` and `(page - 1) * size` overflowed to negative in `int`, so the
  sliding window's "over limit → discard" condition always held and the window was always empty.
- **Fix**: both computations now use `long` and clamp to a sane upper bound, preserving normal
  pagination semantics.

### 🐛 Fixed: `provider-max-context-tokens` silently fell back on case mismatch

- **Symptom**: writing `huoshan: 400000` in yml but looking up the lowercase key meant that a yml
  entry like `HuoShan` silently fell back to the global 300000 with no warning.
- **Root cause**: `DeepSeekConfig.resolveMaxContextTokens` used
  `providerMaxContextTokens.get(providerCode.trim().toLowerCase())` directly while yml keys are
  preserved verbatim.
- **Fix**: added a case-insensitive fallback lookup plus a `warn` log so mismatches are no longer silent.

### 🐛 Fixed: `Long.parseLong` in `validateToken` without exception handling

- **Symptom**: an invalid token threw `NumberFormatException`, producing a 500 instead of treating
  the caller as unauthenticated.
- **Fix**: wrapped in `try-catch`, returning `null` for invalid input.

### 🐛 Fixed: `msgTokenCache` clearing the whole table on overflow, causing periodic stalls

- **Symptom**: scrolling a long session produced one noticeable stall, recurring periodically.
- **Root cause**: `msgTokenCache` called `clear()` on crossing 4000 entries, instantly invalidating
  every estimate so the next refresh recomputed the entire loaded list.
- **Fix**: now evicts **the oldest quarter in insertion order** (Map preserves insertion order),
  keeping the same capacity ceiling but making eviction gradual rather than one full rebuild spike.

### 🐛 Fixed: login challenge code used predictable `java.util.Random`

- **Symptom**: the login challenge code was theoretically reversible.
- **Root cause**: `RandomCodeUtil` used a shared `java.util.Random` — a linear congruential PRNG
  whose internal state can be reconstructed from a short output sequence. This class generates the
  `MD5(MD5(password) + code)` challenge, so predictability allows precomputing the digest.
  Concurrent `nextInt` calls also lose seed updates.
- **Fix**: switched to `SecureRandom` (thread-safe and cryptographically secure) while keeping the
  static singleton reuse (to avoid re-initializing the entropy source), plus a guard for `length <= 0`.

### 🐛 Fixed: `WorkspacePane` attached a document listener at setup top level

- **Symptom**: functionality was correct today, but the pattern was fragile: SSR throws outright,
  and if the component were later wrapped in `<KeepAlive>` or toggled by `v-if`, `setup` runs only
  once while `onBeforeUnmount` removes the listener every unmount — losing it permanently.
- **Fix**: moved to `onMounted` so registration and removal are strictly paired.

### ✅ Verified as already correct

The following modules were cross-checked this round and confirmed **correct**, left unchanged:

- The entire `ToolExecutor.REQUIRED_PARAMS` table (all six tool families) checked field by field
  against what each tool actually reads; `file_writer` was the only mismatch;
- `ConversationController` message-pagination contract (`beforeId`/`rounds` names match, `rounds`
  capped at 50);
- `getMessagesPage` round-cursor algorithm (`${offset}` bounded 0–49 by the service, no injection risk);
- `execute_sql`'s three layers of protection (single statement + type whitelist + length limit);
- every `*Drawer.vue`'s `watch` back-fill and `submit`'s `finally` reset;
- `P2pChatDrawer` lifecycle (keydown listener and polling both strictly paired);
- Electron `before-quit`'s three-layer cleanup chain (PTY sessions / browser bridge / backend process);
- Electron download integrity check and the double validation of the "already downloaded" state.

### 🔢 Version sync

- `pom.xml` project version → 3.3.1
- `frontend/package.json` + `package-lock.json`
- `frontend-v3/package.json` + `package-lock.json`
- `electron/package.json` (`version` + `code-craft-3.3.1.jar`) + `package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- README badges (zh/en), 13 docs headers and packaging examples

### 📋 Verification record

All of the following were run before this release and passed:

- `mvn -DskipTests compile` → `BUILD SUCCESS`
- all 5 `main`-method self-check programs passed, **57 assertions total, 0 failures**:
  `TokenEstimatorTest` (6), `ToolResultBudgetTest` (34), `LogServiceSearchTest` (6),
  `ContextBuilderTrimTest` (5), `SnapshotDirGuardTest` (6)
- `frontend-v3` typecheck + build: 0 errors
- `frontend` (classic) typecheck + build: 0 errors
- `pickAsset` verified across 7 platform/architecture combinations, all correct

### ⚠️ Upgrade notes

- **A backend restart and frontend reload are required** (the backend embeds the frontend build into
  `static/`, so a rebuild is needed for changes to take effect).
- No schema changes, **no migration**; in-place upgrade works.
- For the two user-visible defects, please confirm after upgrading: for the input height, type
  10+ lines, send, and observe whether it returns to the default height; for the session list,
  delete one session while another is streaming in the background and observe whether the sidebar
  removes it immediately.

---

## [3.3.0] - 2026-11-16

> **Context and log-visibility release**: fixes the model "amnesia" caused by tool-loop trimming
> replacing historical tool results with empty shells and rewriting them on every round; truncated
> output is no longer mistaken for "task complete" (it now auto-continues). Also fixes two
> long-standing defects: the log page could never show the newest logs, and snapshots treated
> directories as files.
> This release **requires a backend restart**; no database changes, no migration, in-place upgrade works.

### 🔥 Fixed: tool-loop trimming erased history, making the model repeat itself (P0)

- **Symptom**: in long tasks the model "forgot what it was doing halfway through", repeatedly
  emitting the same opening line (e.g. "I'll stop verifying and fix it now" round after round)
  and then redoing work it had already done. The same task behaved correctly in "Compact" and
  "Full" context modes — **only "Balanced" mode was affected**.
- **Root cause (three compounding defects)**:
  1. **Information erased**: successful tool results were replaced wholesale with
     `[Tool xxx succeeded - trimmed due to context limit, use query_tool_history for full result]`,
     a shell containing no content at all. In a tool loop the model relies on tool results to track
     progress; once they all become the same empty string it no longer knows which file it read,
     what it found, or which step it reached.
  2. **Insufficient coverage → rewritten every round**: the old implementation only summarized
     `[0, summaryEnd)` while keeping the last 2 rounds, yet the token bulk often sits at the tail.
     A single pass could not reach the limit, so **every round** decided "still over limit → trim
     again". Production logs show `438225 → 438096 tokens` (only **129** saved, effectively
     nothing), and the repeated rewrites invalidated the prefix cache continuously
     (measured TTFB degraded from 1.4s to 20s).
  3. **Protection window too narrow**: only the last **2** tool rounds were kept intact, but tool
     results slide by round — at round N, t(N-1)/tN are intact; at round N+1, t(N-1) has become
     "third from the end" and is summarized immediately. Each tool result therefore survived intact
     for only 2 rounds, so the model could only ever see "the last two steps".
- **Fix**:
  - Summaries now **keep a prefix**: 400 chars for success, 300 chars for failure (failure text is
    extremely valuable for avoiding repeated mistakes), so the model can recognize "I already did
    this step, and roughly what came back".
  - New idempotency marker `[Tool `: already-summarized messages are **skipped untouched** in later
    rounds, guaranteeing "stable after the first trim" instead of rewriting history every round.
  - New `findNextSummaryCursor` for progressive expansion: re-estimate after summarizing, and if
    still over limit, pull the next `assistant(tool_calls)` into the summarizable region until it
    converges or nothing is left.
  - Protection window raised from a hard-coded 2 to `PROTECT_RECENT_TOOL_ROUNDS = 8`: 8 rounds is
    about 20K–24K tokens, only 8% of a 300K budget, buying an 8-step continuous view.
  - **Hard floor**: the last `assistant(tool_calls)` and everything after it (the round currently in
    progress) is never summarized; otherwise the model cannot even see the latest step's result and
    will immediately repeat the same tool call.
- **Why only Balanced mode broke**: Full mode passes real `reasoning_content` back, so the chain of
  thought preserves continuity. Compact mode summarizes tool results deterministically at build
  time (short), so the token count stays low enough that this fallback trimming path is **never
  reached**. Only Balanced mode loses reasoning *and* keeps raw long results, so it always triggers trimming.

### 🔥 Fixed: `finish_reason=length` mistaken for "task complete", long tasks stopped after ~19 rounds (P0)

- **Symptom**: the model printed one line such as "Starting." and then nothing; the task was marked
  complete. Every round ended with a clean `[DONE]` in the log and there was no `IOException`,
  `timeout` or `connection reset`, so conventional "network disconnect" investigation found nothing.
  The same task reached `iteration=125` on DeepSeek official but only `iteration≈18~19` on Volcengine Ark.
- **Root cause**: "is the task finished" was decided solely by whether the round contained
  `tool_calls`, while **`finish_reason` was never parsed anywhere in the codebase**. In the OpenAI
  protocol `length` means **output was truncated by max_tokens** — the model had not finished its
  sentence and never got to emit `tool_calls`, yet the code treated it as "no tool calls → natural
  end", saved the half-baked reply and closed the task. Ark triggers this more often because
  `deepseek-v4.1-flash` runs in thinking mode, where `reasoning_content` also consumes the output
  budget; a long chain of thought exhausts it.
- **Fix**:
  - Capture `choices[0].finish_reason` during streaming parsing (`AtomicReference`, overwritten only
    when non-null, so intermediate frames cannot blank out a value already obtained).
  - On `length`, **do not** mark the task complete: skip growth-system settlement and skip
    conversation retro (incomplete content would distort conclusions), and set `_finishReason=length`.
  - The partial content is appended to context as an **intermediate assistant message** (so the model
    can continue next round) instead of being persisted as the task result.
  - The outer `concatWith` detects the truncation marker, injects
    `[auto-continue] the previous output was truncated by the length limit, please continue from where it stopped…`
    and **re-enters the tool loop**; the UI shows `✂️ Output hit the length limit, auto-continuing...`.
    Continuation is still bounded by `maxIterations` and the existing guards, so it cannot loop forever.

### 🐛 Fixed: log page could never show the newest logs (paging direction was reversed)

- **Symptom**: the log page could not show recent entries (e.g. everything after 09:55 was invisible).
- **Root cause**: `LogService.search()` collected `maxCollect = page * size` lines starting from the
  **beginning of the file**, so `page=1` returned the **oldest** 500 lines. Measured `app.log` had
  13018 lines with 09:55 at line 383; the following 12564 lines all fell outside the window — the
  newer the log, the less likely it was visible.
- **Fix**:
  - Backend now uses a **sliding window** (`ArrayDeque` + `addLast` / `removeFirst`) keeping only the
    newest `maxCollect` lines, so `page=1` returns the **newest page**, matching tail-mode semantics.
  - Frontend `App.vue` gained `LOG_SEARCH_PAGE_SIZE=200`, `logSearchPage`, `logLastQuery`; search mode
    now supports loading an earlier page via `page+1`.
  - `LogListView.vue` removed the UI restriction that only tail mode could show the load-earlier
    button, and `panelMeta` / `statusText` now report loaded counts and paging hints in search mode.

### 🐛 Fixed: snapshots treated directories as files, throwing `AccessDeniedException`

- **Symptom**: `computeDiffStats` threw `java.nio.file.AccessDeniedException` with a path ending in
  the package name `sso` — that is a **directory**, not a `.java` file. On Windows, calling
  `Files.readAllBytes` on a directory always throws this (a directory is not a readable stream).
- **Root cause**: when `file_writer` ran `action=delete` with `path` pointing at a directory,
  `ToolExecutor.resolveFilePath` passed the directory into the snapshot chain as a "file to modify";
  the backup stage `Files.copy(directory)` only created an empty directory, and later diff statistics
  or rollback blew up reading it. Since the relevant `SnapshotService` methods are `synchronized`,
  repeated exceptions also slowed the whole snapshot chain.
- **Fix (three layers of defense)**:
  - `SnapshotService.createSnapshot` guards at entry: existing-but-not-regular files return `null`
    immediately, without creating a snapshot directory or writing metadata / index.
  - `SnapshotService.computeDiffStats` now uses `Files.isRegularFile` everywhere, plus a warn-and-skip
    branch for historical dirty data (directory entries already persisted by older versions).
  - `ToolExecutor.resolveFilePath` returns `null` for "exists but not a regular file", blocking it at the source.

### ✅ Self-checks

- New `LogServiceSearchTest` (6 cases): page=1 returns the newest page, total is the real hit count,
  page=2 is older than page=1, adjacent pages join without overlap or gaps, large page size keeps the
  whole window, small window still keeps the newest 5 lines.
- New `SnapshotDirGuardTest` (6 cases): directories create no snapshot, leave no snapshot subdirectory,
  write no index entry; regular files still snapshot normally (no false positives);
  `computeDiffStats` does not throw for directories; files inside a directory still snapshot normally.
- `ContextBuilderTrimTest` (5 cases) all green: tool-loop trimming 396191 → 114601 tokens (71% down, in one pass).

### 🔢 Version sync

- `pom.xml` project version → 3.3.0
- `frontend/package.json` + `package-lock.json`
- `frontend-v3/package.json` + `package-lock.json`
- `electron/package.json` (`version` + `code-craft-3.3.0.jar`) + `package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- README badges (zh/en), 8 doc headers, 4 packaging examples, FAQ version sample

### ⬆️ Upgrade notes

- **Backend restart required** (Java changes touch streaming parsing, context trimming, log search and the snapshot service).
- **No database schema changes**, no migration; in-place install works.
- Frontend changed as well; a hard refresh (`Ctrl+F5`) is recommended to avoid stale assets.

---

## [3.2.0] - 2026-11-16

> **Long-task stability release**: fixes the root cause of "long tasks disconnect in the middle
> for no apparent reason" (the SSE stream had no heartbeat during silent periods, so intermediate
> layers reclaimed the connection as idle), and fixes two silent failures in context trimming —
> production logs showed the pathological state "estimated 429388 tokens over limit, trimming
> executed, 0 messages removed". Also introduces **per-provider context limits**, so platforms
> like Volcengine Ark whose window is far larger than the global setting are no longer
> mis-trimmed by the global 300K threshold.
> This release **requires a backend restart and a hard frontend refresh**;
> no database schema changes, no data migration, in-place upgrade is fine.

### 🔥 Fix: no heartbeat anywhere in the SSE chain — silent periods get killed by intermediate layers (P0, root cause of disconnects)

- **Symptom**: a long task suddenly "disconnects" midway. The frontend reports no error at all,
  while the backend shows every `agent_task` as `status=completed` with `error_message = null`.
  The same session occasionally did this on DeepSeek official, but noticeably more often on
  Volcengine Ark.
- **Root-cause chain**:
  1. SSE is a push model: bytes flow only when the upstream has events. While tools run
     (builds, large file reads, waiting on sub-agents) the upstream may stay silent for a long
     time, and `SseBatchUtil.batch()` emits **not a single byte** downstream;
  2. Measured in-turn silent gaps reached **125.8 / 96.1 / 90.4 seconds**, with **59 / 525**
     gaps at or above 30 seconds;
  3. Intermediate layers (proxies, firewalls, reverse proxies, connection-tracking tables)
     commonly treat a connection idle for **30–60 seconds** as dead and reclaim it;
  4. The frontend `reader.read()` simply receives `done`, and `readSseStream` treats that as a
     normal ending and yields `complete`. The result looks like "the stream quietly ended" —
     no error, no notice;
  5. It happened more often on Ark because its time-to-first-byte is longer
     (measured max TTFB 23.5s, mean 1146ms), so the silent window hits the threshold more easily.
- **Fix**: added silent-period heartbeat keep-alive in `SseBatchUtil`:
  - a separate `Flux.interval` branch **merged** with the event stream, deliberately not fed
    through the 50ms batch window — merging it there would hold it back, because `bufferTimeout`
    starts its timer when the first element arrives and nothing wakes it during silence;
  - a heartbeat is emitted only after **15 seconds** of silence, so dense output produces no
    extra frames;
  - implemented as "1-second lightweight tick + silence check" rather than a plain
    `interval(15s)` — the latter would delay shutdown by up to a full 15-second period after the
    upstream completes, leaving the connection hanging;
  - the payload is the single-key JSON `{"event":"heartbeat"}`, **not an SSE comment line**:
    the output goes through `ServerSentEvent.builder`, and Spring prefixes every payload line
    with `data: `, so a comment line would be encoded as `data: : keepalive` — not valid JSON,
    and the frontend would fall into its "non-JSON means body text" branch and render it.
- **Frontend counterpart**: `sse-client.ts` explicitly drops heartbeat frames. The payload
  already lands on `return null` naturally, but that relies on the coincidence "single-key JSON
  happens to have no sessionId"; if a `ts` / `seq` field is ever added, the coincidence breaks
  and a heartbeat could be rendered as body text. The explicit check turns it into a contract.

### 🔥 Fix: context trimming removed 0 messages, spinning without progress (P0, amplified the disconnects)

- **Symptom**: the log repeatedly showed
  `context sliding-window drop: estimated 429388 tokens (limit 300000)` followed by
  `context drop complete: removed 0 messages, 273 remaining, estimated 429388 tokens` —
  ten consecutive iterations with no progress around 10:57; request bodies grew to **740K chars**.
- **Root cause**: `findProtectStart` returns `1` when the number of `user` turns is fewer than
  `protectRounds` (tool loops commonly have exactly one `user` message). The trim loop starts at
  `idx = 1` with condition `idx < lastIdx` where `lastIdx = 1` — **never true, so nothing was ever
  removed**. This was not "trimming that had no effect"; trimming never ran at all.
- **Fix**: `trimToTokenBudget` now has a **degradation chain** — if the context is still over the
  limit after trimming within the protected band, the band is progressively shrunk
  (`protectRounds` → `1` → `0`), each level reusing the same loop and logging the downgrade.
- **Hardening (important)**: at the `0`-round level the trimmer must **never remove the last
  `user` message or anything after it** (the current turn). The removable upper bound is now the
  **stricter** of two constraints: `min(protected-band start, index of last user message)`.
  The first implementation used `max`, and the self-check caught a real regression —
  "62 messages trimmed down to 2 with the user question deleted", which would leave the model
  with nothing to answer and is far worse than an over-limit context. That constraint is now
  locked in by a test case.

### ✨ New: per-provider context limits (no more one-size-fits-all mis-trimming)

- **Background**: `max-context-tokens` used to be a single global value shared by all providers,
  but real windows differ a lot: DeepSeek official 1M, Volcengine Ark Coding Plan **1049K**,
  some relay stations / small models only 128K–256K. Using a global 300K for Ark meant premature
  trimming — and trimming itself changes the message prefix, invalidating the prompt cache
  (roughly a 50x price difference) while also inflating the request body and lengthening prefill.
- **Implementation**: `DeepSeekConfig` gained a `providerMaxContextTokens` override map plus
  `resolveMaxContextTokens(providerCode)`; unconfigured providers fall back to the global value
  (preserving existing behavior). All three places that decide based on the limit now go through
  it: `ContextBuilder.trimToTokenBudget`, `CompactionService.decide / asyncPrecompress`, and the
  tool-loop guard in `DeepSeekServiceImpl` (`resolveProviderCode` reads the actual provider from
  the request's `_llmClient`).
- **Configuration** (`application.yml`):

```yaml
deepseek:
  max-context-tokens: 300000
  provider-max-context-tokens:
    huoshan: 400000
```

- **Sizing principle (do not max it out)**: a larger request body means longer prefill, longer
  TTFB, a longer silent window in long tasks, and therefore a higher chance of being cut off by
  an intermediate layer. Ark uses only about 38% of its window — deliberately conservative.
  At a 740K-char request body, measured TTFB was already 17–23 seconds.

### 🔧 Docs: two easy-to-miss points in the Volcengine billing V4 signature

- Added section 4.5.1 to `docs/LLM_PROVIDER_SYSTEM.md`:
  - **`content-type` does not participate in signing**: the official `@volcengine/openapi`
    lists it in `unsignableHeaders` (HTTP clients may rewrite that header, and signing it
    produces "locally computed signature ≠ request actually sent").
    This project signs `host;x-content-sha256;x-date`;
  - **Missing credentials must be distinguished from wrong credentials**: a lookup table for
    `InvalidAccessKey` / `SignatureDoesNotMatch` / `InvalidSecretToken` / `InvalidCredential`.
    Key discriminator: `SignatureDoesNotMatch` means the **AK exists** and the problem is the
    SK or the signed headers.

### 🧪 New self-checks (so these silent failures cannot regress unnoticed)

- `SseBatchUtilHeartbeatTest` (4 cases): heartbeat must be emitted during silence / no heartbeat
  during dense output / fast convergence after upstream completion (measured 108ms) /
  heartbeat payload safely ignorable by the frontend;
- `ContextBuilderTrimTest` (5 cases): multi-turn over-limit must actually trim / 2-turn boundary
  falls back correctly / **single-user tool loop must keep the user question** / no trimming
  when under the limit / tool-loop trimming must meaningfully reduce tokens
  (measured `396191 → 108945`, going from "0 truncated" to "28 summarized, 2 truncated").
- Regression: `VolcengineAdapterTest` **46 passed, 0 failed**; `mvn compile` passes;
  `typecheck` 0 errors on both frontends.

### 🔢 Version bump

- `pom.xml` project version → 3.2.0
- `frontend/package.json` + `package-lock.json`
- `frontend-v3/package.json` + `package-lock.json`
- `electron/package.json` (version + `code-craft-3.2.0.jar` reference)
- `electron/package-lock.json`
- `CodeCraftMcpServer.SERVER_VERSION`
- 8 technical doc headers (version + updated date), both README badges, 4 packaging command
  examples, FAQ version example

### ⬆️ Upgrade notes

- **Backend restart required** (`SseBatchUtil` / `ContextBuilder` / `DeepSeekConfig` /
  `CompactionService` / `DeepSeekServiceImpl` all changed);
- **Hard frontend refresh required** (`sse-client.ts` changed);
- **No database schema changes**, no data migration, in-place upgrade is safe;
- The new `deepseek.provider-max-context-tokens` key is **optional**: if omitted, every provider
  falls back to `max-context-tokens` (identical to 3.1.7 behavior).

---

## [3.1.7] - 2026-11-15

> **TTFT performance regression fix**: eliminates the root cause of "after enabling the
> balanced context mode, the first token in long sessions degrades from ≤10s to 20–30s".
> Also fixes the v3 frontend issue where some pages still showed "not logged in" after
> re-logging in, plus several bare `fetch` channels that had no 401 handling.
> This release **requires a backend restart and a hard frontend refresh**;
> no database changes, no data migration.
> ⚠️ **Behavior change**: under `balanced` / `compact`, the model no longer sees its own
> previous reasoning text within the current tool loop (`tool_calls` and tool results are
> still in context). If you need the strongest reasoning continuity, switch the context
> mode to `full`.

### 🔥 Fixed: cross-turn prefix cache total invalidation causing slow first token (P0, TTFT regression root cause)

- **Symptom**: after switching `context-mode` to `balanced`, time-to-first-token in long
  sessions rose from under 10 seconds to 20–30 seconds. In `llm_token_usage`, adjacent
  requests within the same `turn` hit 97%+ of the cache, but the **first request of each
  turn repeatedly reported `cache_hit_tokens = 0`**, with the miss volume roughly equal to
  everything produced by the previous turn's tool loop.
- **Root cause**: DeepSeek's context cache matches on **request prefix** — the current
  prompt must be a **true prefix** of some previously cached prompt. But an assistant
  message's `reasoning_content` was given **two different values** by two code paths:
  - the turn that generated it → `ReasoningPassback.putCurrentTurn()` with the
    **real reasoning chain unconditionally**;
  - the next turn, rebuilt from the DB → `putHistory(balanced)` with an **empty placeholder**.

  One message in two shapes → the next request is no longer a prefix extension of the
  previous one → everything from the divergence point onward is re-prefilled as "cache
  miss input". The longer the history and the larger the tool loop output, the more gets
  re-prefilled. The turns that hit 96%–99% instead of 0% are those where the model
  returned no reasoning (DB `reasoning` empty), so both paths happened to write an empty
  string.
- **Fix**: establish a single rule — **the same message must resolve to the same
  `reasoning_content` value in every request**:
  - `putCurrentTurn` gains a `ContextMode` parameter and shares the exact same decision as
    `putHistory` (`full` → real value; `balanced` / `compact` → empty placeholder);
  - new `ReasoningPassback.modeOf(apiRequest)` resolves the mode **actually in effect for
    this request** from the internal `_contextMode` field (priority: request param >
    `sys_config` > global config > default). One call site previously used the global
    config default, which differed from the request-effective value used when assembling
    history, producing a third shape;
  - all 5 `putCurrentTurn` call sites and 1 `putHistory` call site in
    `DeepSeekServiceImpl` now pass the request-effective mode; the old two-arg
    `putCurrentTurn` is marked `@Deprecated` (equals `full`, kept for existing tests and
    explicit full semantics).
- **How to verify**: group by `turn_id`, take `MIN(id)` as that turn's first request.
  Before the fix you will see `cache_hit_tokens = 0`; after the fix it should stay at 90%+.

### 🔥 Fixed: synchronous compaction blocking ahead of the first token (P0, compounding amplifier)

- **Symptom**: when the context length sits right around the compaction threshold, every
  request stalls for tens of seconds before being sent.
- **Root cause**: after `max-context-tokens` was lowered from 1M to 300k, the 0.85
  compaction threshold equals **255k tokens**; the **synchronous** compaction path in
  `ContextBuilder` had no debounce at all (`asyncPrecompress` has a 120s one, the
  synchronous path had none). So **every request of every turn** first blocked on an LLM
  call (`blockingChat`, up to 60s) to perform a compaction that yielded **negative** savings.
- **Fix**: `CompactionService.isRecentlyCompacted()` made public; the synchronous path now
  passes the same debounce check and skips compaction when one just happened, using the
  existing context directly. Both paths share the same interval constant so they cannot
  step on each other.

### 🐛 Fixed: v3 pages still showing "not logged in" after re-login (P1)

- **Symptom**: after a backend restart invalidated the token → redirect to login →
  successful re-login → entering the "Model Configuration" page, the list still said
  "Load failed: not logged in, please log in first", and only a manual "refresh" recovered
  it. The skills / MCP / scheduled tasks / files / databases / P2P / users / menu
  permission pages got stuck the same way.
- **Root cause**: each page's load gate is "list empty **and no error** → fetch", using
  `error` as an "already loaded" marker; but `App.vue` (the SPA root) never unmounts, so
  each page's `error` is a long-lived ref. A 401 wrote "not logged in / login expired" and
  **nothing cleared it after a successful re-login**, so the gate permanently skipped loading.
- **Fix**: `http-client` gains an `onLoginSuccess()` event (fires when a **non-empty token
  different from the previous one** arrives; re-writing the same token does not fire) and
  resets the 401 dedupe window on session switch. `App.vue` subscribes and clears the
  stale auth errors of 16 pages at once (**keeping list data** to avoid flashing an empty
  state), so the next page entry fetches automatically.

### 🐛 Fixed: bare fetch channels had no 401 exit (P2)

- Attachment upload (`/deepseek/upload`), supplementary request (`/deepseek/supplement`),
  file upload / cloud list / preview / download (`/files*`), and project raw file reads
  (`/project/raw`) use native `fetch` (mandatory for FormData and binary streams),
  bypassing the automatic 401 handling in `request` / `authFetch`. On token expiry they
  only reported "upload failed" / "file load failed (401)" — neither prompting for re-login
  nor redirecting to the login page.
- New `reportUnauthorizedOn401(response)` acts as the unified 401 exit for bare fetch
  channels (same behavior as inside `request`: clear token → notify → redirect to login),
  covering all 6 call sites.

### ✅ Tests

- `ReasoningPassbackTest`: 28 assertions → **36** (8 new), specifically locking down the
  cache-hit prerequisite "the same message must resolve identically on both the current-turn
  and history paths", plus `modeOf` resolution and its fallback.
- `mvn compile` / `mvn test-compile` pass; all 36 assertions green.

---

## [3.1.6] - 2026-11-15

> **Refactor review release**: three systematic review passes over the v3.1.5 Provider capability
> profile unification, fixing **18** leftover defects. All of them share one trait:
> **they compile fine, pass tests, and only surface for the user**.
> Six of them share a single root cause: **the same decision was implemented more than once**.
> This release **requires a backend restart**; no database changes, no data migration.

### 🔥 Fixed: systematic gap in the resolution entry point (P0, all 8 consumers affected)

- **Symptom**: when a Provider's `code` is named `volcengine-custom` / `deepseek-official`
  (platform name as prefix), a chain of failures follows: the adapter falls back to
  `DeepSeekClient` (chat returns 400), the auth header falls back to `Authorization+Bearer`
  (mimo / anthropic inevitably 401), pricing is classified as `TOKEN` (quota plans get fictitious
  amounts), and vision loses its model-level rules (images are **silently dropped** on text-only models).
- **Root cause**: 8 consumers each copy-pasted the same snippet
  `if (template == null) template = code;` + `findByTemplate(template)` —
  **all of them doing exact matching only**. The backend auto-fills `requestTemplate` with `code`
  on creation, so such names can never match.
- **Fix**: introduced `ProviderRegistry.resolveFor(template, code, baseUrl)` as the
  **single resolution entry point**, with priority:
  ① exact template → ② template prefix → ③ code prefix → ④ baseUrl host fallback.
  All 8 consumers now use it (`LLMClientManager` / `LLMWebClientManager` / `TokenUsageParser` /
  `ProviderCapabilityService` / `ProviderBalanceService` / two search clients /
  `DeepSeekServiceImpl`).

### 🔥 Fixed: display layer and execution layer "each computing it their own way" (P0, 3 places)

The UI says "balance is queryable / images are supported / files upload to cloud",
but clicking says otherwise — both sides look fine, they just compute different things:

| Capability | Display layer used | Execution layer used | Consequence |
|---|---|---|---|
| Balance | `profile.getBalance()` (name-first) | `balanceCandidateFor` (platform-order-first) | `template=deepseek` + Volc host: UI says DeepSeek, actually queries the **Volc account** |
| Vision | raw `config.getRequestTemplate()` | profile canonical name | `code=my-gateway` + Volc host: UI says images OK, request gets **blocked** |
| Files API | `resolveFor` (with prefix fallback) | `findByTemplate` (strict) | `deepseek-custom`: UI says **upload to cloud**, actually local-only |

- **Fix**: the display layer no longer computes on its own; it calls the execution layer's function.
  Files API deliberately **stays strict** — it decides whether files leave for a third-party cloud,
  so the bar must be higher: better to display "local only" (conservative but true)
  than to promise a data egress that never happens.

### 🔥 Fixed: `default ->` disguising "code not written yet" as a "normal conclusion" (2 places)

- **Symptom**: after adding a `SearchProvider` / `BalanceProvider` enum value, the UI showed
  "platform official API not yet judged" — no error, nothing that looks like a fault,
  so nobody investigates.
- **Fix**: removed `default`, made `case NONE` explicit, and added a trailing
  `throw IllegalStateException` carrying the exact enum name.
  A missed case turns from "silent degradation" into "immediate exception".
- **Alongside**: `FilesApiClientManager` / `LLMClientManager` switches never had `default`,
  so new enum values cause a **compile error**; `AdapterType` is an enum rather than a class-name
  string, so typos fail at compile time.

### 🔥 Fixed: frontend capability cache cross-talk + data loss on fallback

- **Cross-talk**: instance-level and template-level profiles shared one `Map`, with instance
  profiles indexed by both `code` and `template`. With several Providers under the same template,
  the `template` key was **overwritten by whichever instance was written last** — so creating a new
  Provider (which only has a template) showed **another instance's credential state**.
  Now split into two maps: instance-level indexed by `code` only, template-level by `template` only.
- **Data loss**: `refreshCapabilities` used `Promise.all`, so when an older backend lacked
  `/templates`, the **successful `/capabilities` payload was discarded too**.
  Now each request is tried independently.

### 🐛 Other fixes

- **`NullPointerException`**: the log-only branch `"custom".equalsIgnoreCase(template.trim())`
  in `LLMClientManager` **killed the entire chat pipeline** when `template` was null.
  Now it inspects the profile instead.
- **`Map.copyOf` loses insertion order**: `ModelCapabilityRules.configure` stored yml rules via
  `Map.copyOf`, which returns an unordered map, while `findVisionRule`'s prefix matching
  **depends on iteration order** (the code even documents "order must be preserved").
  Not yet triggered because no platform name is a prefix of another; changed to `LinkedHashMap`.
- **`matches()` case inconsistency**: `allNames()` lowercases, `matches()` did not. Aligned.
- **4 mismatches in the frontend local fallback** (which claimed to be "aligned line by line"):
  Volc missing key judged `off` (should be `warn`, otherwise users think search is unsupported),
  AK/SK used "either present" instead of "both present" (a lone AK showed queryable but always failed),
  identity checks were all exact matches (`volcengine-custom` missed the Volc rules →
  `v4-pro` shown as image-capable), and MiniMax ignored `searchApiKey`.
- **`searchHint` wording bug**: the `warn` branch unconditionally said
  "Base URL is not api.deepseek.com". Once Volc / Qwen / MiniMax missing-key cases also became
  `warn`, Volc users saw an unrelated DeepSeek explanation. Now each platform gets its own text.
- **Frontend `label` / `iconTone` ignored backend values**: the backend already returns
  `display.label` / `display.iconTone`, but the frontend used a local hardcoded map →
  new platforms showed the raw English template name with an empty color tone.
  Now "backend first, local fallback".

### 🛡️ Guards added to make "adding an adapter" easier

- **`stripImageDetail` / `blockFormat` are descriptive declarations**: these profile fields
  **do not drive runtime behavior** (actual conversion lives in each adapter). They were assigned
  11 times and read zero times — newcomers set them per the docs, assume it works, and get a 400 on
  image requests. The field comments now explain why, and a **bidirectional containment assertion**
  (`AdapterVisionMatrixTest.declaredVsActualStripDetail`) fails on any mismatch.
- **`matchesAnyPrefix` unifies prefix semantics**: frontend identity checks were all exact
  comparisons while the backend used `startsWith`. Now unified.

### 📚 Documentation

- `docs/LLM_PROVIDER_SYSTEM.md` gains **section 9.1-H "how many places to touch when adding a
  Provider"** (measured): platform only = **1 file**; plus search / balance = 4;
  a brand-new adapter = 2 more; **frontend is always 0**.
  Each step notes "what happens if you forget" (compile error / test failure / exception / silent degradation).
- `LLMClient` header: A5 now says "the resolution entry point must be unique", plus a new A6 row.
- `SearchTool` header: corrected the outdated frontend criterion location and added
  "two more places must change alongside".
- `ProviderRegistry`: added **responsibility-boundary warnings** to the 7 template-level helpers —
  they are exact-match (no fallback), production code must use `resolveFor`.

### ✅ Verification

```
mvn compile / test-compile          ✓
npm run typecheck                   ✓
npm run build                       ✓

ProviderRegistrySelfCheck          237
ProviderResolveConsistencyTest      67  ← new (incl. group F "display == execution", 19)
ProviderCapabilityServiceTest      132
AuthHeaderEquivalenceTest          107
AdapterVisionMatrixTest             55  ← +2 (cross-check guard)
BalanceDispatchEquivalenceTest      46
PricingModeGuardTest                27
TokenUsageMultiProtocolTest         40
DeepSeekToolsApiClientTest          26
SearchToolLogicTest                 16
──────────────────────────────────────
total                              753 assertions, 0 failed
```

---

## [3.1.5] - 2026-11-15

> **Architectural refactor**: consolidates "what capabilities does a Provider have" from
> **4 scattered copies** into a **single backend source of truth**, and fixes 3 bugs that had
> been silently in effect.
> This release **requires a backend restart**; no database changes, no data migration.

### 🔥 Fixed: vision interception completely ineffective for custom codes (P0, real bug)

- **Symptom**: after configuring Volcengine Ark as `code=huoshan` + `requestTemplate=volcengine`,
  switching the default model to `deepseek-v4-pro` / `v4-flash` (text-only) and then sending an
  image was **not intercepted** — the image was **silently dropped**, with no trace in the logs.
- **Root cause**: vision rules are registered by **platform name** (`deepseek` /
  `volcengine,ark,doubao` / `qwen,dashscope,tongyi`), but the interception point in
  `DeepSeekServiceImpl` passed the **user-defined `providerCode`**:
  `findVisionRule("huoshan")` matched neither exactly nor by prefix → returned `null`
  → fell through to the global `defaultAllowVision=true` → judged "supported" → allowed.
- **Fix**: changed to "**template first, code as fallback, strictest of both wins**".
  `requestTemplate` is the platform source of truth; `code` reflects what the interception point
  actually receives. Either one judging "unsupported" blocks the request — better to block once
  with a "switch model" hint than let an image be dropped without a word.

### 🔥 Fixed: quota-based Providers estimated with phantom costs (P0, real bug)

- **Symptom**: Volcengine Coding Plan (`/api/coding/v3`) bills by **request quota**, yet the cost
  dashboard computed amounts using DeepSeek's per-token price — measured: 267 requests /
  53.96M tokens were estimated at **¥7.595619** in costs that never occurred.
- **Root cause**: the billing model only knew "per token", with no concept of "quota / request
  count" — "price not configured" and "should not be priced per token" were conflated.
- **Fix**: introduced `PricingMode` (`TOKEN` / `QUOTA` / `FREE`):
  - `QUOTA` (Volcengine `/api/coding`, MiniMax Coding Plan) → **never estimates amounts**,
    showing only tokens and cache hit rate;
  - `FREE` (local Ollama) → no cost;
  - `TOKEN` → estimated by unit price.
  The guard **takes priority over the global fallback price**: the fallback means "estimate unknown
  models at this price", not "authorization to also price quota-based plans".

### 🔥 Fixed: 4 adapter drifts (alias configured → wrong protocol used)

- **Symptom**: with `template=xiaomi-mimo` / `minimax-cn` / `minimax-intl` / `minimax-global`,
  capabilities were judged by the profile (claiming vision + balance support) while **conversations
  ran the DeepSeek protocol**.
- **Root cause**: `ProviderRegistry` declared these aliases, but the `switch` in
  `LLMClientManager.createClient` only had `case "mimo"` / `case "minimax"`, so the aliases
  **fell into `default` and were treated as `DeepSeekClient`**. Compiled fine, tests passed —
  it only surfaced for the user.
- **Fix**: moved the **adapter type into the profile** (`ProviderProfile.adapterType`) and turned
  `createClient` into a table lookup — "alias" and "implementation" now share one source, so
  **this class of drift is structurally impossible**. The self-check item
  `A2 adapter drift count` went from 4 to **0**, plus new assertions that the 4 formerly-drifting
  aliases must resolve to the correct adapter.
  Also fixed an authentication-header bug for `xiaomi-mimo`: the old implementation gave it
  `Authorization: Bearer`, while MiMo requires `api-key: <raw key>`.

### ✨ Added: Provider capability endpoints (frontend demoted from "deriver" to "renderer")

| Endpoint | Purpose |
|----------|---------|
| `GET /api/llm-providers/capabilities` | Batch capabilities for all Providers (incl. **paired credential check**) |
| `GET /api/llm-providers/templates` | All built-in template profiles (create dropdown + credential-free preview) |
| `GET /api/llm-providers/{code}/capabilities` | Single Provider (precise down to "missing secretKey") |

- Returns `state` (`on` / `warn` / `off`) + `label` + `hint` + `platformSupported` + `missingKeys` + `pricingMode`.
- **Deliberately no admin check**: the payload contains no secret values (`missingKeys` only gives
  **field names**), and the chat page also needs it to decide "can this Provider accept images".
  With an admin check, non-admins would see "capability unknown" and fall back to guessing on the
  frontend — exactly the fourth copy this release eliminates.
- The 350-line derivation in `provider-capability.ts` (`VISION_TEMPLATES` + 5 regexes +
  `deriveCapabilities`) is demoted to an **offline fallback** (used only when the backend is
  unreachable), and `ProviderEditDrawer`'s `TEMPLATE_OPTIONS` now comes from `/templates` —
  **adding a template requires no frontend change**.

### ♻️ Refactor: capability rules from 4 copies → 1

| Capability | Previously scattered across | Now |
|------------|-----------------------------|-----|
| Vision | ① `ModelCapabilityConfig` code defaults ② `application.yml` `vision-rules` ③ `ModelCapabilityRules` if-chain ④ frontend `VISION_TEMPLATES` + `visionStateOf()` | `ProviderRegistry`'s `vision` (YAML demoted to **optional override**) |
| Files API | `FilesApiClientManager.createClient` switch | profile's `filesApi` |
| Web search | `SearchTool` if-priority chain + identity checks inside 3 ApiClients | profile's `search` |
| Balance | `ProviderBalanceService`'s 5 `isXxx` methods + baseUrl host guessing | profile's `balance` + `BALANCE_DETECTION_ORDER` |
| Adapter selection / auth headers | `LLMClientManager.createClient` switch + **two** switches in `LLMWebClientManager` | profile's `adapterType` + `auth` |

- **Two auth-header switches merged into one `auth` declaration**: previously "changed header name
  without the prefix" produced `x-api-key: Bearer sk-xxx` (an extra Bearer), and "changed prefix
  without the name" produced `Authorization: sk-xxx` (missing Bearer) — both look like 401 but
  reveal nothing about the cause. After merging, one declaration carries both fields, so a
  half-change is structurally impossible.
- One historical behavior deliberately preserved: `ollama` / `custom` with a null prefix **sends the
  raw key** (it does *not* skip authentication). The old comment said "skip the auth header", but
  the code actually sent the raw key — this release pins the **actual code behavior** and asserts it
  in `AuthHeaderEquivalenceTest`, preventing someone from "fixing a bug per the comment".

### 🧪 Tests

9 main-method tests added/updated, **681 assertions all green**:

| Test | Assertions |
|------|------------|
| `ProviderRegistrySelfCheck` | 237 |
| `ProviderCapabilityServiceTest` (new) | 129 |
| `AuthHeaderEquivalenceTest` (new) | 107 |
| `AdapterVisionMatrixTest` | 53 |
| `BalanceDispatchEquivalenceTest` (new) | 46 |
| `TokenUsageMultiProtocolTest` | 40 |
| `PricingModeGuardTest` (new) | 27 |
| `DeepSeekToolsApiClientTest` | 26 |
| `SearchToolLogicTest` | 16 |

`BalanceDispatchEquivalenceTest`'s "order traps" group preserves 6 counter-intuitive established
facts (e.g. `template=deepseek` + Volcengine domain → Volcengine balance), ensuring the migration
does not "helpfully optimize" anything.

### 📄 Documentation

- Rewrote the A/B/C/D checklists in `LLMClient`'s class header: A5 changed from "add a `case`" to
  "register a profile in `ProviderRegistry`", and group C from "copies must be kept in sync" to a
  "single source of truth" comparison table.
- Updated section 9.1 (new Provider SOP) of `docs/LLM_PROVIDER_SYSTEM.md` accordingly, explicitly
  noting: **do not** add a `case` to `createClient` and **do not** add auth-header branches to
  `LLMWebClientManager` — both are table-driven now, so additions take no effect and only split
  "declaration" from "behavior" again.

### ⚠️ Upgrade notes

- **Backend restart required**: `ProviderRegistry` is a pure static class; a running JVM will not
  reload it.
- Legacy copies in the old frontend (`frontend/`), such as `BALANCE_TEMPLATES`, are **marked
  deprecated** and were not refactored — the old frontend has no capability-endpoint consumer layer,
  so changes there would only create yet another copy destined to drift.

---

## [3.1.4] - 2026-11-14

> **Patch release for 3.1.3**, fixing a serious flaw where the previous version's fallback branch
> **was written but could never execute**. 3.1.3 claimed "Providers without Files API support
> (e.g. Volcengine Ark) can now upload images without touching any cloud", but because the preceding
> `getFirstProviderCode()` guess was never removed, the `client == null` branch **was dead code** —
> images pasted under Volcengine Ark were still silently uploaded to **DeepSeek's official cloud file
> library**. This release removes the "guess the Provider" pattern from all five entry points and
> fixes the balance display showing another Provider's numbers.
> Backend + frontend logic fixes only; **backend restart required**; no schema changes.

### 🔥 Image upload: the "guess the Provider" pattern is gone (P0, real bug)

- **Symptom**: with Volcengine Ark (`volcengine`) selected, a pasted image produced DB rows with
  `provider_code=deepseek`, `storage_type=cloud`, `file_id=file-api-xxx` — the image was sent to a
  platform's cloud file library that **the user never chose**, burning another vendor's quota and
  sending data off-device.
- **Actual root cause (the 3.1.3 hole)**: the fallback's **precondition** was left in place:

  ```java
  // 3.1.3 — the fallback was written, but unreachable
  String code = (providerCode == null || providerCode.isBlank())
          ? llmClientManager.getFirstProviderCode()   // ← guesses the lowest-id Provider (deepseek)
          : providerCode;
  FilesApiClient client = filesApiClientManager.resolveClientByCode(code);
  if (client == null) {                 // ← resolve("deepseek") is non-null, so this never runs
      return uploadLocalImage(...);
  }
  ```

  The frontend `uploadFileAsset()` **did not send `providerCode`** at the time, so the backend
  guessed `deepseek`, got a usable DeepSeek client, and the fallback stayed dead.
- **Principle**: **if the user did not choose, we must not choose for them**. Uploading an image
  ships a user file off the machine, so the rule must be stricter than for chat requests.
  - `upload`: no Provider specified → **store locally** (`storage_type=local`, `file_id=null`),
    never touching any cloud;
  - `uploadLocalBytes` (screenshot tool and other internal callers): same — no guessing;
  - Provider specified but without Files API support (e.g. Volcengine `volcengine`) → still local
    storage + base64 injection.
- **Three more hazards of the same kind fixed** (these are worse — guessing acts on account-level data):
  - `listCloudFiles`: cloud files are an **account-level view**; a wrong guess lists another vendor's
    files as your own. It now requires an explicit Provider and fails loudly instead of silently
    querying the wrong account;
  - `deleteCloudFile`: **deletion is irreversible**; a wrong guess deletes another vendor's files.
    Explicit Provider now required;
  - `supported()`: when the guess fell back to `deepseek`, the UI said "Files API supported" while
    the user was actually on Ark (unsupported) — this is exactly the source of "the UI says it can
    upload, but it cannot / it goes to the wrong platform". Now returns `supported=false` with
    `providerCode=null` when unspecified.
- **Frontend counterpart** (`frontend-v3/src/App.vue`):
  - new `chatUploadProviderCode`, which only takes "the Provider the user explicitly switched to"
    or "the Provider bound to the Agent" — **no `isDefault` / first-in-list fallback** (both Providers
    in this project have `is_default = 0`, so that fallback resolves to the lowest-id deepseek);
  - both paste (`source: 'paste'`) and upload (`source: 'upload'`) now send it;
  - cloud-file queries also pass the Provider explicitly, prompting "select a Provider first" otherwise.
- **How to verify**: after restart, paste an image and check that `file_asset` shows
  `storage_type=local` and `file_id=null`.

### 💰 Balance display: no more showing another Provider's numbers

- **Symptom**: after switching to Volcengine Ark, the UI still displayed **DeepSeek's** balance.
- **Two independent causes, both required**:
  1. **Ark's balance cannot be queried at all**: `huoshan` has an empty extension config
     (`extra_config={}`), while Ark balances come from the billing-center `QueryBalanceAcct`, which
     needs **account-level AccessKey/SecretKey with V4 signing** (a different credential set from the
     Ark API Key) → it always throws;
  2. **The frontend kept the stale value**: the old `catch` unconditionally "kept the last successful
     value", so switching Provider + a failed query left a number on screen that **belonged to a
     different Provider**.
- **Fix**: distinguish two cases —
  - same Provider fails (network blip / backend temporarily unavailable) → **keep the old value**,
    so the balance does not vanish;
  - **after switching Provider** and the query fails → **clear it**, never show another vendor's number.
- **Note**: this endpoint returns the **cash account balance**, not Coding Plan remaining quota;
  check the Volcengine console for plan usage. Without AK/SK the correct behaviour is an **empty
  display**, not an error toast.

### 🔧 Upgrade notes

- **Backend restart required** (config and logic changes); no schema changes, no migration.
- Desktop build must be re-packaged (the jar carries the new logic and the new `v3-static` frontend).
- Legacy rows: images previously pushed to DeepSeek's cloud (`file_asset` rows with
  `storage_type=cloud` and `provider_code=deepseek`) are not migrated automatically; delete them from
  the file page if unwanted.
- To see the Ark balance, configure the Provider's extension config with account-level
  `accessKey` / `secretKey`.

---

## [3.1.3] - 2026-11-14

> A vision-and-stability fix release. It removes three cases of **"the UI and the backend both say it
> is unsupported, when in fact it has been supported all along"** (Ark's `deepseek-v4.1-flash` is a
> native multimodal model, yet a blanket `deepseek` prefix rule blocked it), opens up the dead end
> where **a Provider without Files API support could not upload images at all**, and attacks the
> **two root causes of disconnects in long-context sessions**: a 120s response-header timeout that is
> too short, and a 1M context cap that meant compaction never triggered.
> Backend + both frontends + Electron changed; **backend restart required**; no schema changes.

### 🖼️ Vision capability: three misjudgements fixed (core)

- **Volcengine Ark (real bug, user-visible)**: the old rule `exclude-prefixes: ["deepseek"]` treated
  **every** `deepseek*` model as non-vision. But Ark's deepseek family has since forked — measured by
  posting an `image_url` block straight to `/api/coding/v3`:

  | Model | `prompt_tokens` | Verdict |
  |---|---|---|
  | `deepseek-v4.1-flash` | 35 → **224** (image really counted) | ✅ supported |
  | `deepseek-v4.1-flash-economy` | **218** (image really counted) | ✅ supported |
  | `deepseek-v4-pro` | only **86**; model says "no image provided" | ❌ text-only |
  | `deepseek-v4-flash` | image silently dropped | ❌ text-only |

  Now expressed as "version include + text-only-branch exclude":
  `include: ["vision","-vl","vlm","v4.1"]`, `exclude: ["v4-pro","v4-flash"]`.
  ⚠️ `excludeKeywords` **takes precedence over** `includeKeywords`, and `v4.1-flash` does not contain
  the contiguous substring `v4-flash`, so the economy variant is not caught by the exclusion.
- **Qwen**: the old rule "`qwen-plus` / `qwen-max` are always text-only" is obsolete — Bailian's docs
  explicitly list "`qwen3.7-plus` (**supports image understanding**), `qwen3.6-plus` (**supports image
  understanding**)" as recommended models. Added the `plus` keyword; `qwen-max` differs per generation,
  so **no confirmation means no allowance** — better than "the UI says it can send images while the
  image is actually discarded".
- **Xiaomi MiMo**: added the `omni` keyword (the omni series was previously misjudged as text-only).
- **Front and back defences kept in sync**: `ModelCapabilityConfig` (backend gate, throwing
  `IllegalStateException` from `DeepSeekServiceImpl`) and
  `frontend-v3/src/utils/provider-capability.ts` (three-state UI badge) must stay aligned row by row.
  Changing only one side yields "UI says images are allowed, backend rejects them" or the reverse.
  Both sides were updated here.

### 📤 Image upload: no longer a dead end for Providers without Files API

- **Background**: both `FileAssetService.upload` and `uploadLocalBytes` **threw** when
  `FilesApiClientManager` returned `null` ("current Provider does not support Files API, cannot upload").
  Files API is only adapted for `deepseek` and `anthropic` — so with **Volcengine Ark** (`volcengine`)
  or any third-party compatible gateway, **images could not be uploaded at all**, making the
  multimodal capability purely nominal.
- **Fix**: added `uploadLocalImage`; both upload entry points now degrade to **local-only storage**
  (`storage_type=local`, `file_id=null`) when `client == null`, and **do not upload the user's images to
  any platform's cloud file library**. At injection time, the `supportsFiles=false` branch of
  `FileVisionService.buildFileBlocks` reads the local copy and converts it to a base64 `image_url`
  block (reusing the existing 32MB total cap and block cache).
- **Deletion is safe**: `delete()` already branches on `isLocalStorage`, so local assets skip the
  remote call and never leave orphaned cloud files behind.
- **`uploadLocalBytes` reworked the same way**: `remote` is now nullable, and the compensating delete,
  `storageType` decision, and logging all branch on whether a cloud upload actually happened
  (internal entry points such as the screenshot tool benefit as well).

### ⏱️ Long-context disconnect fixes (two root causes)

- **Root cause 1: `responseTimeout` of 120s is too short** (`LLMWebClientManager`). This parameter
  governs **"request sent → response headers received"**, not the overall stream duration. At
  100k–500k tokens of context, a shared plan pool (e.g. Ark Coding Plan) routinely needs more than
  two minutes just for prefill + queueing, so Netty drops the connection and the UI shows an
  inexplicable disconnect (logs usually carry `PrematureCloseException` / `ReadTimeout`). Raised to
  **300s**, aligned with `AbstractLLMClient.DEFAULT_STREAM_TIMEOUT`; once headers arrive the
  business-layer stream timeout takes over.
- **Root cause 2: `max-context-tokens: 1000000` meant compaction never triggered**. The compaction
  thresholds are percentages of this value (`0.7` / `0.85` / `0.95`), so 1M means **warning only at
  700k tokens and compaction only at 850k**. The practical effect: context grows unbounded, compaction
  never runs, and eventually every request uploads several MB of JSON and disconnects every time.
  Changed to **300000** (≈210k warning / 255k compaction / 285k drop), matching what a mainstream
  coding agent can actually carry in one request. ⚠️ This is "the **stable ceiling**", not the model's
  context window.

### 🔧 Upgrade notes

- **Backend restart required** (config and constant changes); no schema changes, no migration.
- Desktop build must be re-packaged (the jar carries the new logic).
- If you previously switched to another Provider because image upload failed, you can move back to
  Volcengine Ark and send images normally after this upgrade.
- For long-context usage, verify in a **new conversation**: an existing oversized context does not
  shrink automatically just because the ceiling was lowered.

---

## [3.1.2] - 2026-11-14

> The second cost-governance release. The previous version made cost *visible*; this one acts on the numbers.
> Real usage data pinned down two sources of **pure waste**: **a wrong compaction estimate that rewrote the
> prefix on every turn** (cache invalidated over and over), and **unbounded tool-result size** (30k-char cap,
> plus retroactive rewriting while assembling history).
> Backend-only changes; a **backend restart is required** and desktop packages must be rebuilt. No DB migration.

### 🔥 Cache-invalidation root cause (P0)

- **Context**: measured 6 turns / 777 requests, 115.8M input tokens, ¥5.62 total, 97.87% reported hit rate —
  yet **9 of 15 compactions caused a full cache miss**, roughly 1.3M miss tokens (≈¥1.3) of pure waste.
- **Root cause**: the async pre-compaction estimate **summed raw DB rows and ignored already-stored compaction
  records**. Compaction does not delete the originals, so the estimate only grew (measured ratio ≈ 1.65,
  permanently above the 0.60 threshold) and fired after *every* request; `replaceWithCompaction` then swapped
  `messages[1..N]` wholesale, changing the prefix and invalidating the whole cache.
- **Fix**: the estimate now runs as "apply compaction records → build API messages → estimate", matching the
  real request (ratio dropped from 1.65 to 0.05).
- **Four hard constraints that came with it**:
  - A TOOL message's API `content` comes from its `reasoning` field (tool results live there) and is
    **not affected by `stripHistoryReasoning`** — stripping it as a reasoning chain badly underestimates context;
  - the list passed to `compact()` must be **row-for-row aligned** with the internally rebuilt list, otherwise it
    compacts the wrong range;
  - skip compaction when the gain is not positive (summary ≥ original) — no DB write, no prefix change;
  - a **120-second minimum interval** between compactions, so at least a few turns can hit the cache.
- **Verified by** `CompactionEstimateTest` (25 assertions), including a reproduction of the "ratio always above
  threshold" behaviour using the real data shape.

### 📉 Tool-result size budget (P1)

- **Context**: 1,624 tool results totalling 4.66M characters — the dominant source of context growth. The old
  implementation capped a single result at 30k characters, and the threshold existed **twice** (`ToolExecutor`
  and `ContextBuilder`); once those drift you get "shape A in the DB, shape B sent to the model".
- **Single source of truth**: new `util/ToolResultBudget` + `tool.result-budget.*` config with **per-tool budgets**
  (`file_explorer` / `web_fetch` / `browser` 16000 chars; `command` / `web_search` / `execute_sql` /
  `http_request` 10000; everything else 12000; `<= 0` means unlimited). The split follows **information density**:
  logs are ~90% noise, source code is essential — one ruler for both gets both wrong.
- **Applied once, before writing**: called from `ToolExecutor#buildToolMessages`, so the DB row and the LLM request
  carry the **same** text. The over-budget fallback in `ContextBuilder` reuses the same instance and only touches
  legacy over-budget rows once, never rewriting twice.
- **Idempotent**: truncated text carries a `…[CC-TRUNC]` marker and content already containing it is returned
  unchanged — the precondition for a prompt cache that keeps hitting.
- **Retrieval guide included**: the truncation point tells the model **how to get the omitted part**
  (`start_line`/`end_line` for `file_explorer`, `action=logs` for `command`, `WHERE`/`LIMIT` for `execute_sql`).
  Silently dropping half the output makes the model conclude from partial data or re-run the same tool, which is
  more expensive than not truncating at all.
- **Kill switch**: `tool.result-budget.enabled: false` reverts everything.

### 🔍 grep output: bug fix + window merging

- **Line-number bug (real bug)**: the old implementation wrote **the same line number for every context row**
  (`lineNum - size` / `lineNum + 1`), producing output like "5 - A / 5 - B / 5 - C". The model would read the
  wrong lines, while the output *looked* like duplicated content and hid the real cause. Now each row carries its
  own incrementing line number.
- **Overlapping windows merged**: every hit carries `context_lines` rows of context, and with dense matches the
  windows overlap heavily — the same line printed 2~5 times. Measured: `file_explorer` results are 68% of all
  tool output, of which grep accounts for **286 results / 1.49M characters**, over half of it window overlap.
  Hits are now grouped per file and de-duplicated through a "line number → text" map, with `...` marking gaps.
- **Why this is the better lever**: it halves the result **at the source** and **loses nothing** (the removed
  rows were duplicates), so it does **not** increase the number of turns.

### 📊 Expected impact and how to observe it

- Tool-result size: the new budget saves ~**284k characters (6%)** on existing data; freshly produced grep
  results drop another **30~50%** thanks to window merging — roughly **10~15%** of context input overall.
- More important is that the bleeding **stops**: compaction no longer fires every turn and the cache returns to a
  steady hit pattern.
- Observe: watch `cache_miss_tokens` on the cost dashboard drop from "tens of thousands per request" to
  "hundreds / low thousands"; a log line `工具结果超预算已裁剪: tool=...` means the budget is active.
- **Verified by** new `ToolResultBudgetTest` (34 assertions) and `GrepMergeTest` (20 assertions), covering
  idempotency, per-tool budgets, retrieval guides, line-number correctness and window-merge boundaries.

### 🔧 Upgrade notes

- **Restart the backend** (new config keys and a new bean); no database changes, no migration.
- Desktop packages must be rebuilt (the jar carries the new logic).

---

## [3.1.1] - 2026-11-14

> The metering-and-discoverability release. Cost visibility grows from "DeepSeek only" to **every provider**
> (three usage protocols, each enabled per provider), and any model without a configured unit price is
> **never estimated** (the UI shows "—" instead of a wrong ¥0). It also ships an A/B/C/D adaptation checklist
> for adding a provider, so that **silent missing features** ("chat works, but costs are blank / images 400 /
> the balance button is greyed out") get caught before merge. File paths and URLs in chat are now
> **clickable**, and both the file tree and the Git panel gained a search box.
> Backend + both frontends + Electron are changed; a **backend restart is required**, and desktop packages
> must be rebuilt (two new system-open IPC channels).

### 💱 Multi-provider usage collection and pricing (core)

- **Background**: the v3.0.9 cost dashboard was only really usable with DeepSeek — other providers' streaming
  responses carry no usage at all, so "cost visibility" was blank exactly where it matters most (third-party
  models that bill per token and cost more). The root cause is **protocol differences**: some return usage in a
  single frame, some require an opt-in flag in the request, and some split input and output across two frames.
- **Protocol dispatch**: `LLMClient` gained `getUsageProtocol()` (`openai` / `anthropic` / `ollama`) and
  `getRequestHeaders()`; `AbstractLLMClient` gained `requiresStreamUsageOption()` + `buildIncludeUsageOption()`;
  `TokenUsageParser` was rewritten around `parseFrame(previous, sseData, protocol)` with **cross-frame merging**
  (returning a `UsageSnapshot` with new `cacheCreationTokens` and `protocol` fields).
- **Measured behaviour per provider**:
  - DeepSeek: returns usage by default (`prompt_cache_hit_tokens` / `prompt_cache_miss_tokens`), unchanged;
  - OpenAI official (the `gpt` template): already sent `stream_options.include_usage`; now routed through the
    shared hook instead of being reassembled inside the adapter;
  - Qwen / Bailian, Volcengine Ark, MiniMax, MiMo: **none of them return usage by default** — all four now
    explicitly enable `stream_options.include_usage`;
  - Anthropic: a completely different shape (`message_start` carries only the input side, `message_delta` the
    output side), handled by cross-frame merging under the `anthropic` protocol;
  - Ollama: the NDJSON trailer with `done=true` carries `prompt_eval_count` / `eval_count`, handled by the
    `ollama` protocol;
  - The generic `openai` template (third-party gateways / vLLM): **deliberately does not send** `stream_options`
    — gateways that strictly reject unknown fields answer 400, and the price of that is no usage for most of
    them. **Better to have no number than to break the main path.**
- **Pricing policy (behaviour change, important)**: a model without an entry in `llm.pricing.models` is
  **never estimated**; there is no fallback to a default price. The previous implementation billed GPT / Claude
  at DeepSeek's rates, and **a wrong cost is more dangerous than no cost** — it makes switching models look cheap.
  - `TokenPricingConfig.resolve()` returns `null` when nothing matches; `PriceItem` gained `cacheWriteInput`
    (Anthropic cache writes).
  - `LlmTokenUsage.costEstimate` is now a nullable `Double`; the three aggregate VOs gained `pricedRequestCount`
    and `TokenUsageSummaryVO` gained `breakdownAvailable`; the Mapper aggregate SQL now includes
    `COUNT(cost_estimate)`.
  - Frontends gained `isCostAvailable()`: with no pricing the money segment is not rendered at all (shows "—"),
    and the three-part cost breakdown bar hides itself based on `breakdownAvailable`.
- **Anthropic semantics fixed**: `input_tokens` **excludes** cache reads and writes, so total input =
  `input_tokens` + `cache_read` + `cache_creation`; cache writes are priced separately via `cache-write-input`.
  Also added the missing `anthropic-version` request header on the main path (its absence is an immediate 400).
- **Collection gap closed**: the **plain chat path with no tool calls** had no usage collection at all (only the
  tool loop was recording); it now collects usage and persists it in `doFinally`.
- **Verified**: new `TokenUsageMultiProtocolTest` (40 assertions) covering frame parsing for all three protocols,
  cross-frame merging, cache-field semantics, and the null-price return.

### 📘 Provider adaptation checklist (maintainability)

- **Background**: adding a provider touches a dozen scattered places, and the worst part is that **omissions do
  not raise errors** — chat works, but the cost dashboard is blank, images 400, the balance button is greyed out,
  and search silently falls back to Bing. These never show up during development, only for users.
- **The `LLMClient` class header is now the single entry point**, grouped by consequence: A must-write (it simply
  will not run without it), B capability switches (no error, just silent missing features), C scattered points
  (the real code lives in four other classes), D frontend and tests (whether the user can see the capability).
- **`AbstractLLMClient` class header** gained a hook table (default / when to override / what breaks if missed)
  plus a current-state matrix of 9 adapters × 6 hooks.
- **`LLMClientManager.createClient`** gained a "three things when registering" note (case branch, a row in the
  selection table that spells out "do not use for", and the frontend dropdown).
- **Back-references at the scattered points**: `FilesApiClientManager` (B6 file upload), `SearchTool` (B7 web
  search), `ProviderBalanceService` (B8 balance query) and `ModelCapabilityRules` (B5 vision / B9 output cap)
  now name their checklist item in their own class header.
- **Frontend**: `provider-capability.ts` lists the "5 places to sync" in its header; the template dropdown in
  `ProviderEditDrawer.vue` gained the previously missing **MiMo**.
- **Docs**: section 9.1 of `docs/LLM_PROVIDER_SYSTEM(_EN).md` was rewritten as a full SOP with a 9-item
  pre-commit checklist. **When comments and docs disagree, the code wins** — comments sit in front of whoever
  changes the code, docs do not.

### 🔍 File search and click-through paths

- **New backend endpoint `GET /api/project/search`** (`root` / `keyword` / `limit`): case-insensitive match on
  file name or relative path, ordered by four tiers (exact name > name prefix > name contains > path contains),
  ties broken by shorter path first; reuses the existing exclusion rules (`node_modules` / `target` / `.git` /
  static-asset prefixes); scans at most 50,000 files, returns 100 by default (300 max), truncates keywords
  beyond 200 characters.
- **Both frontends' file trees gained a search box**: v3 uses a 250 ms debounce, a monotonically increasing
  request id to drop stale responses, and Esc to clear; results show "file name + containing directory", and
  clicking **leaves search mode before opening** (otherwise the search list keeps covering the tree, which reads
  as "clicking does nothing"). The classic frontend searches the whole project through the backend and reuses the
  existing `openLocalFileTab` path.
- **Why not filter client-side**: the v3 tree loads lazily per directory and the classic tree caps depth at 10
  levels, so a local filter necessarily misses deep files — "sometimes it finds it, sometimes it doesn't", which
  is worse than not finding it at all.
- **The Git panel filters locally**: change lists are usually a few dozen entries, so there is no request to
  make, and it must not alter the "stage all / unstage all" semantics (an `N/M` counter distinguishes
  "working tree clean" from "no matches").
- **Clickable paths**: `utils/file-path.ts` in v3 was rewritten as a **three-stage resolver** — absolute paths
  are read directly → `/project/resolve` suffix matching (tolerating a path fragment from the LLM) → a
  `/project/search` fallback by file name; it strips `:12` line suffixes, wrapping quotes / backticks /
  angle brackets, `.../` and `…/` elisions, and `file://`.
- **Markdown rendering**: `renderFileList` turns lines that *look like* paths into `data-cc-path` links
  (explanatory prose inside a list is not linked, so clicks never land on a non-existent file); http(s) URLs
  inside inline code are restored as external links.
- **Two new Electron IPC channels**: `shell:openPath` / `shell:showItemInFolder`; the main process verifies the
  path is an **existing absolute path** and `shell.openPath` must return an empty string to count as success.
  The renderer gained `utils/shell.ts`, `CodeEditor` gained a named `actions` slot, and the file view exposes
  "open with default app" and "reveal in folder" (with a toast on failure).
  **Security boundary**: these paths come from LLM output, so `shell.openPath` must not be treated as a
  universal opener.
- **Verified**: new `ProjectSearchTest` (15 assertions) covering the four ranking tiers, casing, three exclusion
  categories, empty / null / missing root, and limit clamping.

### 🎨 Cost dashboard discoverability and theming

- **The classic menu was unreachable (bug)**: `sys_menu` id=19 was inserted with `menu_type='SETTING'`, while the
  classic sidebar only queries `LINK / AI / TOOL / SYSTEM / MANAGE` — the page and route existed, but the group
  never rendered. `schema.sql` now uses `SYSTEM`, plus an **idempotent migration UPDATE** (guarded by
  `name='成本看板'` so it never overwrites a manual adjustment or a reused id); the classic `Layout.vue` `iconMap`
  gained `BarChartOutlined`.
- **Broken colours in dark mode / with a background image (bug)**: both pages referenced **variables that do not
  exist** (`--bg-1` / `--bg-2` / `--primary`), so they always fell back to hard-coded colours. v3 now uses
  `--card` / `--bg-sub` / `--card-2` / `--border-strong` / `--accent` / `--ok` / `--warn` / `--danger` with the
  standard `.cc-page-scroll → .cc-page-inner → .cc-page-head` skeleton; the classic page uses
  `--bg-card` / `--bg-hover` / `--text-*` / `--border` / `--accent` and adds frosted-glass plus dark-mode
  overrides under `html.has-app-bg`.
- v3 gained an `i-chart` icon, and the cost dashboard menu icon changed from `i-log` to `i-chart` (a log icon was
  semantically wrong).

### 🧹 Composer status line re-layout (UX change)

- Classic chat composer: balance / context / session usage moved out of the footer into a **dedicated line above
  the input box** — previously they shared a `flex-wrap: nowrap` row with five other controls (send, attach, …)
  and got squeezed as soon as the window narrowed.
- Both frontends now use the same order: "**context → balance → spend ¥x · N tokens → cache x%**", 11 px,
  dot-separated, values bolded.
- The wording changed from "session" to "**spend**": session is a scope, spend is an amount, and the former reads
  like a count of sessions.
- The balance label still varies per provider (quota / balance) so quota-based providers such as MiniMax are not
  mislabelled.
- Removed three dead style blocks: `.balance-chip` / `.context-tokens` / `.session-usage`.

### ✅ Verification

- Backend `mvn -q compile -DskipTests` passes.
- v3 `npx vue-tsc --noEmit -p tsconfig.app.json` reports zero errors; `npm run build` passes.
- Classic typecheck shows no new errors; `npm run build` passes.
- Unit tests: `TokenUsageMultiProtocolTest` 40/40, `ProjectSearchTest` 15/15.

### 📚 Docs and version numbers

- Version synced: `pom.xml` (artifact `code-craft-3.1.1.jar`), classic/v3 `package.json` + lock, Electron
  `version` and the `extraResources` jar path, and the MCP handshake version `CodeCraftMcpServer.SERVER_VERSION`.
- `ARCHITECTURE(_EN)` item 15 was extended to cover "three usage protocols + never estimate without a price";
  section 9.1 of `LLM_PROVIDER_SYSTEM(_EN)` was rewritten as the full provider SOP.
- Version headers of 8 deep-dive docs, the build command samples in `DEV_QUICKREF` / `RELEASE_CHECKLIST(_EN)`,
  the FAQ version sample and the `README(_EN)` badge — all unified to v3.1.1.
- Also cleaned up 73 / 66 duplicated BOMs accumulated at the head of `ARCHITECTURE(_EN).md` (editing residue that
  does not affect rendering but pollutes diffs).

### ⬆️ Upgrade notes

- **Backend restart required**: new `/api/project/search` endpoint plus changed cost-collection and pricing logic.
- **Desktop packages must be rebuilt / reinstalled**: two new system-open IPC channels (on old builds the buttons
  hide themselves instead of erroring).
- **Money display changes (expected)**: only DeepSeek ships with built-in prices. With GPT / Claude / Qwen / Ark /
  MiniMax the chat page and the dashboard show "—" **by design** (not a collection failure). To see amounts, fill
  in the real prices under `application.yml → llm.pricing.models` following the commented template; **do not** add
  a `default` fallback price just to make numbers appear.
- **No manual DB migration**: the cost-dashboard menu type is fixed by the idempotent `schema.sql` UPDATE that runs
  at startup.
- No breaking configuration changes.

---

## [3.1.0] - 2026-11-14

> The cost-visibility release. v3.0.9 made cost **reviewable after the fact**; this version makes it
> **visible while you work** — every AI reply now shows the cost / cache-hit rate / tokens of that single
> turn, and the composer footer shows the running total for the whole conversation. Backed by a `turn_id`
> roll-up in the backend, cascade cleanup of cost records when a conversation is deleted, and moving the
> "context mode" entry point out of Settings into the chat model picker.
> Backend + both frontends are changed; a **backend restart is required** (new `turn_id` column and
> `/api/token-usage/turns` endpoint), and desktop packages must be rebuilt.

### 💰 Per-turn cost display (new)

- **Background**: the v3.0.9 cost dashboard is "look it up afterwards" — you cannot see what the current turn
  is costing while chatting, so there is no way to economise as you go. Worse, the tool loop splits **one
  question** into several API requests (auto-retry after a failed compile, multi-step file edits commonly take
  5–10), so recording by `iteration` alone gives you a pile of fragments instead of the "what did this turn cost"
  figure a user actually thinks in.
- **Roll-up semantics**: each question generates a `turnId` on the frontend (the same id already used for code
  snapshots and for the delete-range of "regenerate"), sent as `ChatRequest.turnId` → stored in
  `llm_token_usage.turn_id` → aggregated across the tool loop's multiple requests.
  **Legacy rows are excluded**: records from v3.0.9 and earlier have no `turn_id`, and forcing them into a turn
  would inflate that turn's cost, so they only count toward conversation/time-level totals.
- **Backend**:
  - `schema.sql`: `llm_token_usage` gains `turn_id VARCHAR(64)` and `idx_usage_turn (conversation_id, turn_id)`,
    plus two migration statements (H2 `ADD COLUMN IF NOT EXISTS` and a MySQL fallback) so old databases upgrade
    automatically without manual DDL.
  - `LlmTokenUsageMapper`: new `summarizeByTurn` (`GROUP BY turn_id`, `ORDER BY MIN(id)` to keep chronological
    order), `deleteByConversationId`, and `insertWithoutTurn`.
  - `TokenUsageParser.toEntity()` takes a new `turnId` parameter; `DeepSeekServiceImpl.persistTokenUsageSafely()`
    reads it from `apiRequest._turnId` (the same source as snapshots/regenerate), and a startup probe ensures the
    `turn_id` column exists.
  - **Degradation path**: if the insert with `turn_id` fails, the record is written without that column instead —
    on an un-migrated old database we would rather lose per-turn display than silently lose the whole cost ledger.
  - New `TokenUsageTurnVO` + `TokenUsageService.turnUsage()` (computes `cacheHitRate`) +
    `GET /api/token-usage/turns?conversationId=`.
- **Frontend (both editions: `frontend/`, `frontend-v3/`)**:
  - Every AI reply shows, **always visible** (not on hover), `this turn ¥x · cache x% · x tokens`; a round badge
    appears when the tool loop issued multiple requests (hover explains "N requests merged into this turn").
    Hiding it behind hover was rejected on purpose — cost only gets optimised when it is seen.
  - The composer footer gains `conversation ¥x · cache x% · x tokens`, sitting next to the existing
    "context X" but **semantically different**: one is "what this conversation has burned in total", the other is
    "how much this screen will send".
  - Layout keeps usage on the left and action buttons on the right: hover-in buttons only eat empty space to the
    right instead of shoving the numbers around; a `min-height` reserves the row so message height does not jump.
  - `App.vue` owns fetching and distribution (`sessionUsageMap` / `turnUsageMap`), refreshed after loading history
    and after every turn; caches are cleared/migrated when a conversation is deleted or a draft becomes real, so
    numbers are never attributed to the wrong conversation.
  - When no `turnId` matches, the whole usage block is omitted (rather than showing `¥0`), so no fake numbers.
- **Write-timing handling**: the backend persists usage in the Flux `doFinally`, which can land after the frontend
  receives `done` → fetch immediately **and** re-fetch once after 800 ms; the re-fetch only fires when the turn
  still has no data, so it costs no extra requests in the normal case.

### 🗑️ Cascade cleanup of cost records on conversation delete (behaviour change)

- **Background**: the cost dashboard groups by conversation, and the original "no foreign key — keep historical
  bills after a conversation is deleted" design was meant for long-term accounting. In practice it left
  `conversation#N` ghost rows in the dashboard: unclickable (the conversation is gone) and impossible to identify.
- **Change**: `ConversationServiceImpl.deleteConversation()` now calls `deleteByConversationId()` explicitly
  (in its own try/catch — cleanup failure does not block the deletion itself); `SystemController`'s
  "reset all data" table list now includes `llm_token_usage`.
- **Impact**: deleting a conversation also deletes its cost detail, and cross-conversation time/model totals no
  longer include it. Export first if you need long-term cost auditing.

### ⚙️ Context-mode entry point consolidated (UX adjustment)

- Settings no longer shows the "local preference → context mode" block — it wrote the very same
  `settingsStore.contextMode` as the chat model picker, so two entry points looked like per-page settings while
  actually overwriting each other.
- The single entry point is now the chat "model picker" modal (`ChatModelPicker.vue`); the three modes
  `full` / `balanced` / `compact` stay in sync with the backend `ContextMode` enum, and the "⚡ compact" badge in
  the chat footer is unchanged.

### ✅ Verification

- Backend: `mvn -q compile -DskipTests` passes.
- v3: `npx vue-tsc --noEmit -p tsconfig.app.json` reports zero errors; the classic frontend has no new type errors.
- `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` verified on H2; the dev database confirms the `turn_id` column exists.

### 📚 Documentation and version numbers

- Version bumped in: `pom.xml` (artifact `code-craft-3.1.0.jar`), classic/v3 `package.json` + lock,
  Electron `version` and the `extraResources` jar path, and the MCP handshake version
  `CodeCraftMcpServer.SERVER_VERSION`.
- Docs: README(_EN) badge; a new "per-turn cost roll-up" convention in ARCHITECTURE(_EN); version headers in
  TOOL_SYSTEM(_EN) / DEEPSEEK_SERVICE_IMPL(_EN) / LLM_PROVIDER_SYSTEM(_EN); build command samples in
  DEV_QUICKREF / RELEASE_CHECKLIST(_EN); the FAQ version sample — all unified to v3.1.0.

### ⬆️ Upgrade notes

- **Backend restart required**: the `turn_id` column is added automatically at startup on old databases
  (if that fails, per-turn display degrades but conversations keep working).
- **Desktop packages must be rebuilt / reinstalled**: the embedded jar has changed (new endpoint and DDL).
- **Existing conversations**: cost rows from v3.0.9 and earlier have no `turn_id`, so older messages show no
  per-turn usage, though the conversation-level total in the composer footer still includes them.
- No configuration changes; `application.yml` needs no migration.

---

## [3.0.9] - 2026-11-13 (rebuilt on 2026-11-14)

> A dual-track release: cost governance + long-task experience. Four cost/context measures (three-tier context modes,
> thinking-level normalization, configurable capability declarations, token cost dashboard) + one architectural change to
> the execution model (long-running commands are backgrounded instead of being killed on timeout) + a real PTY terminal
> (Electron goes from "simulated terminal" to a genuine PTY) + two user-visible fixes (downloads could not be cancelled,
> v3 login state going stale) + tool-definition slimming.
> Backend + both frontends + Electron are all changed; a **backend restart is required**, and desktop packages must be
> rebuilt (a new `node-pty` native dependency is involved).
>
> ⚠️ **Rebuilt on 2026-11-14**: fixes the **thinking-mode 400 regression** introduced by this very release
> (`The reasoning_content in the thinking mode must be passed back to the API.`) — under any context mode
> (full / balanced / compact) the follow-up request failed as soon as a tool call was issued, and starting a new
> conversation did not help; see the hotfix section below. Installers have been rebuilt from the fixed code;
> **the version number stays 3.0.9** — please grab the latest assets on this page.

### 🐛 Hotfix: missing reasoning_content in thinking mode caused 400

- **Symptom**: since v3.0.9, in DeepSeek thinking mode, once the model issues a tool call (`tool_calls`),
  the follow-up request returns 400: `The reasoning_content in the thinking mode must be passed back to the API.`
  Switching to full / compact mode or creating a new conversation made no difference.
- **Root cause (three layers, which explains why switching modes / UIs / conversations / thinking toggles all failed)**:
  1. **Wrong assumption**: v3.0.9 concluded from "this field is Beta and only used for Chat Prefix Completion"
     that "normal multi-turn calls need not pass it back", so `balanced` mode **omitted the field entirely**.
     But DeepSeek **strictly validates** it: any assistant message missing `reasoning_content` triggers 400 —
     **regardless of the thinking toggle**, because the model itself is a reasoning model.
  2. **Logic bug**: the original condition was `reasoning != null && !reasoning.isEmpty() && !strip` (an **AND** chain),
     so even in `full` mode the field was skipped whenever a turn produced no reasoning content
     (models often return a bare `tool_call` late in long tool chains) → still 400.
     `compact` mode was worse: it unconditionally did `remove("reasoning_content")` → guaranteed recurrence.
  3. **Thinking-disabled always broke**: with thinking off, the model produces no reasoning at all, so the field
     is always empty. v3.0.8 survived only because it echoed historical reasoning back; once v3.0.9 stripped that,
     it broke — and a new conversation has no history to echo, so all four combinations
     (new/old conversation × thinking on/off × any mode) failed.
- **Fix (key insight: the field must exist; only its value is optimizable)**:
  - New `util/ReasoningPassback` centralizes the rule: **always send the field**, decide only its value —
    real reasoning for the current tool-loop turn (keeps the chain of thought continuous),
    and for history: real value (`full`) or an empty-string placeholder (`balanced` / `compact`).
  - Verified consistent with mainstream implementations: **an empty string passes validation** and costs
    only 3–5 tokens — three orders of magnitude cheaper than echoing the whole reasoning chain.
  - `ContextBuilder` history assembly and `compactHistoryMessages` now blank the value instead of deleting the field.
  - 6 call sites in `DeepSeekServiceImpl` and 1 in `AgentForkManager` now go through `ReasoningPassback`.
  - **Send-exit padding (the part that actually took effect)**: `LLMClient` gains
    `ensureReasoningContent(requestBody)`, implemented by `AbstractLLMClient` as "pad with an empty string
    according to Provider capability, copy-on-write, never overwriting a real value". Enabled for DeepSeek /
    MiniMax / Qwen / Volcengine / MiMo; OpenAI official / Anthropic / Ollama are left untouched.
    > ⚠️ Pitfall: both the main path and the tool-loop continuation send with
    > `webClient.post().bodyValue(requestBody)` **directly**, **bypassing** `buildRequestBody` / `streamChat`.
    > Hooking the padding only in the client base class has no effect — it must be called explicitly at the two
    > real send points in `DeepSeekServiceImpl` (no-tools path + tool-loop `handleStreamingPhase`).
  - `ContextBuilder` also performs a final sweep before returning, so compaction / trimming / summarizing
    paths can never re-trigger the 400.
  - `LLMErrorFormatter` now gives a precise message for 400s containing `reasoning_content`
    (no longer a generic "request body format error").
- **Verification**: `ReasoningPassbackTest` (28 assertions) + `ReasoningPaddingTest` (25 assertions) all green;
  `mvn compile` passes.

### 🧩 Three-tier Context Modes (New)

- **Background**: context handling previously offered only a boolean "strip historical reasoning" switch, which forced a
  choice between saving tokens and preserving the prefix cache — aggressively compressing history invalidates the prefix
  cache wholesale (O(history)). With an observed 98% cache hit rate, compression would take 100–150 turns to pay back.
- **New mechanism**: a `ContextMode` enum with three tiers — `full` (everything, for debugging) / `balanced` (default:
  strip reasoning only, tool results untouched) / `compact` (aggressive: summarize tool results, costs one cache rebuild,
  meant for very long sessions).
- **Key design**: `balanced` **never writes reasoning in the first place** rather than trimming afterwards, so the prefix
  stays naturally stable with zero extra invalidation per turn; only `compact` rewrites tool results (and says so).
- **Implementation**: `ContextBuilder` branches by mode; `DeepSeekServiceImpl` / `AgentForkManager` / `CompactionService`
  all go through the enum; `DeepSeekConfig.resolveContextMode()` maps the legacy `stripHistoryReasoning` flag onto
  `full` / `balanced` so old configs need no migration.

### 💰 Token Cost Observability (New)

- **Background**: previously there was only a vague "this feels expensive" — no way to tell which model, which kind of
  task, or whether input or output was consuming the budget.
- **New mechanism**: the `llm_token_usage` table records prompt / completion / cached / reasoning tokens per call, priced
  via the `llm.pricing` config; both frontends gain a "Cost Dashboard" page (aggregated by month / model / conversation).
- **Collection accuracy**: the SSE collection point sits in `doOnNext` (**avoiding the `takeWhile` cut-off**, which would
  otherwise swallow the trailing usage frame), and persistence happens in `doFinally` (so normal completion, errors and
  cancellations are all recorded).
- **Configurable pricing**: `TokenPricingConfig` holds per-model unit prices (including the cache-hit price); new models
  require only an `application.yml` change.
- **Measured conclusion**: at a 98% cache hit rate the cache-hit price is just ¥0.025/M tokens and only ~13% of total cost
  — the real weight sits on the **output side** (reasoning is billed twice, ¥9/M) and the **input-additive side**
  (tool-result size). This finding set the direction for the whole release.

### 🧠 Thinking-Level Normalization (Fix + Refactor)

- **Real bug**: the MiniMax adapter mis-classified `thinking_low` as disabled — a coarse `startsWith("thinking")` check
  combined with a case-sensitive level match silently turned low-level thinking off.
- **Root cause**: every adapter parsed level strings on its own, so each new level required touching a batch of adapters and
  any miss meant a silent downgrade.
- **Refactor**: `AbstractLLMClient.normalizeThinkingMode()` normalizes everything into five canonical levels
  (`none / low / medium / high / max`); the eight adapters (DeepSeek / MiniMax / Gpt / Anthropic / MiMo / Qwen /
  Volcengine / Ollama) only ever handle canonical values. Unknown levels fall back to `medium` with a WARN instead of
  silently becoming disabled.

### ⚙️ Configurable Model Capability Declarations (Refactor)

- **Root cause**: reasoning-model prefixes, effort support, output limits and vision capability were hard-coded across
  `GptClient` / `OpenAIClient` / `FileVisionService`, so adding a model required a code change and a release.
- **Refactor**: new `ModelCapabilityRules` + `ModelCapabilityConfig`; `llm.model-capabilities` declares reasoning-model
  prefixes (including `gpt-6`), `effort-none/minimal` support, output-token caps and vision rules; the three call sites now
  consult the rule table.
- **Benefit**: adding a model is an `application.yml` edit, not a release.

### 🔒 Prefix Cache Protection (New)

- **Background**: DeepSeek's cache-hit price is 1/40 of the miss price, but **any change to the `system` or `tools`
  definition invalidates the entire prefix** — such regressions raise no error, only the bill, making them very hard to
  notice.
- **New mechanism**: `ContextFingerprint` hashes `system + tools` before every request and emits a WARN with a diff summary
  the moment the fingerprint changes — turning a silent cost increase into a visible log line.

### 🧰 Tool Definition Slimming (Refactor)

- **GitTool**: six tools (`git_status` / `git_diff` / `git_log` / `git_add` / `git_commit` / `git_push`) merged into a
  single `git` tool dispatched by `action` (pure delegation, no behaviour change); `normalizeToolNames()` keeps the old
  names working, so existing conversations and custom agents need no migration.
- **DesktopTool**: `screenshot` + `desktop_control` merged into `desktop` (2→1).
- **Benefit**: the tool definitions (shipped in the system prompt every turn) shrink, without disturbing the cache prefix.
- **Companion**: `ToolExecutor.validateRequiredParams()` validates required parameters up front (a missing parameter now
  returns a readable error instead of burning a turn as a business exception); the system prompt gains a 15-line
  "tool selection boundaries" table clarifying which sibling tool to use when.

### 🖥 Real Terminal PTY (New, Electron)

- **Background**: the terminal used to be "simulated" — every Enter press issued a synchronous `/project/exec` HTTP call,
  interactive programs (vim / top / scaffolding wizards) were impossible, and output was stitched together by polling.
- **New mechanism**: `electron/pty-manager.js` provides a genuine pseudo-terminal on `node-pty` (session pool capped at 8,
  full create / write / resize / kill lifecycle, **output pushed only to the creating window** to prevent cross-window
  bleed, automatic reclamation when the renderer is destroyed, clamped cwd validation).
- **Wiring**: `preload.js` exposes `electronAPI.pty`; `main.js` calls `initPtyManager()` on start and
  `disposeAllSessions()` on `before-quit` (otherwise lingering shells block app exit); `package.json` gains the `node-pty`
  dependency plus `files` and `asarUnpack` (native modules cannot live inside asar).
- **Frontend**: both `TerminalPanel.vue` implementations are dual-mode — Electron uses PTY (including `fit`-driven resize,
  kill-and-reopen on directory change, keypress-to-reconnect after exit), while the browser degrades to `/project/exec`
  (no white screen when PTY is unavailable).
- **Verified**: measured on Electron 33 with `PTY_RESULT:OK pid=9980`; `node-pty` 1.1.0 is N-API based and needs
  **no electron-rebuild**.
- **Caveat**: `node-pty` ships win32 / darwin prebuilds but **no linux prebuild** — Linux build machines need a node-gyp
  toolchain.

### ⏳ Long-Running Command Backgrounding (New, Execution-Model Change)

- **Background**: `command(action=exec)` used to be "block synchronously until the timeout kills it" — commands like
  `mvn package` hit a 120s default cap, were forcefully terminated in the second minute, and **every minute of dependency
  download or compilation before that was wasted**; meanwhile the whole agent stalled (no file reads, no code analysis),
  and on failure the only option was to start over.
- **New execution model**: exec starts the process and then **waits at most 20 seconds in the foreground** (10 seconds for
  recognized build/dependency commands). On timeout it **does not kill the process** — it moves the command to a background
  task and hands control straight back to the model:
  ```
  Command exceeded 10s; moved to background and still running (process not interrupted)
  Task ID: 7   Elapsed: 10s   Status: running
  Current output (last 15 lines): ...
  Next: logs for progress / wait to block / stop to abort
  ```
- **New `action=wait`**: blocks until the task finishes (default 300s / max 600s), returning full output plus exit code on
  completion, or the tail plus a "still running" note so it can be waited on again — long builds can be awaited in
  segments with other work in between.
- **De-duplication**: a command already running with the same working directory and command string is not started again;
  the call returns "already running (task #N, 45s elapsed), do not re-run" — otherwise the model re-issues it and two mvn
  processes fight over the `.m2` lock, blow up memory, or overwrite each other's artifacts.
- **Separate pools**: one-shot long tasks (cap 10) and long-lived services (cap 5) are counted independently, so a
  20-minute mvn no longer occupies the slot needed by `npm run dev`.
- **Output governance**: backgrounding returns only the last 15 lines; `logs` defaults to the last 50 (`tail=0` for
  everything); **on failure the key error lines** (`[ERROR]` / `Caused by` / `BUILD FAILURE` / `npm ERR`, …) are extracted
  first, followed by a 30-line tail — so a 1MB truncation no longer happens to cut out the middle where the real error sits.
- **Retrievable results**: output is **kept for 30 minutes** after completion (previously 5 minutes, and it was outright
  deleted by `cleanupFinishedServices()`), so logs / wait can be consulted at any point in that window.
- **Reversible**: setting `command.exec.background-after-seconds` (default 20) to `0` or a negative value fully restores
  the old "block until timeout" behaviour.
- **Companion**: `CommandTool.getDescription()` was rewritten (making clear that backgrounding is not a failure, that the
  command must not be re-run, and how to follow up with wait / logs); the system prompt gains a
  "Long-running commands (build / install / download)" section with seven rules.
- **Verified**: `CommandToolBackgroundTest` — 13 assertions green (short commands unchanged / long commands backgrounded
  without being killed / duplicate calls intercepted / wait returns the exit code / task listed).

### 🖱 Downloads Could Not Be Cancelled (Fix)

- **Symptom**: after clicking "cancel download" the UI showed cancelled, yet the download kept retrying in the background
  until retries were exhausted — network and disk stayed busy the whole time.
- **Root cause**: cancellation in `update-manager.js` only set a flag; the `for` retry loop never checked it and exited
  only after every retry had failed.
- **Fix**: a `cancelRequested` token plus a `CANCELLED` error code — the retry loop checks the token each round and aborts
  immediately **without retrying**; `VersionCard.vue` distinguishes the three terminal states (success / failure /
  cancelled) instead of rendering cancellation as failure; the classic `SystemSettingView.vue` gains the matching
  `cancelled` branch and a loading fallback.

### 🔐 Stale v3 Login State (Fix)

- **Symptom**: after the server revoked a token, v3 stayed on the business page — APIs kept returning 401 with no
  redirect anywhere.
- **Root cause**: `http-client.ts`'s `fireUnauthorized()` depended on an externally registered handler and simply returned
  when the handler was not yet registered (e.g. early in page initialization), silently swallowing the 401; the router's
  `afterEach` had no fallback re-check either.
- **Fix**: `fireUnauthorized` now falls back to a `location.hash` redirect when the handler is missing; `router/index.ts`'s
  `afterEach` re-checks (`isTokenRevoked()` still true while on a business page forces a return to login).

### 🏗️ CI Build Failure (Fix)

- **Symptom**: after pushing the v3.0.9 tag, `build-windows` and both `build-macos` jobs failed at the "Electron packaging"
  step (`build-linux` passed), `create-release` was skipped and no installer was produced.
- **Root cause**: `electron-builder` enables `npmRebuild` by default, which runs `@electron/rebuild` over native production
  dependencies. The newly added `node-pty` was therefore force-recompiled by `node-gyp`, and build machines have no usable
  Visual Studio / compiler toolchain:
  `preparing moduleName=node-pty arch=x64` → `Error: Could not find any Visual Studio installation to use` →
  `node-gyp failed to rebuild '.../node_modules/node-pty'`.
- **Fix**: added `"npmRebuild": false` to the `build` section of `electron/package.json`. `node-pty` 1.1.0 is N-API based
  (ABI stable across Electron versions) and ships `prebuilds/win32-x64`, `prebuilds/win32-arm64`, `prebuilds/darwin-x64`
  and `prebuilds/darwin-arm64` binaries, so **no rebuild is required**; Linux has no prebuild and still compiles in place
  via node-gyp during `npm install`.
- **Hardening**: the Linux dependency step now installs `build-essential` + `python3` explicitly (node-pty has no linux
  prebuild and depends on the local toolchain); the Windows / macOS packaging steps now use `set -o pipefail` + `tee` to
  persist logs, plus an `if: failure()` artifact upload — GitHub Actions logs are not visible without signing in, which
  blocked the investigation of this very failure.
- **Verified**: a clean clone of tag v3.0.9 (with the Maven artifact and jlink JRE added) re-ran the exact CI commands:
  the log shows `skipped dependencies rebuild  reason=npmRebuild is set to false`, `CodeCraft Setup 3.0.9.exe` is produced,
  and `app.asar.unpacked/node_modules/node-pty/prebuilds/win32-x64/pty.node` is correctly unpacked.

### 🔢 Version Sync

- Backend: `3.0.8` → `3.0.9` (`pom.xml`, artifact `code-craft-3.0.9.jar`)
- Classic frontend: `3.0.8` → `3.0.9` (`frontend/package.json` + lock)
- v3 frontend: `3.0.8` → `3.0.9` (`frontend-v3/package.json` + lock)
- Electron: version and the `extraResources` jar path → `3.0.9` / `code-craft-3.0.9.jar`
- MCP Server handshake version: `3.0.8` → `3.0.9` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, version and updated-date headers in ARCHITECTURE / DEEPSEEK_SERVICE_IMPL /
  LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) (content synced with this release), packaging examples in
  DEV_QUICKREF / RELEASE_CHECKLIST(_EN) and the FAQ version sample, all unified to v3.0.9

### ⬆️ Upgrade Notes

- **Backend changes included**: restart the backend (context building, LLM adapters, tool layer and cost collection all
  changed); both frontends hot-reload in dev, packaged builds need rebuilding.
- **New database table**: `llm_token_usage` (created automatically on startup; the DDL ships in `schema.sql`); `sys_menu`
  gains a cost-dashboard entry (id=19).
- **Desktop package must be rebuilt**: a new `node-pty` native dependency is bundled via `asarUnpack` and is absent from
  older installers; Electron 33 + node-pty 1.1.0 (N-API) needs no electron-rebuild.
- **Config changes** (all defaulted, nothing required):
  - `deepseek.context-mode`: `full` / `balanced` (default) / `compact`; the legacy `stripHistoryReasoning` is mapped
    automatically
  - `llm.pricing.*`: per-model unit prices (including cache-hit pricing)
  - `llm.model-capabilities.*`: reasoning-model prefixes, effort support, output caps, vision rules
  - `command.exec.background-after-seconds` (default 20) / `background-after-build-seconds` (default 10): set to `0` to
    restore the old timeout-terminate behaviour
- **Behaviour change to note**: `command(action=exec)` **no longer kills the process** on timeout — it backgrounds it;
  the `timeout` parameter now **only applies to wait**. Scripts relying on "timeout means abort" should call
  `command action=stop` explicitly.

---

## [3.0.8] - 2026-11-11

> Fix-and-automation release: four user-visible fixes (v3 Provider switching not working, v3 new-session attachments
> broken, conversation list not ordered by recency, task-list numbering carried across turns) plus one automation
> enhancement — after-task auto-maintenance for the project knowledge base, where `.codecraft/` changes from
> "created only when the model asks" to "created/updated automatically after any write-flavored task".
> Backend + v3 frontend changes; a backend restart is required, packaged v3 frontends need a rebuild.

### 🔧 v3 Provider switching not working (fix)

- **Symptom & root cause**: after switching Provider on the v3 chat page, requests still went to the old endpoint (DeepSeek reported `The supported API model names are deepseek-flash, deepseek-v4-pro, but you passed GLM-5.3-Flash`) — the model name switched, the endpoint did not. The cause was a field drift of "frontend writes only code, backend trusts only id": v3's `onChatModelApply` wrote back only `providerCode` and dropped `providerId`; after a successful write-back the request no longer carried the dynamic code, and the Agent-binding layer of the resolve chain in `DeepSeekServiceImpl` trusted **only `providerId`** — so the stale providerId selected the old endpoint, paired with the new model name.
- **Fix 1 (frontend)**: `onChatModelApply` in `frontend-v3/src/App.vue` now resolves the Provider id by code and writes the pair together (matching the existing convention of the classic `saveRuntime` and `onAgentSave`).
- **Fix 2 (write side)**: `AgentConfigServiceImpl.updateRuntime()` treats `providerCode` as the semantic source and syncs `providerId` — code-only payloads resolve the id by code (clearing the binding when unresolvable); an empty string means "follow the default" and clears providerId, eliminating the drift at its root.
- **Fix 3 (read-side fallback)**: Agent-binding resolution in `DeepSeekServiceImpl` now prefers **providerCode (must be enabled) > providerId > first available** — code is the semantic source written on every UI switch, so routing by it first self-heals stale data; Agents whose switching previously "failed" need no reconfiguration.

### 🖼 v3 new-session input attachments broken (fix)

- **Symptom**: on the new-session page, uploading a file gave no feedback and pasting a screenshot did nothing; mid-conversation everything worked.
- **Root cause**: `ChatView.vue` renders two `ChatComposer` instances (empty-state branch / in-conversation branch), and the empty-state branch missed three bindings — `@paste` (paste events never reached the handler), `:attachments` (attachment chips never rendered after a successful upload, which looked like a failure), and `@remove-attachment`. The upload pipeline itself (hidden file input → Files API) was fine and does not depend on a conversation id.
- **Fix**: the empty-state `ChatComposer` gained the three bindings, fully matching the in-conversation branch; a template-only fix (props/emits were already declared).

### 📚 Project knowledge base after-task auto-maintenance (new)

- **Background**: the v3.0.7 iron rule was "never create any directory automatically"; `.codecraft/` relied entirely on the model explicitly calling `project_map action=bootstrap` — while the system prompt said "do not build by default", so in practice almost no task triggered it and the knowledge base stayed empty.
- **New mechanism**: when write-type tools (`file_writer` / `execute_sql`) were used in the current turn, an incremental bootstrap runs **asynchronously after the tool loop ends** — `.codecraft/` is created automatically when missing, and when present only changed modules are updated (idempotent: zero writes when nothing changed, preserving annotate). Pure chat turns cost nothing.
- **Implementation**: `ProjectContextProvider` gains per-conversation dirty flags and `maintainAfterTask()` (boundedElastic async, same-root re-entry guard, try-catch so the chat stream is never affected); `DeepSeekServiceImpl` hooks in two places — `appendToolResultMessages` marks the conversation dirty when a write-type tool result is seen, and the tool-loop-end defer triggers maintenance; the sub-agent collection branch force-triggers once because sub-agents use their own conversation ids and would not set the flag.
- **Switch**: `codecraft.project-context.auto-maintain` (enabled by default); turning it off restores the old "explicit bootstrap only" behavior.

### 📋 Conversation list ordered by recency (fix)

- **Root cause**: all four list queries in `ConversationMapper` ordered by `ORDER BY created_at DESC` (creation time) — an old conversation stayed at its creation position even right after chatting; additionally the v3 frontend only refreshed the sidebar after the **first turn of a new session**, so finished turns on old conversations never re-sorted the list.
- **Fix**: the four queries now order by `ORDER BY updated_at DESC` (updated_at is refreshed by `ContextBuilder` at the start of every turn, so the data was always correct); the frontend now refreshes the sidebar **after every finished turn**, keeping the active conversation on top (matching the classic behavior); the dead `wasNewSession` variable was removed.

### 🔢 Task-list numbering discipline (fix)

- **Symptom**: a new task list in each turn continued numbering from the previous list (T1-T4 → T5-T8 → T9-T11), looking like it "continued" the old list.
- **Root cause**: data was already per-conversation and `create` replaces the whole list (so "one list per turn" held), but task ids were model-filled and never validated by the tool — after finishing a list, the model simply continued from the historical ids visible in context.
- **Fix**: `TaskManagerTool` gained `validateTaskIds`, enforcing that ids are exactly `T1..Tn` consecutive (no gaps, no duplicates — also adding the previously missing duplicate-id check, which could make `complete` mark the wrong task; out-of-order input is allowed since grouping and dependencies define execution order). Invalid submissions return an error with a correction example so the model resets ids and `depends_on` and retries; the tool description and parameter docs now state "every create is a brand-new list; number from T1".

### 🔢 Version sync

- Backend: `3.0.7` → `3.0.8` (`pom.xml`, artifact `code-craft-3.0.8.jar`)
- Classic frontend: `3.0.7` → `3.0.8` (`frontend/package.json` + lock)
- v3 frontend: `3.0.7` → `3.0.8` (`frontend-v3/package.json` + lock)
- Electron: version and the `extraResources` jar path → `3.0.8` / `code-craft-3.0.8.jar`
- MCP Server handshake version: `3.0.7` → `3.0.8` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, version and updated-date headers in ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) (content updated with this release's five changes), packaging examples in DEV_QUICKREF / RELEASE_CHECKLIST(_EN) and the FAQ version sample, all synced to v3.0.8

### ⬆️ Upgrade notes

- **Backend changes included**: restart the backend (`AgentConfigServiceImpl` / `DeepSeekServiceImpl` / `TaskManagerTool` / `ConversationMapper` all changed); packaged v3 frontends need a rebuild, dev mode hot-reloads.
- **No database schema changes**: `llm_provider` / `agent_config` / `conversation` tables are unchanged; Agents whose Provider switching previously "failed" need no reconfiguration — code-first routing self-corrects the stale providerId.
- Knowledge-base auto-maintenance is on by default; to disable, set `codecraft.project-context.auto-maintain` to `false` in `application.yml`.

---

## [3.0.7] - 2026-10-21

> Capability expansion release: three abilities that make the model materially better at the job ship together —
> a project knowledge base (the model reads the project structure and team conventions), browser automation
> (the model actually operates a web page instead of screenshotting and guessing coordinates), and a rebuilt
> lesson-retrieval pipeline (past pitfalls actually get recalled). Tool count 27 → 29 with two new tools,
> `project_map` and `browser`; includes backend, Electron main process and both frontends, so a full reinstall
> plus a backend restart is required.

### 🗺 Project knowledge base .codecraft/ (new)

- **The problem**: in a new project the model has to grep its way in from zero — a dozen tool calls just to learn where the code lives and what each module does — while team conventions (build commands, no-go zones) sit in old conversations and vanish with the session.
- **Directory contract**: a new `.codecraft/` at the project root with only four kinds of files — `INDEX.md` (module index, for humans), `map/<slug>.md` (module detail: responsibility + representative symbols + dependents), `rules.md` (team conventions as key-value entries) and `.state.json` (machine state: git head, file fingerprints, stale markers, rule hit counts). The whole directory is gitignored — it is a local session accelerator and must not create diff noise.
- **Dual mode**: when code files are ≥10% of the tree it runs in **code mode** (cluster modules by file-count thresholds, extract representative symbols per module); below that it switches to **document mode** (file list with a heading outline), so a pure requirements / docs directory works too.
- **Five actions**: `project_map` exposes `status` (did HEAD move, which modules are stale), `bootstrap` (build or incrementally rebuild), `read` (detail by module or keyword), `annotate` (the model writes a one-line responsibility per module) and `rule` (CRUD for team conventions).
- **Incremental rebuild**: a second `bootstrap` compares file fingerprints first and **writes nothing when nothing changed** (no rewriting of map / INDEX / state, so no meaningless diffs in the repo); when something did change it rebuilds only the stale modules (file-count change, mtime bump, new files, missing detail page), reuses the previous module state and removes detail pages of vanished modules.
- **Three injection points** (all in `ProjectContextProvider`, read-only, never auto-creates the directory): ① a resident session summary ≤1100 chars (stack + build commands + module table); ② a ≤120-char module hint appended after a successful file write; ③ `skill.*` project-specific rules ≤800 chars appended when a skill is loaded.
- **Gated rules**: a 16-entry key-prefix whitelist (`build.` / `style.` / `arch.` / `avoid.` / `flow.` / `domain.` / `link.` / `know.` / `risk.` / `test.` / `deploy.` / `ops.` / `req.` / `doc.` / `skill.`), anything else is rejected; ≤400 chars per entry and ≤60 active rules; `update` without `evidence` inherits the previous evidence and keeps the hit count.
- **Measured** (CodeCraft itself, 718 files): 30 modules, a 669-char resident summary, 2.7s for a full build; document mode turns 4 requirement docs into a list in 253ms. 19/19 verification cases pass (first build, zero-write second build with all mtimes unchanged, one changed file rebuilds one module, annotations survive the incremental rebuild, rule evidence and hit counts preserved, skill-rule budget truncation).

### 🌐 Browser automation browser (new)

- **Filling a capability gap**: `screen_capture` / `desktop_control` are AWT Robot pixel-level tools (screenshot, then guess coordinates) and `web_fetch` / `web_search` only read text. The DOM-level semantic layer was missing, so web interaction meant counting grid cells.
- **Transport**: a new `electron/browser-bridge.js` (~900 lines) starts an HTTP server bound to `127.0.0.1` only inside the Electron main process and forwards `{method, params}` straight to `webContents.debugger.sendCommand`. **This is the key trade-off**: `webContents.debugger` already *is* a CDP client, so the Java side only needs one HTTP hop and no WebSocket implementation (~300 lines saved); Playwright / Selenium were rejected because they need an extra browser download that conflicts with the 214MB installer budget.
- **Handshake discovery**: the bridge writes `<userData>/runtime/browser-bridge.json` (port + token + pid), the Java side probes three candidates (`-Dapp.userdata`, its parent directory, project root) and authenticates with `x-cc-token`; `BrowserBridgeClient` forces `NO_PROXY` for loopback (a global proxy otherwise swallows requests to `127.0.0.1`).
- **19 actions**: `open` / `navigate` / `snapshot` / `click` / `fill` / `select` / `press` / `hover` / `scroll` / `wait` / `screenshot` / `console` / `eval` / `tab` / `show` / `hide` / `close` / `status` / `list`.
- **`snapshot` is the token saver**: instead of returning HTML it injects a collector script (`resources/browser/snapshot.js`, ~435 lines) that emits compact text filtered down to interactive, visible, semantically labelled elements — typically 20–60 nodes with `e1..eN` refs, an order of magnitude cheaper than a screenshot, and the model never guesses coordinates.
- **Traversal and degradation**: recursion into open shadow roots (4 levels) and same-origin iframes (3 levels); iframe elements are tagged `[iframe内]` and their coordinates accumulate **dynamically** from `frameElement` at execution time (snapshot-time values miss, because the host scrolls before the click); for cross-origin iframes the iframe itself is emitted as a placeholder element, so `click ref=e5 rx=0.7 ry=0.3` can tap into it proportionally.
- **Real events instead of simulated assignment**: `click` uses `Input.dispatchMouseEvent` in two phases (`scrollIntoViewIfNeeded` first, falling back to `el.click()`); `fill` runs `focus` + `select` + `Input.insertText` and verifies `value`, falling back to the native setter plus `input` / `change` events; `press` uses `dispatchKeyEvent` rather than `insertText` (the latter fires no keydown, so sites never receive the Enter submit).
- **Multiple tabs**: each tab is a separate window within the same conversation, sharing one session partition (login state keyed by project root); `/cdp`, `/show`, `/close` and `/events` all accept `tabId`; event cursors are namespaced `conversationId::tabId`, otherwise a new tab's errors get swallowed by the old tab's cursor.
- **Permissions and safety**: new `OperationCategory.BROWSER` with `@ToolPermission(highRisk = true)` — first approval, then the existing session-level approve-all; `snapshot` / `status` / `list` / `console` / `wait` / `screenshot` and `tab op=list` implement `SideEffectFreePreflight` and skip approval. Five safety rails stay: password values are always emitted as `***`, only http/https is allowed (`file:` would bypass `PathSecurityChecker`), downloads default to deny, `eval` is refused unless explicitly enabled, and everything is audited.

### 🖥 Browser session visibility (both frontends)

- New `BrowserSessionController` with three endpoints: `GET /api/browser/sessions` (tab list + active tab + availability), `POST .../show` (show/hide) and `POST .../close` (one or all); when the bridge is unavailable it reports `available=false` instead of erroring.
- v3: a globe entry in the chat header (rendered only when tabs exist — a permanent empty button reads as broken) plus a dropdown panel (tab list / show / close / close all).
- Classic frontend: an `.ai-browser-bar` status strip at the top of the chat area plus an expandable panel, in normal flow so it never covers messages, with dark-theme support.
- Polling: every 4 seconds, only while the current conversation has tabs, stopping when the count hits zero, skipped on non-`/chat` routes; a `tool_call_start` mentioning `browser` refreshes immediately instead of waiting for the next tick.

### 🔎 Lesson-retrieval rebuild

- **Diagnose before touching**: the whole pipeline (`doSearch` → exact-code / fuzzy recall → param filter → sort → render) was read end to end first, which surfaced four structural defects rather than a list of local tweaks.
- **Defect 1 — environment compatibility outranked relevance**. `sortByEnvCompat` used environment match (a 3-value discrete score) as the final sort key, so a same-environment but totally unrelated lesson beat a different-environment but highly relevant one. Replaced with a **weighted total**: exact error code 3.0 / params match 2.0 / relevance 2.5 / env compat 0.8 / historical effectiveness 0.5 / same project 0.4 / freshness 0.3 / hit volume 0.2 — env drops from veto to a light bonus.
- **Defect 2 — five fields weighted equally, no term suppression**. `countMatchedWords` treated symptom / root_cause / solution / keywords / goal identically, so high-frequency words like `失败` / `error` dragged in irrelevant rows. Now **field weight × IDF × coverage**: symptom 3.0 / keywords 2.5 / goal 2.0 / root_cause 1.5 / solution 1.0; IDF is computed over the **candidate set** (usually 1–20 rows, zero extra SQL, suppression on par with corpus-wide IDF).
- **Defect 3 — no synonym expansion on the query side**. A Chinese symptom never matched an English lesson (`端口占用` vs `address already in use`). Added `QueryAliasExpander` with ~50 hand-curated alias groups in `application.yml`, applied after tokenization; a curated table rather than LLM generation keeps expansion reproducible and A/B-able.
- **Defect 4 — an exact-code hit short-circuited everything**. One match stopped the search, leaving fewer than Top3 results with no top-up. Now, when exact hits < 3, a fuzzy pass runs on the leading symptom terms and results are merged by id.
- **Explainability**: `LessonRanker` emits `reasons` and every result carries a why-it-matched line (up to 4 items such as exact error code, 3 symptom terms matched, params aligned) so the model can judge applicability.
- **Rollback**: setting `lesson.ranker.enabled` / `lesson.query-alias.enabled` to false restores the previous behaviour exactly.
- **Measured**: on the comparison set the order moved from `[502, 503, 501]` to `[501, 502, 503]`; sorting 20 candidates < 3ms, 200 candidates < 30ms, 20 candidates × 60k-char solutions < 20ms; 30/30 verification cases pass.

### 🧩 Tool registration and prompts

- Tool count 27 → 29: `project_map` (`@ToolPermission(category = READ, isPathSensitive = true)`) and `browser` (`BROWSER` / `highRisk`); `OperationCategory` gains `BROWSER` and `ToolRegistryController` gains the Chinese category label.
- `application.yml` gains two blocks: `codecraft.project-context.*` (~30 keys: injection budgets, scan limits, module thresholds, injection switches) and `codecraft.browser.*` (host allowlist, viewport, timeouts, screenshot, console event cap).
- `prompts/code_agent_prompt.txt` gains project-knowledge-base and browser-automation sections plus their tool whitelists; `deepseek.tool-groups` gets `project_map` / `browser`; the lesson section gains the why-it-matched-must-be-read convention.
- `docs/TOOL_SYSTEM.md` gains 8.6 browser automation, 8.7 project knowledge base and 8.5.4 lesson ranking; `docs/LESSON_GROWTH_OPTIMIZATION.md` gains 5.5.4; README / ARCHITECTURE / MCP_SYSTEM / BUILD_AND_RUN are synced for tool count and directory tree.

### 🩹 Review-stage corrections

- `BrowserBridgeClient.handshakeCandidates()` grows from 2 to 3 candidates (adding the `-Dapp.userdata` parent directory), fixing the dev-mode mismatch where the bridge wrote `<project root>/runtime/` while Java looked in `<target>/runtime/`; packaged mode is unaffected.
- `ProjectMapService.rule()` now distinguishes `evidenceGiven` / `evidenceInherited`, fixing the wrong inherited-the-previous-evidence message when the model supplied its own evidence.
- `ProjectMapTool`'s `module` / `op` descriptions corrected to the real required relations; `BrowserTool`'s `ref` description corrected to required for click / fill / select / hover and optional for scroll.
- `application.yml` gains the two previously undeclared keys `budget-doc-list` and `doc-mode-code-ratio`; the handshake-file comment now documents the dev/packaged paths and the Java three-candidate probe order.

### 🔢 Version sync

- Backend: `3.0.6` → `3.0.7` (`pom.xml`, artifact `code-craft-3.0.7.jar`)
- Classic frontend: `3.0.6` → `3.0.7` (`frontend/package.json` + lock)
- v3 frontend: `3.0.6` → `3.0.7` (`frontend-v3/package.json` + lock)
- Electron: version and the `extraResources` jar path → `3.0.7` / `code-craft-3.0.7.jar`
- MCP Server handshake version: `3.0.6` → `3.0.7` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, version and updated-date headers in ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN), packaging examples in DEV_QUICKREF / RELEASE_CHECKLIST(_EN) and the FAQ version sample, all synced to v3.0.7

### ⬆️ Upgrade notes

- This release **changes the backend and the Electron main process**: swapping the static frontend files is not enough — reinstall over the previous version. After installing, **fully quit and relaunch the client** (`Ctrl+R` cannot load `browser-bridge.js`) and let the backend restart with it.
- The first `browser` call spawns the controlled browser window automatically; if `action=status` reports client-not-detected, you are either on plain web access or the backend was not restarted.
- The project knowledge base is **never created automatically**: the model must call `project_map action=bootstrap` (or you can simply ask it to index the project first). Once built, `.codecraft/` appears at the project root and is gitignored by default.
- Both lesson-retrieval switches default to on; if the ordering ever looks off, set `lesson.ranker.enabled` / `lesson.query-alias.enabled` to `false` in `application.yml` to restore the old behaviour.

## [3.0.6] - 2026-10-20

> Stability release: three defects that hurt the most when they break (expired login that never
> returns to the sign-in page, the skill-hit badge rendering a literal `xxx`, and the missing visual
> hierarchy in chat text) are fixed, plus a new site-wide animation layer `motion.css` brings v3
> motion up to the classic frontend's level with a single place to tune it.
> Frontend-only; no backend logic or database changes.

### 🔐 Expired login did not return to the sign-in page (fix)

- **Two stacked root causes**: ① when its own token was empty, `getStoredToken()` fell back to reading the classic (v2) frontend's `localStorage.user.token` — both frontends share the same `origin` (`http://localhost:8084`), so `clearAuthToken()` only wiped `codecraft.token` while the router guard `hasToken()` picked the legacy token back up and bounced the user from `/login` to `/chat`, creating an infinite loop; ② when a concurrent navigation is cancelled, `router.replace()` **resolves with a `NavigationFailure`** instead of rejecting, so the old `.catch()` never fired.
- **Revocation marker**: `http-client.ts` gains a `codecraft.token.revoked` flag plus the in-memory `revokedToken` copy, written by `clearAuthToken()` and cleared by `setAuthToken(non-empty)`; `getStoredToken()` / `readLegacyToken()` return an empty string while revoked, cutting off the cross-version fallback entirely. The flag lives in `localStorage` rather than memory only, so it survives a page reload.
- **Navigation fallback**: the unauthorized handler in `router/index.ts` now uses `router.replace(target).then(failure => { if (failure) fallback() }).catch(fallback)`, where `fallback()` sets `window.location.hash` directly; `notifyUnauthorized()` also falls back to the hash when no handler is registered yet. An 800ms de-duplication window prevents a burst of concurrent 401s from firing multiple redirects.
- **Proactive trigger**: the `consumeChatStream` catch block in `App.vue` now calls `notifyUnauthorized()` when it matches `HTTP 401` / `登录已过期`, instead of silently aborting.

### 🏷 Skill-hit badge rendered a literal xxx (fix)

- **Root cause**: `parseSkillHitFromToolOutput()` scanned the regex against every tool output unconditionally, while this project's own source code and docs are full of the sample text `【技能详情】xxx (ID:12)`. When the AI read those files, the sample was misread as a real skill hit and the badge rendered `xxx`.
- **Four gates**: ① a new `isPlausibleSkillName()` whitelist check rejects `xxx` / `技能名` / `示例` / file names / paths / code fragments while allowing the `#123` form; ② `parseSkillHitFromToolOutput` switches to the line-anchored `LINE_RE` (`^【技能详情】...$`, tolerating full-width parentheses and truncation) so it no longer matches anywhere in the text; ③ the call site pre-filters by `tr.toolName` (only empty or `skill`); ④ `ChatMessage.vue` applies one last filter at render time.
- **Supporting changes**: `parseSkillHitsFromSummaries` runs the same whitelist check; `chat-mapper.ts` filters `skillTexts` by tool name before `collectSkillHits`.

### 🎨 Chat text hierarchy aligned with the classic frontend

- `.cc-md` body `color` moves from `--text-1` to `--text-2`, while `h1`–`h6`, `strong` and `em` are brightened to `--text-1`, restoring the classic "near-white headings, off-white body" hierarchy.
- Paragraph spacing `--sp-3` → `--sp-2`, `li::marker` lifted from `--text-3` to `--text-2`; blockquote's left border becomes a 55% accent mix and `strong` inside quotes is brightened.
- Table headers get `color: --text-1` + `font-weight: 700` + a `--border-strong` bottom border; inline `code` drops its 1px border and, in dark mode, uses a `--border-strong` background with `#b7a6ff` text.
- User bubble text becomes `--text-1`, with new `.cc-msg-me__bubble .cc-md / strong / h1..h4` overrides; new `.cc-msg-ai__name` (`--text-2` / 600) and `.cc-msg-ai__status` (`--text-3`) replace the inline styles previously hardcoded in `ChatMessage.vue`.

### ✨ Site-wide animation layer (new motion.css)

- The classic `frontend/` carries 28+ `@keyframes`; before this change v3 had only 9, scattered across 6 sections of `app.css`, with essentially no page transitions, popover entrances, card entrances or hover feedback.
- New `frontend-v3/assets/motion.css` (~575 lines) is now the **single source of truth for animation**: §1 motion tokens (`--dur-1..4` = 120/200/260/340ms, `--ease-out` / `--ease-in-out` / `--ease-spring`, `--stagger-step: 26ms`); §2 a keyframe library of 22 entries, all `cc-` prefixed; §12 reusable utility classes `.cc-anim-fade / up / down / pop / rise` and `.cc-anim-stagger` (auto-staggers the first 8 children of a container).
- All 9 existing `@keyframes` in `app.css` moved into `motion.css` (pointer comments left behind), so `app.css` now contains zero `@keyframes`; the two scattered `prefers-reduced-motion` blocks were merged into `motion.css §11`. Import order: `tokens.css` → `app.css` → `motion.css`.
- **Wired up**: route pages fade + rise 8px (`.cc-chat` fades only, since it hosts fixed drawers that would misalign); the sidebar's `grid-template-columns` animates over 260ms; primary nav slides in from the left while the conversation list fades up with the first 8 items staggered 26ms apart; 7 admin card families fade in with the first 6 staggered and lift 2px on hover; 12 list-row families fade in; the skill-hit badge pops; thinking/tool-card expanders rise 4px; the approval dock slides in; the attachment menu, optimize status bar, 6 dropdowns, task popover and sub-agent panel scale in (with `transform-origin` following the trigger direction); plus the lightbox, empty-state logo float with accent glow, download progress shimmer, `scale(.96)` button press and spring-eased switches.
- **Deliberately omitted**: positional animation on chat messages (with virtual scrolling, reused message nodes replay the entrance and visibly misalign — same conclusion as the classic frontend) and row hover lift (visual noise in dense lists).
- **Two reduction entry points**: `prefers-reduced-motion` and `html[data-motion="reduced"]` both collapse durations to 0.01ms, leaving a hook for a future appearance-page toggle.
- **Payoff**: tuning the feel means editing the 6 tokens in `motion.css §1`, no longer hunting through 55 sections of `app.css`.

### 🔢 Version sync

- Backend: `3.0.5` → `3.0.6` (`pom.xml`, artifact `code-craft-3.0.6.jar`)
- Classic frontend: `3.0.5` → `3.0.6` (`frontend/package.json` + lock)
- v3 frontend: `3.0.5` → `3.0.6` (`frontend-v3/package.json` + lock)
- Electron: version and `extraResources` jar path → `3.0.6` / `code-craft-3.0.6.jar`
- MCP Server handshake version: `3.0.5` → `3.0.6` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) headers, DEV_QUICKREF / RELEASE_CHECKLIST(_EN) build commands and the FAQ version example are unified at v3.0.6

### ⬆️ Upgrade notes

- This release has **no backend logic changes and no database schema changes**; everything is v3 frontend (Vue / CSS) fixes and motion enhancement — install over the previous version and reload the window (`Ctrl+R`).
- To make motion faster or slower, edit `--dur-*` and `--stagger-step` in §1 at the top of `frontend-v3/assets/motion.css`; the change applies globally.
- The OS "reduce motion" preference is respected automatically; you can also add `data-motion="reduced"` to `<html>` to disable animation entirely.

## [3.0.5] - 2026-10-20

> Polish release: four leftover UI annoyances from the previous version are gone —
> the conversation "⋯" menu finally opens (including when a window background image is set),
> the approval / clarification dock is no longer tinted yellow, the dark-mode stop button is
> no longer a glaring pure white, and chat text is back to the same font, size and line height
> as the classic frontend. Frontend-only; no backend logic or database changes.

### 🖱 Conversation "⋯" menu could not be opened (fix)

- **Two stacked causes**: (1) with a window background image enabled, `backdrop-filter` on `.cc-shell.has-bg .cc-sidebar` makes `position: fixed` descendants use the sidebar as their containing block, so the menu was positioned wrong and clipped; (2) conversations at the bottom of the list opened the menu below the viewport.
- **Single instance + Teleport**: instead of one menu per conversation, the list now shares a single menu rendered through `<Teleport to="body">`, escaping the sidebar's `filter` / `backdrop-filter` containing block. A per-item Teleport was rejected because it would mount one container for every one of hundreds of conversations.
- **Viewport flip and clamping**: `toggleConvMenu` measures with `CONV_MENU_W = 132` / `CONV_MENU_H = 118`, flips upwards when space runs out and clamps horizontally at the viewport edges; a `window resize` listener mounted in `onMounted` closes the menu so it never floats away from its row.

### 🎨 Approval / clarification dock: yellow tint removed

- `.cc-approval-dock` background changed from `linear-gradient(..., var(--warn-lt))` to `transparent`, `border-top` switched to `var(--border)`; `.is-clarification` follows with the same neutral treatment.
- Semantic colour is kept inside the card (`.cc-approval`) and the pulsing dot: the dock no longer washes the conversation area in yellow, while permission vs. clarification stays visually distinct.

### 🌙 Dark-mode stop button is no longer pure white

- `.cc-stop-btn` gained a `border` and a transition; a new `html[data-theme="dark"] .cc-stop-btn` override sets `background: var(--card-2)`, `color: var(--text-1)` and `border-color: var(--border-strong)`, while hover still switches to `--danger`.
- The stop icon in `ChatComposer.vue` changed from `stroke: #fff` to `stroke: currentColor`, following the button text colour instead of a hard-coded white block in dark mode.

### ✍ Chat typography aligned with the classic frontend

- `tokens.css` gained `--font-chat` / `--fs-chat: 14px` / `--lh-chat: 1.75` (`Avenir, Helvetica, Arial, "Microsoft YaHei", "PingFang SC", sans-serif`), applied to `.cc-msg-ai__body` / `.cc-msg-me__bubble` / `.cc-md` (previously 14.5px / 1.78).
- Scoped to the message area only — the global `--font` / `--fs-md` are untouched so admin tables and forms keep their readability; the thinking block `.cc-proc__text.cc-md` stays at 12.5px thanks to its more specific selector, while inheriting the unified font family.

### 🔢 Version bump

- Backend: `3.0.4` → `3.0.5` (`pom.xml`, artifact `code-craft-3.0.5.jar`)
- Classic frontend: `3.0.4` → `3.0.5` (`frontend/package.json` + lock)
- v3 frontend: `3.0.4` → `3.0.5` (`frontend-v3/package.json` + lock)
- Electron: version and `extraResources` jar path → `3.0.5` / `code-craft-3.0.5.jar`
- MCP Server handshake version: `3.0.4` → `3.0.5` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) headers, DEV_QUICKREF / RELEASE_CHECKLIST(_EN) build commands and the FAQ version example are unified at v3.0.5

### ⬆️ Upgrade notes

- **No backend logic changes, no database schema changes** — every fix is frontend styling / interaction: install over the old version and reload the window.
- If the sidebar menu still refuses to open, make sure the old process is fully exited (tray included) before launching, so Electron does not reuse cached static assets.

## [3.0.4] - 2026-10-20

> Experience-fix release: we chased two long-standing annoyances down to their roots —
> "a new version is detected but the app still offers to install the old package" and
> "file links in replies do nothing when clicked". Prompt optimization gained loading feedback
> and undo, approval / clarification cards are now docked so long conversations can't push them
> out of view, clarification questions can be answered by clicking 1./2./3. options, skill tags
> show the real skill name, and the release workflow now embeds the actual change list.
> Version numbers are unified at 3.0.4; no database schema changes.

### 🔄 Auto-update: no more installing the wrong package

- **Main-process guard**: new `invalidateStaleDownload(targetVersion)` — after `checkForUpdates()` finds the latest version (and before `publicState()` is emitted) `downloadState.version` is compared with the latest version; a mismatch drops the download state and broadcasts via `emitDownloadState()`. Previously `downloadState` survived across checks, so after downloading 3.0.1 and then releasing 3.0.2 the "Install" button still pointed at the old package.
- **Restore gate on startup**: `initUpdateManager()` used to restore "downloaded" merely because the file existed; it now also requires `compareVersion(latestInfo.version, app.getVersion()) > 0` and a matching file size.
- **Check before install**: `installDownloaded()` gained a version gate — if the local package version differs from the latest, it throws "please download again" instead of installing a stale build.
- **Frontend second line of defence**: `VersionCard` adds `versionFromFileName()` (regex `/(\d+\.\d+\.\d+)/`, so `.exe` is not mistaken for a prerelease suffix), `downloadVersion` and `staleDownload`; the button reads "Re-download vX" and a hint explains the version mismatch.

### 🔗 File links could not be opened (fixed)

- **Root cause**: workspace tabs passed the **relative path** from the message straight to `GET /api/project/read`; the backend resolves it against `user.dir` (the jar directory under Electron), so it read something else entirely. The legacy `openLocalFileTab` used to build an absolute path first and fall back to `/api/project/resolve` suffix matching — that layer was lost during the v3 migration.
- **New `utils/file-path.ts`**: `normalizeFsPath` / `isAbsoluteFsPath` / `joinFsPath` / `absolutizePath` / `resolveFileTarget` / `describeMissingFile`. `resolveFileTarget()` returns `{ raw, path, found, candidates, viaResolve }`: join with the working directory first, then fall back to the backend resolve endpoint and surface the candidate list.
- **Resolve on click**: `ChatView.onStreamClick` is now async and resolves the target before handing it to `workspace.openTab` / `openFilePreview`; `openFilePreview` accepts `(target: string | ResolvedFileTarget, kind)`. Resolving at click time (instead of inside the tag) prevents the same file opening as two tabs when referenced once relatively and once absolutely (`tabKeyOf` keys on `payload.path`).
- **Workspace views**: `WorkspaceFileView` gained a `root` prop plus `resolvedPath` and uses the resolved path for both reads and writes; `WorkspaceTabView` forwards `:root="root"` and resolves in `loadImage` too.
- **Bare file names**: `markdown.ts` `isLocalFilePath(p, allowBareName = false)` now recognises plain file names (via `FILE_EXT_STRICT_RE`) only for explicit links / images (`allowBareName=true`); inline text scanning still requires a path separator so ordinary prose is not mistaken for a path.
- **Readable errors**: failures now report connection of "working directory + candidate paths + backend message"; `.cc-wsv__state-text` / `.cc-fileview__state.is-error` in `app.css` use `white-space: pre-line; word-break: break-all` so long paths are no longer truncated.

### ✨ Prompt optimization: loading feedback and undo

- **Request layer**: `optimizePrompt` in `api/chat.ts` now returns `OptimizePromptResult { ok, optimized, error, elapsedMs, model }` instead of silently falling back to the original text; a 30 s `AbortController` backstop (backend timeout 15 s plus transport margin); 401 goes through `notifyUnauthorized`; errors distinguish "non-JSON response (backend too old)", "network down" and "timeout".
- **Loading feedback**: the ✨ button becomes a spinning ring (`aria-busy`) and is disabled against double clicks; a status bar above the textarea shows "AI is optimizing your prompt · Ns elapsed" (ticks every second, stops at 60 s); the textarea is `readonly` and sending is blocked while optimizing (`readonly` rather than `disabled`, so colours stay normal).
- **Undo**: `ChatView` keeps an `optimizeUndo` snapshot; `optimizeUndoAvailable` is true only while the draft still equals the optimized result; `applyOptimizedDraft()` / `undoOptimize()` are exposed via `defineExpose`; sending or switching conversations clears the snapshot so undo cannot leak across sessions.
- **Outcome granularity**: `App.vue` `onOptimize` was rewritten with re-entry protection and four toast states (`toast.loading` → success / error / info / warning), reporting elapsed time and character count; it skips overwriting when the conversation changed or the draft was edited; drafts over `OPTIMIZE_MAX_INPUT = 6000` are rejected with a hint to split the text (the model's `max_tokens` cannot hold it, and waiting 10 s only yields a truncated, worse result).
- **Backend**: `PromptOptimizeService` adds an `OptimizeResult` record with granular failure reasons (missing template / no provider / timeout / empty result / call exception); `MAX_TOKENS` raised 500 → 800 (the default model may be a reasoning model, where 500 tokens are easily consumed by thinking and content comes back empty); `PromptOptimizeController` now emits a `LinkedHashMap` (`Map.of` rejects nulls) while keeping the bare JSON shape compatible with the classic frontend.

### 📌 Approval / clarification cards are docked in place

- The card used to be inline at the end of the message list — in long conversations you had to scroll all the way down to notice that "the AI stopped and is waiting for you". It now lives outside the message stream in a fixed `.cc-approval-dock` above the composer: `flex: 0 1 auto` + `min-height: 0` + `overflow: hidden` so it can shrink on small windows without pushing the composer off screen.
- The dock header shows "waiting for authorization / waiting for your answer / waiting for your confirmation" depending on `askType`, with a pulse indicator; the body scrolls internally at `max-height: min(46vh, 460px)` so long diffs remain readable.
- A new `watch(() => props.approval)` scrolls to the latest message only when the user was already at the bottom (never interrupting someone reading history), plus a "back to latest" button.

### 🗂 Answer clarification questions by clicking a direction

- New `utils/ask-options.ts`: `parseAskOptions(markdown)` parses `1. / 2. / 1、/ (1)`, `A.` and `-` style list items from the question, stripping fenced code blocks, normalising literal `\n` and removing markdown decorations.
- **Mis-detection guards**: at least 2 items, at most 6, average length ≤ 90 characters and raw block ≤ 400 characters — otherwise it falls back to the plain textarea.
- The clarification branch of `ChatApproval` renders option buttons; one click answers with the original numbering (`${mark}. ${plain}`), with a `picking` flag preventing duplicate submissions.
- The backend `AskClarificationTool` parameter description now insists that multiple directions be listed as `1./2./3.` lines — zero protocol change on the frontend, just better hit rate.

### 🎯 Skill hits show the real skill name

- Tag text changed from `🎯 {name}` to `🎯 命中技能：{name}`; `hitSkills` are cleaned before display (strip `**` and leading markers, turn bare IDs like `#12` into "技能 #12", de-duplicate).
- `utils/skill-hit.ts`: new `cleanSkillName()`; the `parseSkillHitsFromSummaries` regex changed from `(.+)$` to `/🎯\s*命中技能\s*[:：]?\s*\*{0,2}\s*([^\n]+)/` — summaries ending with `\n\n` previously made the whole match fail, which is exactly why the tag showed `XXX`.
- `App.vue` adds `skillNameMap` / `ensureSkillNameMap()`: lazily fetches the skill list once to build a `#id → name` map (no retry on failure), `setConvMessages()` applies `withSkillNames()`, and `watch(skillNameMap)` backfills already-rendered history. Unresolved IDs render as "技能 #12" instead of a bare number.

### 📝 Release workflow: Release notes now include the change list

- The body in `.github/workflows/release.yml` used to be a hard-coded template with download instructions and the macOS note only — **it never contained the actual changes** (that is why the Release page looked like it had "no release notes"). The create-release job now checks out the repo and extracts the current version's section from `CHANGELOG.md` with `awk`, appending it to the Release body; if extraction fails it falls back to the CHANGELOG link.
- Also fixed the Windows asset name in the body: it said `CodeCraft-Setup-x.y.z.exe` while the real asset is `CodeCraft.Setup.x.y.z.exe`.

### 🧾 Version bump

- Backend: `3.0.3` → `3.0.4` (`pom.xml`, artifact `code-craft-3.0.4.jar`)
- Classic frontend: `3.0.3` → `3.0.4` (`frontend/package.json` + lock)
- v3 frontend: `3.0.3` → `3.0.4` (`frontend-v3/package.json` + lock)
- Electron: version and `extraResources` jar path → `3.0.4` / `code-craft-3.0.4.jar`
- MCP Server handshake version: `3.0.3` → `3.0.4` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) headers, DEV_QUICKREF / RELEASE_CHECKLIST(_EN) build commands and the FAQ version example are unified at v3.0.4

### ⚠️ Upgrade notes

- **No database schema changes**, but there are backend changes (prompt-optimization response shape, clarification prompt) — **install the new package over the old one**; replacing only the frontend static files is not enough.
- The auto-update fix in the main process only takes effect with a new package: the main process of 3.0.3 and earlier still has the old logic and may still offer a stale installer if one is lying around — installing 3.0.4 restores correct behaviour.
- File-link resolution relies on `GET /api/project/read` and `/api/project/resolve`; the working directory follows the current settings (conversation override > agent work dir > global setting). If a link still fails, please report the candidate paths shown in the error.

---

## [3.0.3] - 2026-10-20

> Stability release: finds and fixes the real culprit behind "expanding long reasoning freezes the app"
> (O(n²) backtracking in the markdown local-path regex), adds proper loading / error / scroll-anchor
> feedback to paginated chat history, redirects to the login page when the session expires, renders
> attachments on user messages, and fixes the auto-updater installing a stale package.
> Version numbers are unified at 3.0.3; no backend API or schema changes.

### ⚡ Long reasoning freeze (root cause: regex backtracking)

The previous release blamed "too frequent rendering" and only added throttling plus length caps — a band-aid. This release pins down the real culprit and removes it:

- **Root cause**: the local-path detector in `utils/markdown.ts` used `PATH_RE` with `[^...]*[\\/]` — "any-length prefix + a slash". On a **long single run of text with no slash at all** (typical for long Chinese reasoning, which rarely contains paths) it backtracks at every position and degrades to O(n²). Measured on plain Chinese text: 2k chars 51ms, 8k chars 774ms, 16k chars 2721ms, 32k chars **10697ms**, and ~40s for 60k chars — exactly the "click to expand and it dies" feeling.
- **Why only expansion froze**: historical reasoning is lazily rendered (`p.html` stays empty), so the markdown + path pass ran synchronously inside `processHtml` the moment you expanded, concentrating all the cost in that single click.
- **Fix**: two-stage linear matching — `PATH_CANDIDATE_RE` splits on whitespace (O(n)), then a `^`-anchored `PATH_WORD_RE` validates each token; `splitTextByFilePath` also short-circuits when the text contains neither `\` nor `/`. After the fix: 32k chars **1ms**, 160k chars 5ms, 76k chars with 6000 paths 46ms. All 10 behaviour-parity cases pass (Windows absolute paths, relative paths, multiple paths per line, URL exclusion, bare filenames not misdetected, trailing punctuation).
- **Highlight fallback**: `highlight.js` is synchronous CPU work (328ms for 3000 lines of Java), so a 20k-char threshold was added — `PROC_HIGHLIGHT_LIMIT` for reasoning, `HISTORY_HIGHLIGHT_LIMIT` for historical message bodies. The streaming render cap `FLUSH_RENDER_LIMIT` dropped from 120k to 20k chars.
- Previous optimisations are kept: lazy rendering of historical reasoning, zero DOM when collapsed (`v-if`), 15k streaming / 60k per-message chunking, and token estimation cached per message fingerprint.

### 🐞 Paginated chat history

- **Loading and error states**: `ChatView` gains `loading` / `loadingMore` / `loadError` props. Switching conversations no longer flashes the "start a new chat" empty state while the page request is still in flight; a failed load no longer pretends to be an empty conversation — it shows an error icon, the reason, and a **Retry** button (`reload` event).
- **Top-of-list feedback**: the placeholder shown when scrolling to the top now switches to "Loading earlier messages…" while the request is running, instead of appearing unresponsive.
- **Scroll-anchor compensation**: `requestMore()` records `scrollHeight` / `scrollTop`; when data arrives, `nextTick` recomputes `scrollTop` from the height delta to pin the viewport to the message the user was reading, then `requestAnimationFrame` corrects once more (markdown and highlighting keep growing the content on the next frame). Local window expansion (`showEarlier()`) also corrects a second frame, and only when the offset exceeds 2px, to avoid jitter. `prependAnchor` was moved above the watcher to avoid a TDZ error.
- Pagination cursors are now per-conversation (`cursorMap` / `hasMoreMap`), so a slow request from a previous conversation can no longer overwrite the new one; `chatLoadError` is separate from `chatError` (pagination failure vs. send failure / interrupted task).

### 🔐 Session expiry redirects to login

- `utils/http-client.ts` gains `notifyUnauthorized(reason)`: clears the token and fires the router-registered unauthorized callback so the app navigates to the login page.
- The 401 branch in `utils/sse-client.ts` used to only call `clearAuthToken()` (UI stayed put, subsequent requests kept failing); it now calls `notifyUnauthorized('Login expired, please sign in again')`.
- `App.vue`'s stream-consumer `catch` returns early on `HTTP 401` / "login expired" instead of also showing a "send failed" toast, so no red error text lingers on the login page.

### 📎 Attachments on user messages

- The user bubble now renders attachments: images as 48×48 thumbnails (click to open the lightbox), documents as file chips (click to download; legacy attachments with `id=0` show a "cannot download" hint).
- `ChatMessage` exports a `MessageFileAsset` type and `ChatMessageModel` gains `fileAssets`; `App.vue` adds `loadMessageFileRefs()` — it calls `GET /api/files?conversationId=X&withRefs=true`, groups files by `file_reference.messageId`, attaches them to the matching messages, and lazily fetches `preview` blobs for image thumbnails. Attachments just sent are attached immediately without waiting for a refresh.

### 🔄 Auto-update: installer version check

- `VersionCard`'s `downloadReady` no longer relies on `status === 'done'` alone; it compares the downloaded package version with the detected latest version (leading `v` stripped).
- If a package for **another version** is already on disk when a new release is detected, the download state is invalidated and the UI asks the user to download again. This fixes "downloaded 3.0.1 earlier, 3.0.2 is now out, but the button still offers Install 3.0.1".
- When an older main process does not report `download.version`, the state is treated as mismatched — better to re-download than to install the wrong package.

### 🧾 Version sync

- Backend: `3.0.2` → `3.0.3` (`pom.xml`, artifact `code-craft-3.0.3.jar`)
- Classic frontend: `3.0.2` → `3.0.3` (`frontend/package.json` + lock)
- v3 frontend: `3.0.2` → `3.0.3` (`frontend-v3/package.json` + lock)
- Electron: version and `extraResources` jar path → `3.0.3` / `code-craft-3.0.3.jar`
- MCP Server handshake version: `3.0.2` → `3.0.3` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) headers, DEV_QUICKREF / RELEASE_CHECKLIST(_EN) build commands, and the FAQ version example are unified at v3.0.3

### ⚠️ Upgrade notes

- **No backend API or database schema changes**; just replace the installer. Users on 3.0.2 can install over it directly.
- The freeze fix and attachment rendering are frontend-only and must ship with the package: the desktop app loads `v3-static/` from inside the jar, so a page refresh alone may not pick them up.

---

## [3.0.2] - 2026-10-20

> Fix release: a batch of v3 chat-page defects (disjointed top-bar colours, stale balance,
> working-directory switch having no effect, page freeze on very long reasoning) plus two
> features that only the classic UI had — "skill hit" badges and the Git commit-history panel.
> The Provider-switch semantics are also corrected. Version numbers are unified at 3.0.2;
> no backend API or schema changes.

### 🔧 v3 chat page fixes

- **Balance refreshes after every turn**: it used to be queried only when entering the chat page or switching Provider, so the number never moved after a reply. `onSend`'s `finally` now forces a refresh (including background sessions and manual stops); a failed query keeps the last successful value instead of blanking it.
- **Working-directory switch now really applies**: switching folders in the file tree used to change only that panel's `localRoot`, while chat requests kept the old `workDir`. It now asks:
  - "Set as working directory" → writes a session-level override + `settingsStore.projectRoot`, then `PUT /agent-configs/{id}/runtime` and reloads the agent list — AI file operations, Git, terminal and relative-path resolution all follow;
  - "Browse only" → only the file-tree scope changes.
  - `chatProjectRoot` priority is now "session override > agent config > persisted `settingsStore.projectRoot`", matching the classic UI.
- **Top bar and main area share one colour**: under a wallpaper, `.cc-header` (the row holding Files / Git / Terminal) drops its 62% card tint and simply reuses the main column's paper surface; the Electron 32px title-bar right segment mirrors the page's two layers (`--bg-solid` 50% + paper 40%). Previously the 62% card layer composited ~30% darker than the main area in dark mode, leaving a disjointed dark band at the top.
- **Settings that never took effect now do**:
  - window opacity is wired to `electronAPI.setWindowOpacity` (it used to change a store number only);
  - UI density is written to `<html data-density>` and overrides `--sp-*` / `--header-h` in `tokens.css` (it used to be a demo-only local ref);
  - switching the theme now also calls `electronAPI.setTheme`, so the native window-button colours follow.
- **Provider-switch semantics corrected**: `providerCode` is written back only when the user actually changed the binding. Previously even an "execution mode only" apply pinned "follow default Provider" to a concrete code.

### ⚡ Chat-history loading (no more freezes on long reasoning)

- **Lazy rendering of historical reasoning**: `chat-mapper` no longer runs `renderMarkdown(thinking)` for every message (tens of thousands of characters × a dozen messages = hundreds of thousands parsed synchronously — the main cause of "opening an old session freezes"). Only the raw text is kept and `ChatMessage` renders it on demand with a per-text cache.
- **Zero DOM while collapsed**: the reasoning block switched from "content always in the DOM + CSS `display:none`" to `v-if="procOpen"`, matching the classic `getThinkingVisible` behaviour, so thousands of hidden nodes are no longer attached.
- **Segmented rendering for very long reasoning**: a single block renders only the last 60k characters by default; earlier content is loaded explicitly via a "Render full reasoning (N chars)" button. During streaming, blocks over 30k characters skip per-frame rendering; on completion, blocks over 120k skip the full render (avoiding the multi-second highlight.js cost).
- **Context-token estimate cache**: per-message estimates are cached by "message id + content-length fingerprint", so paging / switching sessions only recomputes changed messages instead of walking every loaded message again.

### 🎯 New: skill hit badges

- The reasoning row of an assistant message shows `🎯 skill name` pills for skills that were **actually executed** in this turn (only `skill action=load` counts, not "matched in the skill catalogue"); the badge still shows when there is no reasoning text at all.
- Two data channels: the `🎯 命中技能: xxx` summary in `tool_call_start.summaries` (primary) and `【技能详情】xxx (ID:n)` inside the tool output (fallback).
- **History replay**: after a refresh or session switch the same information is re-derived from the raw tool output, so older sessions keep showing their skills.
- Parsing lives in the new `frontend-v3/src/utils/skill-hit.ts`, shared by the live stream and history replay.

### 📜 New: Git commit-history panel

- A new "Commit history" section in the Git panel's collapsible area parses the `git log --oneline` text returned by `GET /api/git/log` into "short hash (monospace, accent) + subject".
- Clicking a row copies the full 40-character hash; "Load more" adds 20 entries per click; after a successful commit the section **auto-expands and refreshes** so the new commit is immediately visible; panel refreshes (commit / pull / rollback) also update it while expanded.

### 🧾 Version bumps

- Backend: `3.0.1` → `3.0.2` (`pom.xml`, artifact `code-craft-3.0.2.jar`)
- Classic frontend: `3.0.1` → `3.0.2` (`frontend/package.json` + lock)
- v3 frontend: `3.0.1` → `3.0.2` (`frontend-v3/package.json` + lock)
- Electron: version and `extraResources` jar path → `3.0.2` / `code-craft-3.0.2.jar`
- MCP Server handshake version: `3.0.1` → `3.0.2` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) headers, DEV_QUICKREF / RELEASE_CHECKLIST(_EN) build commands, and the FAQ version example are unified at v3.0.2

### ⚠️ Upgrade notes

- **No backend API or database changes** — replacing the installer is enough; users on 3.0.1 can install over it directly.
- Frontend changes ship with the package: the desktop app loads the `v3-static/` build inside the jar, so a plain page refresh may not pick them up.

---

## [3.0.1] - 2026-10-19

> Patch release: the v3 frontend's wallpaper now actually shows through **across the whole UI**
> (L21) instead of only the three outer shell containers; the desktop 32px title-bar strip is
> now painted by the frontend in the page's own colours (L22); version numbers are unified at
> 3.0.1 and `scripts/sync-version.sh` is fixed. No backend API or schema changes.

### 🖼 Wallpaper transparency across the whole UI (v3)

- **Problem**: with a wallpaper set, only the sidebar / top bar / main content area were translucent. Message bubbles, the composer, cards, list rows and drawers stayed fully opaque, so stacking them hid the wallpaper completely — users saw "I set a wallpaper but can't see it".
- **Approach (retarget tokens, not individual components)**: `tokens.css` now exposes 5 opaque base colours (`--bg-solid` / `--bg-sub-solid` / `--card-solid` / `--card-2-solid` / `--accent-soft-solid`) and the semantic variables reference them, so **behaviour is pixel-identical when no wallpaper is set**; `app.css` §37 rewrites those 5 surface colours to translucent values via `color-mix()` under `.cc-shell.has-bg`, covering all 283 background references at once — components added later can't be missed.
- **Four layers** (wallpaper → content sheet → card → overlay): shell 62%–74% + backdrop blur; content sheet 40% (30% in light theme); cards 64% (58% in light theme); drawers 94%, popovers/dropdowns 90%, and code / log / diff / editor reading surfaces 96%.
- **Wallpaper luminance correction**: `.cc-app-bg::after` darkens the wallpaper by 60% in dark theme and lightens it by 32% in light theme, so light text on a bright photo remains readable; the correction fades together with the opacity slider.
- **Fallbacks and exceptions**: `@supports not (color-mix)` falls back to solid colours; Toast / Confirm / Prompt / Lightbox stay solid because they are teleported to `body` (outside `.cc-shell`) — topmost feedback must stay crisp.
- **Verified**: automated audit across 18 pages × dark/light = 36 runs, **0** large opaque elements remaining.

### 🪟 Desktop 32px title strip now matches the page (v3)

- **Problem**: with `titleBarStyle: 'hidden'`, v3 reserves the top 32px via `.cc-shell { padding-top: 32px }`. That strip only showed the bare wallpaper layer, while the sidebar below it is 74% card colour + blur and the header 62% — the strip ended up one shade brighter, looking like "a piece of the shell glued on top".
- **Approach**: the strip is now painted by the frontend in two segments — `.cc-titlebar__side` aligns with the sidebar layer and `.cc-titlebar__main` with the header layer (two stacked fills: `--bg-solid` at 40%/30% underneath, then 62% card colour, matching the compositing order of `.cc-chat__main` + `.cc-header`). Collapsed sidebar (`cc-sidebar-collapsed`), the login page (`is-plain`) and the no-wallpaper case each have their own branch; `<html>` now carries `cc-has-bg` / `cc-sidebar-collapsed` so the strip (outside `.cc-shell`) can read the state.
- **Shell stays neutral**: `TITLE_BAR_THEME.color` in `electron/main.js` remains fully transparent and only drives the window-control symbol colour (this release only adds comments documenting the intent); the classic frontend keeps its own `.electron-titlebar-drag` + 32px scrim. Each version paints its own strip — no version has to compromise for the other's palette.
- **Verified**: real Electron window, pixels sampled via `capturePage` — dark/light × wallpaper on/off × collapsed sidebar × login page, 7 scenarios; the strip differs from the page below by ≤ 8 levels (expected within the wallpaper's vertical gradient).

### 🔧 Tooling

- **Fixed `scripts/sync-version.sh` failing to read the version**: it looked for `<artifactId>codecraft</artifactId>` while `pom.xml` actually declares `<artifactId>code-craft</artifactId>` (with a hyphen), so running it without arguments always failed. The matcher is fixed and `tr -d '\r'` strips the CRLF tail from the extracted version.
- **Widened the sync scope**: previously only `electron/package.json`; now the electron / frontend / frontend-v3 `package.json` files plus the top-level `version` of their `package-lock.json` (only the two root nodes in each lock file — dependency versions under `node_modules` are untouched).
- **Documented the manual steps**: the Java constant `CodeCraftMcpServer.SERVER_VERSION`, the README badge and the docs version headers can't be changed safely by the script, so it now prints a reminder.

### 🧾 Version bump

- Backend: `3.0.0` → `3.0.1` (`pom.xml`, artifact `code-craft-3.0.1.jar`)
- Classic frontend: `3.0.0` → `3.0.1` (`frontend/package.json` + lock)
- v3 frontend: `3.0.0` → `3.0.1` (`frontend-v3/package.json` + lock)
- Electron: version and `extraResources` jar path → `3.0.1` / `code-craft-3.0.1.jar`
- MCP Server handshake version: `3.0.0` → `3.0.1` (`CodeCraftMcpServer.SERVER_VERSION`)
- Docs: README(_EN) badge, ARCHITECTURE / DEEPSEEK_SERVICE_IMPL / LLM_PROVIDER_SYSTEM / TOOL_SYSTEM(_EN) headers, and the DEV_QUICKREF / RELEASE_CHECKLIST(_EN) build-command examples unified at v3.0.1

### ⚠️ Upgrade notes

- **No backend API or database schema changes** — just replace the installer; users on 3.0.0 can install over the top.
- The wallpaper and title-strip work are pure frontend styling, but a page refresh alone does **not** necessarily pick them up: the desktop app serves the prebuilt `v3-static/` bundle from inside the jar, so the package has to be rebuilt.

---

## [3.0.0] - 2026-10-19

> Major release: the brand-new v3 frontend (`frontend-v3/`) ships alongside the classic one
> (`frontend/`) with a runtime switcher; the Version & Updates page (F06) is added and all
> version numbers are unified at 3.0.0.
>
> **Rebuild addendum (republished under the same version)**: startup optimizations for slow
> machines (async P2P startup + JVM/Spring tuning + AppCDS class archive) and the backup-import
> limit raised from 64MB to 500MB. Functional behaviour is unchanged from the first build.

### ⚡ Startup performance (slow disks / low-end machines)

Measured against a real slow-machine log (`Started ... in 68.281 seconds`):

- **P2P moved off the startup critical path**: `ConnectionManager.start()` now runs asynchronously
  after `ApplicationReadyEvent` instead of inside the `@Bean` factory method. TLS init + Netty port
  binding (3.3s + 5.3s measured) no longer block Spring context refresh; `/api/p2p/status` reports
  `running=false` until it is ready.
- **Removed two counter-productive JVM flags**: `-XX:TieredStopAtLevel=1` (Spring's reflection-heavy
  startup is slower when pinned to C1) and `-XX:+UseSerialGC` (JDK 17 ergonomics already picks a
  suitable GC; forcing Serial limits G1's parallel collection on 8GB machines).
- **SpringDoc disabled on desktop**: `--springdoc.api-docs.enabled=false`, `--springdoc.swagger-ui.enabled=false`.
- **Hikari `minimum-idle` 5 → 1**: four fewer H2 connections opened at startup.
- **H2 `WRITE_DELAY=2000`**: coalesces the fsyncs triggered by 100+ DDL statements in `schema.sql`.
  Trade-off: a hard kill may lose up to 2 seconds of writes.
- **AppCDS class archive (automatic, self-adapting)**: 20 seconds after the first launch a background
  warm-up process writes `runtime/cds/codecraft.jsa`; subsequent launches reuse it via
  `-XX:SharedArchiveFile`. Measured on the same machine: **7.12s → 5.54s (-22%)**. The archive is
  rebuilt automatically when the jar fingerprint changes and silently falls back via `-Xshare:auto`
  if it is unusable. Backend adds `--app.cds-warmup=true` for this purpose.

### 📦 Backup import limit: 64MB → 500MB

- `spring.servlet.multipart.max-file-size` → **500MB**, `max-request-size` → 520MB,
  `server.tomcat.max-swallow-size` → 520MB (so oversized requests still receive an error response
  instead of a connection reset).
- `/api/system/import-data` now streams via `file.getInputStream()` instead of `getBytes()`, avoiding
  a second in-heap copy of a 500MB upload.
- Both frontends (v3 `DataImportCard`, classic `SystemSettingView`) accept up to 500MB and report the
  actual overshoot instead of failing silently.
- **Clearer import failure message**: an interrupted upload now reports the file size and likely cause
  (old 64MB server limit / backend exited) instead of a generic "is the backend running?".

### 🛠 Misc

- `docs/FAQ.md` gains Q20 (per-stage startup breakdown, the five optimizations, hardware checklist).

### 🎨 New: v3 frontend (`frontend-v3/`, served at `/v3/`, default entry)

- **Rewritten stack**: Vue 3.5 + Vite 8 + TypeScript + Pinia (3 stores) + hash router; no UI component library — a self-built `cc-` design system (1px outlined cards, line icons, hover-revealed actions, light/dark themes).
- **All 19 pages wired to real APIs** (no demo data left): chat, agents, skills, MCP, scheduled tasks, lessons, database connections, files, logs, data management, P2P, users, menu permissions, providers, appearance, settings hub, profile, version & updates, login.
- **Chat page parity**: markdown + highlight.js rendering (`diff` coloring, filelist / cmd cards), structured tool-result cards, independently scrolling thinking area, image lightbox (zoom/drag/multi-image), three approval modes (permission / clarification / iteration confirm +10/+20/+50), task checklist with priority & blocked-by, per-turn "rollback this turn's changes", regenerate (deletes and re-sends for real), supplement request injection, context-token accounting, `full` / `compact` context mode and runtime provider switching, multi-conversation parallel streams (background streams survive navigation), sub-agent panel (polls `sub_agent_log`), P2P chat & file transfer, right-side workspace (multi-tab + split panes + embedded web + code editor + Git client + xterm terminal).
- **Static preview `preview.html`**: an isomorphic static prototype kept on the dev machine (not shipped in this repo).
- **Silent login removed**: v3 uses a real login page (`/login`), supports logout, auto re-login after password change, and redirects 401s back to login with the original path preserved.

### 🔄 New: Version & Updates page (F06)

- **New page `/about`** (Settings → System configuration): header + version matrix (client version / backend version / build time / runtime / last check / backend PID) + update card + update settings + update-policy notes.
- **New backend endpoint `GET /api/system/version`**: returns app name, version, build time, Java version, OS and PID; **no admin check** (no sensitive data, every user should see the version). The version is injected from `application.yml` via Maven resource filtering (`@project.version@`) with a built-in fallback when the placeholder is not replaced.
- **Reuses the existing Electron update pipeline** (`electron/update-manager.js` + `electronAPI.update` from `preload.js`, zero changes): check (GitHub Releases, 6-hour cache + 30s manual interval), download with progress (mirror acceleration with direct fallback), one-click install (Windows installer / macOS dmg / Linux reveal), open release page.
- **Safe degradation in browsers**: without `electronAPI` the card becomes read-only with an explanatory note, the settings block turns into read-only text, and "Check for updates" shows a toast instead of throwing.
- **Two deliberate choices**: (1) client version and backend version are shown separately (replacing only the jar without reinstalling the client makes them diverge — merging would hide that); (2) release notes are rendered as markdown (`html:false` prevents XSS, external links get `target=_blank`).
- **Data cleanup hook**: after "Reset all data" succeeds, `clearLocalData()` wipes upgrade backups / downloaded installers / update cache so the reset is truly complete (no-op in browsers).

### 🔧 Backend

- New `GET /api/system/version` (see above).
- `application.yml` gains `app.version` / `app.build-time` (Maven resource filtering).
- `SystemController` injects the values via `@Value` and falls back to `3.0.0` when placeholders are unreplaced.
- Version bump: `pom.xml`, `CodeCraftMcpServer.SERVER_VERSION` (MCP handshake version).

### 🖥️ Desktop

- `electron/package.json` version and bundled jar path synced to `code-craft-3.0.0.jar`.
- Keeps the previously fixed macOS lifecycle handling (single-instance lock, closing the window keeps the backend alive, `activate` recreates the window with self-healing retries, minimal app menu restoring `Cmd+Q`).
- **Fixed: upgrade install could leave the app broken (important)**. `customInit` in `electron/installer.nsh` now releases file handles in three steps: graceful `CodeCraft.exe` shutdown (triggers `before-quit` → `stopBackend`) → forced kill of `CodeCraft.exe` → fallback cleanup of any `java.exe` whose command line contains `codecraft.jar`. Previously the installer killed nothing: while `codecraft.jar` / `app.asar` were locked, NSIS **silently skipped** writing them yet still showed "Installation complete", so the old jar kept running; the leftover java also held port 8084 and the H2 file lock, making the new client fail with "backend failed to start: backend startup timed out". Cleanup matches only `java.exe` with `codecraft.jar` in its command line, so other JVMs such as IntelliJ IDEA are never touched.
- **Fixed: startup self-healing**. `main.js` now detects the backend generation (`none` / `current` / `legacy` / `foreign`): a legacy backend left over from an older version is stopped before starting a new one; if the port is held by a non-CodeCraft program the owner PID is reported instead of blindly spawning a java process that is doomed to hang; the timeout message now includes the port owner and the backend log path. A new `scripts/fix-startup.bat` lets affected users clean up leftover processes in one click.
- **Fixed: no evidence at all when startup fails**. The java child process's stdout / stderr used to go only to `console.log`, which a packaged Windows GUI app simply **throws away** (no console attached). As a result, a "java never started" failure surfaced to users as "port 8084 is free, the version is correct, and the log is empty" — nothing to investigate. The child output is now persisted verbatim to `runtime/logs/backend-console.log` (header records platform / app version / Java path / JAR path / working directory), and the last 30 lines are embedded in the native failure dialog; each step of `findJava()`'s fallback chain (bundled JRE → `JAVA_HOME` → system `PATH`) is logged as well; a `java -version` pre-check now runs before spawning, so an unusable Java is reported with a readable reason.
- **Fixed: slow-starting machines were mistaken for failed startups (root cause confirmed by real logs)**. The log shows the backend starting normally, just ~40 s per step: `18:52:20` start → `18:53:01` Tomcat init (41 s) → `18:53:39` parser registration (79 s) → still not finished at `18:53:56` (96 s+). The culprit is **antivirus real-time scanning** of the 108 MB `codecraft.jar`: every class read gets scanned, making startup roughly 10× slower. The previous 90-second limit therefore declared a perfectly healthy startup a failure — the log the user saw simply stopped mid-way. The wait is now up to 300 s, the splash shows "first launch is slow" after 60 s, and the progress bar stops at 92% instead of pretending to finish; a process that actually exits still fails immediately. **Adding the install directory to the antivirus whitelist is the most effective speedup.**

### 🧾 Version sync

- Backend: `2.0.4` → `3.0.0` (`pom.xml`, artifact `code-craft-3.0.0.jar`)
- Classic frontend: `2.0.4` → `3.0.0` (`frontend/package.json` + lock)
- v3 frontend: `3.0.0` (`frontend-v3/package.json`, aligned in this release)
- Electron: `2.0.4` → `3.0.0` (`package.json` + lock + `extraResources` jar path)
- MCP Server handshake version: `2.0.4` → `3.0.0`
- Docs: README(_EN) / BUILD_AND_RUN(_EN) / CHANGELOG(_EN) / docs (ARCHITECTURE, DEEPSEEK_SERVICE_IMPL, LLM_PROVIDER_SYSTEM, DEV_QUICKREF, RELEASE_CHECKLIST) unified at v3.0.0

---

## [2.0.4] - 2026-10-18

### 🌋 New: Volcengine Ark Provider (chat / vision / balance / web search & fetch)

- **`VolcengineArkClient`** (template `volcengine`, aliases `ark` / `doubao`): endpoint resolution tolerant of baseUrl with/without `/api/v3` or a full `/chat/completions` path; `thinkingMode` maps to Ark `thinking.type` (`non-thinking→disabled`, `thinking / thinking_max→enabled`, `auto→auto`); `reasoning_effort` is only sent for `deepseek-v4` models to avoid `400 InvalidParameter`.
- **Vision**: `FileVisionService` blocks Ark-hosted `deepseek-*` text models up-front; `doubao-seed` / `vision` / `-vl` models pass. The adapter normalizes OpenAI-style `image_url.detail=auto` to `high` (Ark only accepts low/high/xhigh). Images fall back to base64 `image_url` blocks (Ark has no Files API support here).
- **Balance**: new `VolcengineBillingClient` calling Billing Center `QueryBalanceAcct` with a self-implemented **V4 HMAC-SHA256 signature**; `ProviderBalanceService` now supports multiple platforms and the VO exposes available/cash/credit/frozen/arrears fields.
- **Web search**: new `VolcengineSearchApiClient` (Doubao Search Custom edition). `web_search` prefers it and falls back to Bing/Baidu; `web_fetch` gains a best-effort "search body" channel and falls back to Jina/local fetching.
- **Data model**: new optional `llm_provider.extra_config` column (auto-created via `ALTER TABLE` at startup) for platform credentials; the provider list API masks secrets (`accessKey` / `secretKey` / `searchApiKey` / `apiKey` / `token`).

### 🔧 Improved: existing adapters aligned with current APIs

- **`AnthropicClient`**: fixed the extended-thinking parameter conflict — `max_tokens` (16000) is now strictly greater than `budget_tokens` (8000) and `temperature` is dropped in thinking mode (Anthropic requires 1); normal cap 4096 → 8192.
- **`OpenAIClient`**: reasoning-model detection covers o1/o3/o4 and gpt-5 families; default output 4096 → 8192, reasoning models use `max_completion_tokens` (16384).
- **`OllamaClient`**: no longer strips `tools` (Ollama 0.4+ supports function calling); adds `think=true` mapping (0.6+ reasoning models); `temperature` merges into `options` instead of overwriting.

### 🔎 Added: MiniMax / Xiaomi MiMo capabilities

- **`MiniMaxCodingPlanClient`**: web search (`/v1/coding_plan/search` → `organic[title/link/snippet/date]`), image understanding (`/v1/coding_plan/vlm`), Token Plan quota (`/v1/token_plan/remains`; note `current_interval_usage_count` actually means *remaining*).
- **`ProviderBalanceService`** now covers four platforms: DeepSeek (balance), Volcengine (balance), MiniMax (quota, `balanceType=quota`), MiMo (console-cookie balance, ~24h validity with an explicit re-paste hint).
- **`ProviderBalanceVO`** gains `balanceType` plus quota fields (`remainingPercent` / `remainingCount` / `totalCount` / `resetAt` / `planName`); the chat page renders quota as "💰 额度 67%".
- **Vision compatibility**: MiMo v2.5 and MiniMax M3/VL models are supported; `AbstractLLMClient.stripImageDetail` removes the undocumented `image_url.detail` field for MiMo / MiniMax.
- **Not implemented (honest scope)**: MiniMax exposes no public web-fetch API and MiMo none for search/fetch, so `web_fetch` keeps the Jina/local pipeline; MiMo cash balance has no OpenAPI and only works via console cookie.

### 🐱 New: Qwen (Alibaba Model Studio / DashScope)

- **`QwenClient`** (template `qwen`, aliases `dashscope` / `tongyi`): OpenAI-compatible endpoint with smart resolution (`/compatible-mode/v1/chat/completions`), `enable_thinking` + `thinking_budget`, chat-level `enable_search` via `extraConfig.enableSearch`, and `image_url.detail` removal for DashScope.
- **`AliyunBillingClient`**: Billing `QueryAccountBalance` with a self-implemented RPC-style **HMAC-SHA1 signature**; credentials via `extraConfig.accessKey` / `secretKey`.
- **`FileVisionService`**: Qwen-VL / Qwen3-VL / Omni allowed, text-only `qwen-plus` / `qwen-max` blocked up-front.
- Qwen has **no structured web-search API** (its `enable_search` is chat-level), so the `web_search` tool keeps Bing/Baidu.

### 🔌 Refactor: OpenAI / Anthropic become "protocol contract" adapters

- **`OpenAIClient`**: endpoint auto-resolution (bare host → `/v1`, existing `/v1` not duplicated, full URLs as-is); parameter tiering (only the official host receives `max_tokens` / `reasoning_effort`; third-party services get neither); model-key normalization (`openai/gpt-4o`, `azure/o3-mini`); reasoning models still switch to `max_completion_tokens` and drop `temperature`.
- **`AnthropicClient`**: endpoint auto-resolution (`/anthropic` compatibility layers → `/anthropic/v1/messages`); **new image protocol conversion** (`image_url → image/source`, data URLs → base64, http(s) → url); `thinking` is only sent when enabled; `max_tokens` overridable via `extraConfig.maxTokens` and widened to `budget + 8192` in thinking mode.

### 🎯 New: GPT (OpenAI official) adapter + adapter selection notes

- **`GptClient`** (template `gpt`, aliases `gpt-official` / `chatgpt`), strictly separated from `openai`:
  - always sends `max_completion_tokens` (8192 normal / 16384 reasoning; injected `max_tokens` is converted) — `max_tokens` is deprecated and GPT-5 / o-series return 400;
  - model-aware `reasoning_effort`: GPT-5 supports `none`/`minimal`, o-series rejects `none`; `thinking→medium`, `thinking_max→high`, explicit `low`/`high`/`xhigh` pass through;
  - removes `temperature` for reasoning models or active reasoning; streaming adds `stream_options.include_usage`.
- **`OpenAIClient`** returns to a pure protocol contract (no vendor-specific parameters).
- **Maintainability**: every adapter class (DeepSeek / Volcengine / Qwen / GPT / OpenAI / Anthropic / Ollama / MiMo / MiniMax) now carries a "适用范围（选型指引）" Javadoc block (applicable / not applicable / exclusive capabilities); `LLMClientManager` documents a template selection matrix; docs gained sections 4.9 (GPT vs OpenAI) and 4.10 (adapter selection matrix).

### 🖥️ Frontend

- Provider page: template dropdown adds Volcengine Ark, Qwen and GPT (openai / anthropic labelled as protocol contracts); new "Extended config" JSON input with validation; template labels/colors/icons for `volcengine` / `ark` / `doubao` / `qwen` / `dashscope` / `tongyi` / `gpt`.
- Chat page balance chip: supports DeepSeek + Volcengine + MiniMax + MiMo + Qwen, with `quota` type (percentage) and per-platform tooltips.

### ✅ Tests

- New `VolcengineAdapterTest` (32 assertions), `MiniMaxAdapterTest` (29), `QwenAdapterTest` (58), `GptAdapterTest` (31); `SearchToolLogicTest` (16) and `DeepSeekToolsApiClientTest` (26) regressions pass.

### 🔖 Version bump (2.0.3 → 2.0.4)

- Backend: `2.0.3` → `2.0.4` (pom.xml)
- Frontend: `2.0.3` → `2.0.4` (package.json + package-lock.json)
- Electron: `2.0.3` → `2.0.4` (package.json + package-lock.json, packaged jar path synced to `code-craft-2.0.4.jar`)
- MCP Server handshake version: `2.0.3` → `2.0.4` (`CodeCraftMcpServer.SERVER_VERSION`)
- Build artifacts: `code-craft-2.0.3.jar` → `code-craft-2.0.4.jar`
- Docs: README(_EN) / BUILD_AND_RUN(_EN) / CHANGELOG(_EN) / docs (ARCHITECTURE, DEEPSEEK_SERVICE_IMPL, LLM_PROVIDER_SYSTEM, DEV_QUICKREF, RELEASE_CHECKLIST, etc.) synced to v2.0.4, provider lists now include GPT / Qwen / Volcengine Ark

---

## [2.0.3] - 2026-10-17

### 💬 Fixed: Chat Rendering Overlap / Misplacement / Slow Long Conversations

- **New backend "by round" cursor pagination endpoint** `GET /conversation/{conversationId}/messages/page?beforeId=&rounds=`:
  - Uses `role=USER` (excluding `desktop_inject` messages) as round boundaries, so boundaries always fall on user questions and `processMessageGroups` never aggregates across pages;
  - Returns the latest 5 rounds by default (`rounds` max 50); response carries `messages` (id ascending) + `hasMore` + `nextBeforeId`;
  - Cursor is `beforeId` (earliest message id of the previous page), avoiding offset drift when new messages are written.
- **Frontend switched to lazy loading**: first screen loads only the latest 5 rounds → scrolling to the top (`scrollTop ≤ 80`) loads 5 older rounds via `nextBeforeId`; pagination state is migrated when a local (`local-*`) conversation receives its real id.
- **Reading position no longer drifts after loading history**: `preserveScrollAfterPrepend` now compensates in both directions (`delta !== 0`) and skips compensation when the user is actively scrolling (offset > 48px).
- **Overlap / misplacement fixes**:
  - Virtual list is force-rebuilt per conversation (`:key="currentConversationId"`); message ids are globally unique (`user-` / `assistant-` / `reconnect-` + `localMsgSeq`) with a duplicate-id fallback;
  - Removed message enter animations and `transition: all` (animations during measurement cause wrong dynamic-list estimates); `min-item-size` 80 → 120;
  - New `v-track-msg-size` directive + `ResizeObserver`: real height changes (code block rendering / image loading / collapse) trigger a throttled (120ms, >1.5px delta) `forceUpdate()` self-heal, fixing scrollbar jitter and item misplacement;
  - Forced scroll-to-bottom after switching conversation / restoring an Agent snapshot (`scrollToBottomForce`: token cancellation + frame-by-frame stick-to-bottom + 3-frame height-stable check).
- **History loading no longer yanks the view to the bottom**: new `lastHistoryPrependAt` (500ms window) marker prevents "load history → message count changes → watcher treats it as a new message → force scroll".
- **`loadingMoreMessages` is now per-conversation** (`loadingMoreConvIds`): loading history in parallel conversations no longer blocks each other and the top hint no longer leaks across conversations.
- **Multi-agent parallel state fixes**:
  - `hasRunningTask` / `hasActiveStream` now cover four runtime sources (foreground stream `sendingStates` / background streams `backgroundStreams` / reconnecting `reconnectingConvIds` / active tasks `activeTaskMap`) — after switching Agents away and back, the "supplement request" and "stop task" buttons and the input loading state are restored;
  - `onStreamComplete` removes background-stream entries precisely by `abortController` (one conversation may host several background streams; the old removal by `convId` killed still-running streams and broke the stop button);
  - Background-task completion notifications now resolve the Agent name/avatar from the owning `agentConfigId` of that stream (previously the currently selected Agent, which showed wrong name/avatar under multi-agent parallelism).

### 🧠 Fixed: Isolated Tool-Call Sequences Causing HTTP 400 (Permanently Stuck Conversations)

- **New `ToolCallSequenceSanitizer` (idempotent / in-memory / copy-on-write / no DB writes)** sanitizes at the single request exit, replacing the historical "remove `assistant.tool_calls` only" patch (which turned persisted tool messages into orphan tool messages and still returned 400):
  - Drops orphan `tool` messages (no id-matching, unconsumed tool_call in the same round);
  - Removes `tool_call` entries without results one by one; clears `tool_calls` entirely if none has a result (the assistant degrades to plain text, content kept);
  - Drops assistant messages left with neither `content` nor `tool_calls`;
  - Removes illegal call entries (missing id / id `"null"` / duplicate id).
- **Wired into every request exit**: `ContextBuilder` (after conversion and again after compression/trimming), plus request-body building in `AbstractLLMClient` / `AnthropicClient` / `OllamaClient`; the old orphan-tool_calls patch in `ContextBuilder` was removed.
- **Write-side hardening**: `DeepSeekServiceImpl.appendToolResultMessages` appends a "[tool not executed]" placeholder tool message for every tool_call declared in the batch but missing a result (task cancelled / null result / result build failure), eliminating gaps at the source.
- **Regression tests**: new `ToolCallSequenceSanitizerTest` (36 assertions covering orphan tools, missing results, illegal ids, duplicate ids and idempotency).

### 🤖 Improved: Judge No Longer Hard-Terminates — The User Decides

- **Judge rejection / unparsable judge response / judge failure with no local progress / reaching the cumulative `MAX_JUDGE_GRANTED_ITERATIONS=100` cap** → all now ask the user through `ask_user` (`askType=iteration_confirm`) instead of terminating the task.
- **New "task iteration confirmation" panel**: shows the trigger, judge reason, current progress, current iteration (`n / max`) and cumulative extension (`x / 100`), with "continue +10 / +20 / +50 iterations" and "end task"; a 5-minute wait timeout ends the task and clears the pending question to avoid dangling state.
- After page refresh / task reconnect, the panel type is restored from the `【任务迭代确认】` question prefix instead of degrading into a normal follow-up question.

### 🔄 New: Desktop Auto Update (GitHub Releases)

- **New `electron/update-manager.js`**: checks GitHub Releases (`/releases/latest`, 6-hour cache + 30-second minimum manual interval to respect the unauthenticated 60 req/h limit) → in-app download with progress (mirror prefix acceleration with automatic direct fallback) → per-platform installation (Windows launches the installer and quits; macOS opens the dmg for drag-and-drop; Linux reveals the AppImage in the file manager).
- **New `electron/update-utils.js`**: semantic version comparison (supports `v` prefix / prereleases) and release-asset matching by platform + architecture (independently testable).
- **No data loss on upgrade (three layers)**:
  - Backend working directory (cwd) moved from the install directory to `userData/runtime`, with automatic legacy data migration, `legacy-backup` restore and fallback on failure;
  - Backend process is stopped before upgrading and `userData/runtime/data` is backed up to `userData/backups`;
  - New `electron/installer.nsh` (NSIS `customInit`): backs up the legacy data directory before the first upgrade so an over-install cannot wipe the database.
- **Frontend**: new `frontend/src/utils/update.ts` (IPC wrapper + per-platform guidance); `SystemSettingView` gained a "Version & Updates" card (current version / latest version / check / download progress / one-click install / auto-check on startup switch / open release page, with a graceful degradation hint in browsers); `Layout.vue` auto-checks 15 seconds after startup and shows a notification that navigates to the card.
- **Local data reset integration**: `clearLocalData` also clears `backups` / `legacy-backup` / installers / update cache.
- **preload additions**: `update.*` (getState / check / download / cancelDownload / install / openReleasePage / getSettings / setSettings / onAvailable / onDownloadProgress) and `clearLocalData`.

### 🌐 New: DeepSeek Official web_search / web_fetch APIs

- **New `DeepSeekToolsApiClient`**: enabled automatically when the Provider `baseUrl` host is `api.deepseek.com` and an API key is configured (third-party proxies / self-hosted compatible services are excluded to avoid leaking requests); reuses `LLMWebClientManager` auth headers, connection pool and retries:
  - `POST /v1/tools/search`: query / count / need_content, parsing `results[]` (title / url / snippet / summary / content / site_name / date / authority / rerank_score);
  - `POST /v1/tools/fetch`: url → title + Markdown content.
- **`SearchTool` / `WebFetchTool` now "official first, fallback on failure"**: on official API errors / timeouts / non-official Providers they fall back to the original pipeline (Bing/Baidu multi-source scraping, Jina/local fetching) so the tools always work; the official `WebFetchTool` path is only used for public addresses.
- **`AgentForkManager`**: child agents now set `ToolContext.setProviderCode(...)` so provider detection also works inside sub-agents.
- **Regression tests**: new `DeepSeekToolsApiClientTest` (26 assertions, main-method style).

### 🏷️ Version Numbers

- Backend: `2.0.2` → `2.0.3` (pom.xml)
- Frontend: `2.0.2` → `2.0.3` (package.json + package-lock.json)
- Electron: `2.0.2` → `2.0.3` (package.json + package-lock.json, packaged jar path synced to `code-craft-2.0.3.jar`)
- MCP Server handshake version: `2.0.2` → `2.0.3`
- Build artifacts: `code-craft-2.0.2.jar` → `code-craft-2.0.3.jar`
- Docs: README(_EN) / BUILD_AND_RUN(_EN) / CHANGELOG(_EN) / docs (ARCHITECTURE, DEEPSEEK_SERVICE_IMPL, TOOL_SYSTEM, LLM_PROVIDER_SYSTEM, DEV_QUICKREF, RELEASE_CHECKLIST, etc.) synced to v2.0.3

---

## [2.0.2] - 2026-09-24

### 🎨 New: Appearance Settings (Global Background Image / Window Opacity)

- **New "Appearance" drawer at the sidebar bottom** (AppearanceSettingsDrawer): upload a global background image (≤10MB) and the whole app (sidebar / content area / title bar) shows it through; three sliders for "background opacity / background blur / window overall opacity" plus "Reset to defaults"
- **Backend**: new BackgroundStore (files under `data/backgrounds/`) and AppearanceController — `POST /api/appearance/background` (auth required) uploads and returns a URL; `GET /api/appearance/file/{name}` is token-free for CSS/img references
- **Frontend**: App.vue gains a fixed global background layer; style.css gains the `html.has-app-bg` translucent rule chain (root containers transparent + semi-transparent panels on pages); appearance settings persisted (bgImageUrl / bgOpacity / bgBlur / windowOpacity)
- **Electron**: preload exposes `setWindowOpacity` → main process `mainWindow.setOpacity()` (clamped 0.2~1, fails silently) — "window overall opacity" applies to the entire window including the title bar

### 🖥️ Desktop: Transparent Custom Title Bar + Splash Screen

- **Transparent title bar**: the title-bar overlay color is now fully transparent — the title-bar area directly reveals the web content (following the app background when a background image is set); window-control symbol color switches with light/dark theme
- **Splash screen**: new `electron/loading.html` and a Splash window (centered, borderless & transparent, mouse-through, non-focus-stealing, minimum display 600ms):
  - Dual progress channels: Spring Boot startup log anchors (Starting / Tomcat initialized / Tomcat started / Started) jump the progress + time-based smooth fallback
  - On ready the progress fills to 100% and fades out into the main window; if the backend process exits early, waiting fails immediately (error reason shown + native dialog, no more idle polling until timeout)
- **preload gains `openExternal`**: the "Open in browser" button of in-app web tabs launches the system default browser

### 🧩 Refactor: Skill System Now Uses "Progressive Disclosure"

- **New SkillCatalogBuilder (L1 catalog layer)**: condenses all active skills into a "skill catalog" (name / ID / confidence / trigger words / one-line description) dynamically injected into the system prompt, so the LLM always has a global view of all skills; the catalog is capped at a 3500-char budget, truncated by confidence descending when exceeded
- **Skill instructions loaded on demand (L2 layer)**: the LLM reads full usage instructions via `skill action=load` — changed from "BM25 auto-match injection" to "catalog resident + LLM active loading", removing the implicit matching step
- **Removed SkillIndexer / SkillMatcher** (BM25 + trigger-word matching) and the SSE event `skill_match`; the frontend "thinking process" now shows "hit skills" tags (dynamically appended when the LLM actually executes skill load)

### 🌐 Optimization: Network Tools (Search Sources / Cache / Anti-Bot / Jina / Adaptive Proxy)

- **web_search source upgrade**: multi-source priority — with a proxy: Bing Global → Bing CN → Baidu; without a proxy (China direct fallback): only CN-reachable sources; new search-result cache (TTL 300s / max 100 entries); low-quality domains (e.g. Baijiahao) down-ranked
- **web_fetch upgraded to "Jina first + local fallback"**: with a working local proxy, fetch prefers Jina Reader rendering (friendly to anti-bot / JS-rendered pages); when Jina is unavailable (429 quota cooldown) or no proxy is present, it automatically falls back to local fetching
- **Local fetching hardened**: a UA pool picked per-domain, retries with rotating UAs (403/429/503/5xx/timeouts/anti-bot interception pages detected; 429 honors Retry-After)
- **Proxy strategy rebuilt as "auto detection"**: `network-tool.proxy.mode` = auto (default) / always / never; AUTO probes candidate ports in order (Clash 7890 / Clash Verge 7897 / socks 7891 / v2rayN 10809) + egress verification (detects "port listening but proxy dead") + directional caching (300s when proxied / 30s when direct, quickly adapting when a proxy is started later)
- **Deprecated `web-fetch.proxy`** (WebFetchConfig removed): all network-tool proxies are unified under `network-tool.proxy`; new ProxyResolver component with unit tests

### 💾 New: Data Management (Backup Export / Import)

- **"Data Management" page gains "Export Backup / Import Backup"**: table-level snapshot JSON export of 7 categories (LLM configs / agents / skills / chat history / lessons / MCP servers / DB connections, 10 tables); import merges via primary-key UPSERT (same id overwritten, new ids appended, existing data never cleared) and repairs auto-increment sequences
- **Backend**: new DataTransferService; SystemController gains `/data-stats`, `/export-data`, `/import-data` endpoints (admin); LLM Provider cache is refreshed after import (newly imported configs take effect immediately); single-row failures do not abort the import (inserted/updated/failed stats returned)
- **Security note**: backup files contain sensitive data such as API keys and encrypted DB passwords (so re-install / cross-device migration needs no reconfiguration); the UI warns users to keep them safe

### 🗄️ Enhancement: Database Connections (Run SQL in Management Page)

- **"Database Connections" page gains a "Run SQL" drawer** (SqlExecutorDrawer): pick a connection → type SQL (Ctrl+Enter to run) → results shown as tables — multiple statements run in order, per-statement error isolation, max-row selection (100~1000), statement count / total elapsed / affected rows / truncation hints
- **New SqlExecutor core component** (shared by the management page and the `execute_sql` AI tool): two-tier checking — strict mode (AI tool: single statement + whitelist + 5000 chars) and relaxed mode (management page: multi-statement + 20000 chars); a single SELECT without LIMIT gets one appended; 30s per-statement timeout
- **API**: new `POST /api/db-connections/{id}/execute`; the shared frontend request helper now supports custom timeouts (long-running SQL)

### 🖼️ New: Avatar Upload (Users / Agents)

- **Local avatar image upload supported** (≤5MB, png/jpg/jpeg/gif/webp/bmp): new AvatarController + AvatarStore (files under `data/avatars/`); `GET /api/avatar/file/{name}` is token-free for direct img references
- **Frontend**: new AvatarUploader component; wired into the profile page, agent config page, and chat avatar rendering (image avatar / default emoji dual form)
- **Database**: `agent_config.avatar` column enlarged VARCHAR(20) → VARCHAR(255) (to store local URLs; existing databases migrate automatically on startup)

### 📎 New: In-App Viewer (File / Image / Link Tabs)

- **Project file paths, images and external links in AI replies are clickable**, opening in in-app tabs (closable anytime):
  - Markdown pipeline extension: local paths in image syntax / link syntax / inline code / plain text are auto-converted into clickable links (file chips / image chips)
  - Local file → file tab; local image → image tab (blob-loaded); http(s) link → embedded `<webview>` web tab (with reload and "Open in browser")
- **Backend**: ProjectService gains `resolveFilePath` (partial path → in-project candidate resolution, exact matches first, max 50, blacklist dirs excluded) and `readFileBytes`; ProjectController gains `GET /api/project/resolve` and `GET /api/project/raw` (Content-Type inferred by extension)
- **Prompt**: the core agent prompt gains "content citation rules" and "in-app viewing" instructions (relative path style / image syntax / link format)

### ⚠️ Enhancement: Friendly LLM API Error Messages (task_error)

- **New LLMErrorFormatter**: converts low-level LLM API exceptions into "title + cause + suggestion" Chinese messages following the official DeepSeek error-code table (400 / 401 / 402 / 422 / 429 / 500 / 503 + context-length special case + network errors)
- **Unified task-level error exit** (tool-loop exceptions / direct no-tool path) emits the `task_error` SSE event; the message is also written to `agent_task.error_message`
- **Task interruption recovery**: the task-status API returns a "last failed task" summary → after page refresh, the chat shows error details and the input area restores the "Task interrupted" banner with a "Continue task" button; AgentEventBus gains identity-checked emission (error events go only to the task's own channel, never to a new task's stream)
- **P2P Agent** handles `task_error` events as well (remote tasks carry the friendly failure reason)

### 🗂️ Optimization: Sidebar Menu Restructure (4 Groups)

- **Menu consolidated into 4 groups + bottom management**: "Chat" / "AI Capabilities" (agents, skills, MCP servers, scheduled tasks, lessons) / "Data & Tools" (database connections, file management, device interconnect) / "System" (model config, run logs, data management) + bottom (profile, user management, menu permissions)
- **Renames**: "Collaboration" → "Device Interconnect", "Config" → "Model Config"
- **Frontend**: Layout.vue switched to MENU_GROUPS config-driven rendering (empty groups auto-hidden) + parallel group loading; MenuPermissionView and api/menu.ts synced to the 5-type menu enum
- **Database**: schema.sql gains idempotent migrations (grouping / ordering / renaming conditional UPDATEs + fixing the user role's broken "AI Assistant" link); new SchemaMenuMigrationTest regression test

### 🛠️ Fixes & Adjustments

- **Fresh-database init fix**: `agent_config` inline indexes replaced with H2-compatible `CREATE INDEX IF NOT EXISTS` (the original index names clashed with the conversation table, causing agent_config creation to fail on a fresh database)
- **Prompt**: core agent prompt slimmed (redundant language-mandate block removed); chat streaming status bar background made transparent (blends into the background image)
- **In-App Viewer fixes** (clicking file / image links in LLM output):
  - Fixed "tab opens but content stays blank / image stuck loading": tab objects now wrapped with `reactive` — the previous implementation mutated raw objects asynchronously after insertion, which does not trigger Vue reactivity
  - Path joining normalized to forward slashes: the old `workDir + '/' + path` produced mixed forms like `C:\dir/sub/file` (poor display, unreliable cross-entry dedup); the same pattern in file-tree double-click / Git actions / permission panel was unified too, with normalized tab-dedup comparison
  - Fixed bare file names (e.g. `README.md` / `main.py`) being linkified into http links (`.md` / `.py` happen to be valid TLDs) — they are now restored as local file links (handled by the "click to open file" flow; real domains like `example.com` are unaffected)
  - File editor / image / web tabs now adapt to the background image: the dark editor becomes translucent + frosted glass (header / gutter / highlight layer backgrounds removed), image & web tab toolbars translucent

### 🏷️ Version Numbers

- Backend: `2.0.1` → `2.0.2` (pom.xml)
- Frontend: `2.0.1` → `2.0.2` (package.json + package-lock.json)
- Electron: `2.0.1` → `2.0.2` (packaged jar path synced to `code-craft-2.0.2.jar`)
- MCP Server handshake version: `2.0.1` → `2.0.2`
- Build artifacts: `code-craft-2.0.1.jar` → `code-craft-2.0.2.jar`
- Docs: README(_EN) / BUILD_AND_RUN(_EN) / docs (ARCHITECTURE, DEEPSEEK_SERVICE_IMPL, TOOL_SYSTEM, LLM_PROVIDER_SYSTEM, DEV_QUICKREF, RELEASE_CHECKLIST, etc.) synced to v2.0.2

---

## [2.0.1] - 2026-09-22

### 🔧 Enhancement: Git Tool Family Completion (AI Tools / REST / Frontend UI)

- **3 new Git tools added (built-in tools 24 → 27)**: `git_stash` (save/list/pop/drop), `git_tag` (list/create/delete/push), `git_remote` (list/add/set_url/remove)
- **`git_submit` extended with 6 actions**: pull, fetch, unstage, restore, reset (--hard requires confirm=true), revert; fixed the dead-end message "run git pull first" when push is rejected (no pull tool existed before)
- **`git_query` new `show` action**: view a commit's details or a file's changes in a commit (ref/file/stat params, output auto-truncated)
- **`git_branch` new `merge` action**: merge a branch into the current one (no_ff/message); `create` supports switch=true; fixed the "stash if necessary" hint that pointed to a non-existent stash tool
- **Permission annotations unified**: `@ToolPermission` added to `git_query` / `git_submit` (write tools have affectsData=true → manual-mode approval; git_submit was previously unapproved)
- **REST layer**: 22 new GitController endpoints (pull / push / fetch / stash×4 / merge / reset / revert / branches / branch×3 / tags / tag×3 / remotes / remote×2); /restore supports `all`
- **Frontend**: GitSidebar gains sync buttons (pull/push/fetch), stash/branch/tag collapsible sections, file restore button; fixed the "unstage" bug that actually called /add; `api/git.ts` +18 functions; tool label mapping updated
- **Config & docs**: tool-groups & prompt tool list updated to 6 Git tools; README(_EN) / BUILD_AND_RUN(_EN) / docs (TOOL_SYSTEM(_EN), ARCHITECTURE(_EN), MCP_SYSTEM) synced (built-in tools 24 → 27)

### 🐛 Fix: Sub-agent repeated-call detection wrongly killing normal batch operations (F3)

- **Root cause**: the fork loop (AgentForkManager) compared only the FIRST tool call's name per round; reading different files / searching different keywords in consecutive rounds (normal batch behavior) was misdetected as an infinite loop. The termination path was a silent `break` — zero logging, status left at its initial value (completed) — surfacing as "sub-agent stopped early with no trace at all"
- **Fix**: ① criteria aligned with the main loop ToolLoopManager ("same tool + same key args" only; all tool calls are iterated), the local incomplete implementation removed; ② termination now logs a warning + sets `completionSuspicious=true` (reusing the ⚠️ verification channel); ③ judge-termination / user-rejection / API parse-failure exits now also set the suspicious flag (exit-path consolidation); ④ `ToolLoopManager.extractToolKey` now includes `pattern` (grep/glob keyword) in the file_explorer/file_writer signature — consecutive searches with different keywords are no longer misdetected
- **Verification**: new regression test SubAgentRepeatDetectTest (8 cases covering both "different files not killed" and "true loop still detected"), 8/8 passed

### 🐛 Fix: file_explorer grep cannot search .log and other non-whitelisted text files

- **Root cause**: grep filtered files by the `TEXT_EXTENSIONS` whitelist; `.log` (plus .csv/.diff/.mjs etc.) was not listed and got silently skipped. Even an explicit `include` could not bypass it — log contents were unsearchable (unrelated to file size: a 372KB log was equally affected; read has no such limit, and the inconsistent behavior easily misled "the file doesn't contain it" conclusions)
- **Fix**: ① whitelist expanded (.mjs/.cjs/.log/.csv/.tsv/.diff/.patch/.rst/.adoc/.jsonl/.ndjson/.lock); ② new include escape hatch (explicitly specified types bypass the default whitelist; binary blocking preserved); ③ zero-hit hint now suggests using include for special suffixes
- **Verification**: new regression test FileExplorerGrepLogTest (6 cases, red-green: 2/6 before fix → 6/6 after)

### 🏷️ Version Numbers

- Backend: `2.0.0` → `2.0.1` (pom.xml)
- Frontend: `2.0.0` → `2.0.1` (package.json + package-lock.json)
- Electron: `2.0.0` → `2.0.1` (packaged jar path synced to `code-craft-2.0.1.jar`)
- MCP Server handshake version: `2.0.0` → `2.0.1`
- Build artifacts: `code-craft-2.0.0.jar` → `code-craft-2.0.1.jar`
- Docs: BUILD_AND_RUN(_EN) / docs (ARCHITECTURE, DEEPSEEK_SERVICE_IMPL, LLM_PROVIDER_SYSTEM, TOOL_SYSTEM, DEV_QUICKREF, RELEASE_CHECKLIST, etc.) synced to v2.0.1

---

## [2.0.0] - 2026-09-16

### 🖼️ New: Vision & File Management (Files API)

- **Paste/upload images straight to LLMs**: Ctrl+V paste or upload images in chat (≤64MB), referenced into user messages via the cloud Files API (file_id) with automatic base64 fallback for Providers without Files support; multi-image and historical message image playback supported
- **Files API adapter layer**: new FilesApiClient abstraction (interface + AbstractFilesApiClient + DeepSeek/Anthropic implementations + FilesApiClientManager), routing per Provider following the LLMClient adapter pattern
- **File asset module**: new file_asset / file_reference tables with FileAssetController / FileAssetMapper / FileReferenceMapper / service/files (FileAssetService / FileAssetStore / FileVisionService); files retained permanently (no more expires_after); cascade deletion when references drop to zero (with orphan compensation retry)
- **Standalone File Manager page** (SETTING menu): upload / list / rename / delete / preview, "reference to session" dual entry; automatic compression for large pasted images
- **Unified document attachments (M7)**: storage_type distinguishes cloud (images via cloud Files API) / local (PDF/Word/Excel/text stored locally); document reads go through the chat_attachment read_by_file_asset channel
- **Frontend**: chat image message component with privacy notice, FileManageView page, file-asset API module

### 🪟 New: Desktop Automation (Computer Use)

- **New `screen_capture` tool (the 23rd)**: screenshot → resolution normalization → auto-upload to Files API → injected into context as a user message; overlay with 10×10 grid + three-level edge rulers (25/50/100) for coordinate reading; region zoom (magnifier) and mark crosshair support (estimate → marked screenshot → visual correction → act)
- **New `desktop_control` tool (the 24th)**: desktop mouse/keyboard simulation (mouse_move / mouse_click / mouse_drag / mouse_scroll / key / type / screen_size), 1–20 batch actions per call (single-action mode also supported); 0–1000 normalized coordinate protocol (based on the latest screenshot)
- **Safety mechanisms**: DESKTOP high-risk permission category (approval dialog shows action summary) + crosshair preflight gate (unverified click/drag coordinates return a crosshair check image first; preflight rounds exempt via SideEffectFreePreflight) + red lines (no password/payment input)
- **Cross-platform**: DesktopPlatformAdapter (Windows / macOS / Linux); new `desktop` config block in application.yml (capture / control)

### ⚡ Optimization: Streaming Render Performance (stream-render-perf M1–M5)

- **Frontend rendering**: segmented stable rendering, update pipeline de-duplication, giant-message slimming, streaming degradation (very large messages fall back to plain text while streaming, Markdown restored after)
- **Backend SSE batch push (M5)**: SseBatchUtil merges pushes by output boundaries (50ms / 32 items), zero frontend changes

### 💰 New: Provider Balance Query

- New ProviderBalanceController / ProviderBalanceService (DeepSeek `/user/balance`); chat page refreshes the balance on entry and after each turn

### 🛠️ Fixes & Enhancements

- **LLM network retry enhancement**: LLMWebClientManager auto-retry on network errors + auth attribution fix
- **Global exception handling**: new GlobalExceptionHandler as unified fallback
- **Permission pipeline**: OperationCategory gains DESKTOP; new SideEffectFreePreflight (no-side-effect preflight exemption) and ToolPermissionLevel
- **DB connections**: connection test fix
- **Agent-to-agent invocation enhancement**: the `agent_invoke` tool description now dynamically injects an "available agents" roster (delegating agents can discover targets on their own; calling by ID is recommended)

### 🏷️ Version Numbers

- Backend: `1.1.8` → `2.0.0` (pom.xml)
- Frontend: `1.1.8` → `2.0.0`
- Electron: `1.1.8` → `2.0.0` (packaged jar path synced to `code-craft-2.0.0.jar`)
- MCP Server handshake version: `1.1.8` → `2.0.0`
- Build artifacts: `code-craft-1.1.8.jar` → `code-craft-2.0.0.jar`
- Docs: README(_EN) / BUILD_AND_RUN(_EN) / docs (ARCHITECTURE, TOOL_SYSTEM, MCP_SYSTEM, etc.) synced to v2.0.0 (built-in tools 22 → 24)

---

## [1.1.8] - 2026-09-14

### 🤝 New: Agent-to-Agent Invocation

- **New `agent_invoke` built-in tool (the 22nd)**: Agent A delegates a task to Agent B (an agent_config instance) mid-execution — B works in an independent session as itself (own role/model/work dir/toolset); supports `create_session` / `continue_session` / `poll` / `cancel`
- **Delegation as authorization**: one approval of `agent_invoke` in manual mode counts as explicit delegation consent; B then runs without further prompts; trust propagates along the call chain (cycle detection + max depth 3); stopping A cascades cancellation to B's delegated task
- **Transparent & auditable**: B's delegated session appears in its conversation list (name carries the "[A 委托]" prefix); agent_task gains caller provenance; B's real result and tool-trace summary are returned as-is
- **Integration**: `agent_invoke` added to the MCP exposure whitelist; core agent prompt gains A2A usage rules; new design doc `docs/AGENT_INVOKE_DESIGN.md`

### 🗄️ New: External Database Connections (Data Management)

- **"DB Connections" management page** (SETTING menu): configure external MySQL / PostgreSQL / H2 business databases; passwords stored AES-256-GCM encrypted (reuses P2P CryptoHelper), never echoed via API; test-connection and enable/disable supported
- **`execute_sql` gains a `connection` parameter**: omitted = CodeCraft system DB (backward compatible); otherwise connects to the named external business DB, and results label the target DB
- **Backend**: new `db_connection` table, DbConnectionController / Mapper / Entity, service/dbconnection (DbConnectionService / DbConnectionManager / CredentialCipher); pom adds mysql-connector-j & postgresql drivers
- **Frontend**: new DbConnectionView page and db-connection API

### 🚦 Optimization: LLM Rate Limiting & Retry (P4)

- **Global concurrency limit**: rebuilt around DeepSeek's official concurrency model (v4-pro 500 / v4-flash 2500 per account) as a single global semaphore (QPS token bucket & per-provider buckets removed); queued wait when full, "Provider busy" on timeout
- **429/5xx exponential backoff retry**: up to 3 attempts (1s → 2s → 4s, capped at 10s); stream-safe — only header-stage errors are retried, no duplicated stream data

### 📚 Optimization: Lesson Retrieval (P1)

- **Error-code alias normalization**: new canonical-aliases mapping (e.g. CMD_ENCODING_MISMATCH → CMD_ENCODING) unifies synonymous codes to avoid same-pit fragmentation
- **Retrieval improvements**: `lesson` keyword supports space-separated multi-word fuzzy matching; `error_code` accepts raw error text and is auto-normalized

### 🖥️ Optimization: Runtime Log Page

- Supports **select-to-copy** and **log export**

### 🛠️ Fixes & Adjustments

- **Desktop launchers**: start.bat / start.sh now dynamically scan the latest `code-craft-*.jar` in `target` (removes hardcoded JAR-name drift, aligned with main.js logic)
- **Frontend**: input-box lock fix after switching back to an agent; session-restore and menu-icon (DB connections) adjustments
- **MCP Server handshake version fix**: `1.1.6` (missed in the 1.1.7 bump) → `1.1.8`

### 🏷️ Version

- Backend: `1.1.7` → `1.1.8`
- Frontend: `1.1.7` → `1.1.8`
- Electron: `1.1.7` → `1.1.8`
- MCP Server handshake version: `1.1.6` → `1.1.8` (fixes the 1.1.7 miss)
- Build artifact: `code-craft-1.1.7.jar` → `code-craft-1.1.8.jar`
- Documentation: README(_EN) / BUILD_AND_RUN(_EN) / docs (TOOL_SYSTEM, ARCHITECTURE, MCP_SYSTEM, etc.) synced to v1.1.8

---

## [1.1.7] - 2026-08-18

### 🌐 New MiniMax LLM Provider

- **New MiniMaxClient**: Supports MiniMax API (OpenAI-compatible protocol), covering M3 flagship / M2.7 / M2.5 / M2.1 / M2 model family
- **Thinking Mode Mapping**: `non-thinking` → `thinking.type=disabled`, `thinking` → `enabled`, `thinking_max` → `adaptive` (M3 adaptive deep thinking; M2.x server ignores disabled)
- **Output Parameter Compatibility**: `max_tokens` automatically converted to `max_completion_tokens` (MiniMax deprecated max_tokens), default 65536
- **reasoning_split Switch**: Splits thinking content into `reasoning_content` field, avoiding `<think>` tag mixing into body; natively compatible with AbstractLLMClient's default delta.reasoning_content parsing
- **Authentication**: Authorization: Bearer $MINIMAX_API_KEY (same as DeepSeek / OpenAI, reusing getAuthHeader / getAuthHeaderPrefix routing)
- **Routing Integration**: LLMClientManager adds `case "minimax"` → instantiates MiniMaxClient; LLMWebClientManager auth header comment updated for minimax (shares Authorization + Bearer with deepseek/openai)
- **Frontend Option**: ConfigView / ProviderConfigView Provider dropdown adds `minimax` (purple theme #4a36e0, emoji 🔮); templateLabel / providerEmoji / templateStyle all synchronized
- **Documentation Sync**: README.md / README_EN.md / docs/ARCHITECTURE(_EN).md / BUILD_AND_RUN(_EN).md / docs/LLM_PROVIDER_SYSTEM(_EN).md / docs/MCP_SYSTEM.md — 7 documents synchronized to add MiniMax, Provider impls count 5 → 6
- **Keywords**: Project root README keyword list adds `minimax`

### 🏷️ Version

- Backend: `1.1.6` → `1.1.7`
- Frontend: `1.1.6` → `1.1.7`
- Electron: `1.1.6` → `1.1.7`
- MCP Server handshake version: `1.1.6` → `1.1.7`
- Build artifact: `code-craft-1.1.6.jar` → `code-craft-1.1.7.jar`

---

## [1.1.6] - 2026-08-12

### 📚 Growth System: Lesson Knowledge Base Evolution (P0 Normalization + P1 Detour Channel + P2 Environment Awareness)

- **P0 Error Normalization Pipeline**: new "Error Code Dictionary" (configured in application.yml, regex-matches error text → stable short code + error category); when no rule matches, LLM semantic normalization is the fallback (`LessonNormalizerService`, async queue + `lesson_norm_cache` cache, cache hits skip the LLM call)
- **P1 Detour Channel (DETOUR)**: experience type split (FAILURE failure experiences / DETOUR detour experiences); detour experiences are fingerprinted by task goal dimension; at task start the system auto-searches detour experiences and injects a "detour warning" system hint (conversation-level dedup); the 【方案取舍】 (Plan Trade-off) block in the LLM's final reply is auto-parsed and saved; signal scanning (user negation/correction, LLM self-reported plan change, tool-sequence signals) + async LLM judgment & distillation (C3)
- **P2 Environment-Aware Retrieval**: the OS environment is auto-attached when recording (env_params); retrieval ranks "generic > same-OS > different-OS" without killing generic experiences
- **P2 Rule Self-Learning Table**: new `lesson_rule` table distills "error text fragment → category + short code" rules (auto-saved when LLM normalization succeeds, unique index prevents concurrent duplicates); rule table takes priority at extraction; dashboard enforces capacity cap by evicting the oldest "candidate & never-extracted" rules (replacement over time)
- **Management UI**: experience list gains a "Type" column and filter (FAILURE/DETOUR), detail shows type and goal, dashboard gains a "Detour Experiences" card; dashboard adds normalization metrics (rule match / LLM call / cache hit / backfill) and rule stats (total/candidate/active/usage)
- **lesson tool**: `search` gains a `type` parameter (FAILURE / DETOUR filter); examples include detour experience lookup
- **Core Agent Prompt Slimming**: heavy redundancy removed (tool lists now defer to function definitions), new P1 planning convention — "search detour experiences before planning a new task" and the 【方案取舍】 block output spec (auto-saved as type=detour)
- **Database**: `lesson` table gains type / goal / env_params columns (H2-compatible ALTER TABLE ADD COLUMN IF NOT EXISTS); new tables `lesson_norm_cache` and `lesson_rule` with indexes

### 🏷️ Version Bump

- Backend: `1.1.5` → `1.1.6`
- Frontend: `1.1.5` → `1.1.6`
- Electron: `1.1.5` → `1.1.6`
- MCP Server handshake version: `1.1.5` → `1.1.6`
- Build artifact: `code-craft-1.1.5.jar` → `code-craft-1.1.6.jar`

---

## [1.1.5] - 2026-08-11

### 📚 Growth System: Lesson Knowledge Base

- **New `lesson` built-in tool**: five-in-one — search (retrieve experiences) / record (save experiences) / complete (fill in drafts) / feedback (validate results) / list (inspect the library), with per-project isolation
- **Auto Capture**: ToolExecutor automatically saves a draft (source=auto) when a tool call fails; LLM proactive records (source=llm), manual curation (source=manual), and turn-level review (source=review) all converge into the same library
- **Passive Injection**: on tool failure, the knowledge base is auto-searched and the LLM receives a "solution hint + completion guide" (conversation-level dedup, zero standing cost, never blocks the main flow)
- **Validation Loop**: F3 tracking auto-feedback — if the same error does not recur by the end of the session after a solution was injected, it counts as effective; if it recurs, it counts as ineffective. Experiences promoted to ACTIVE after 2 effective reuses, hidden after 5 consecutive failures
- **Turn-Level Review (C2)**: after the tool loop ends, an async LLM pass distills root cause / solution, so even friendly non-exception failures get captured
- **Management UI**: new "踩坑经验" (Lesson) page (/lesson-manage, SETTING menu group) with pagination, details, manual editing, feedback, delete, and a growth dashboard (total/draft/active/hidden/hits/success rate)
- **Core Agent Prompt**: built-in tool list 20 → 21, added the highest-priority "growth loop" rule (search → apply → record → feedback)

### 🔧 Build Script Fix

- **sync-version.bat**: `setlocal DisableDelayedExpansion` fixes the "Expected ')', got '='" error caused by delayed-expansion swallowing `!` characters (e.g. `!j.build`) in the build.bat call chain

### 🏷️ Version Bump

- Backend: `1.1.4` → `1.1.5`
- Frontend: `1.1.4` → `1.1.5`
- Electron: `1.1.4` → `1.1.5`
- MCP Server handshake version: `1.1.4` → `1.1.5`
- Build artifact: `code-craft-1.1.4.jar` → `code-craft-1.1.5.jar`

---

## [1.1.4] - 2026-08-10

### 🛰️ MCP Bidirectional Support (Model Context Protocol)

- **MCP Server**: Exposes built-in tools as MCP services for external clients like Claude Desktop / Cursor (Streamable HTTP transport + optional X-API-Key auth + whitelist control)
- **MCP Client**: Connects to external MCP Servers and dynamically registers their tools into ToolRegistry for LLM invocation (http/stdio dual transport, custom headers, non-blocking startup on failure)
- **MCP Server Management Tool**: New built-in `mcp_server_manager` tool — create/delete/connect/disconnect/refresh MCP servers directly in the chat window, no config page needed
- **Dynamic Permission Levels**: MCP external tools map to SAFE/DATA/HIGH_RISK permission metadata; tools & permissions auto-unregistered on disconnect
- **Management UI**: New MCP server config page (/mcp-config) with CRUD, 3-state connection status, and tool count

### ✨ Prompt System Optimization

- **Refactored core agent system prompt** (code_agent_prompt.txt): tool list corrected to 20 built-in tools, added MCP external tool section, working directory / execution mode / context compaction / snapshot protection behaviors
- **Refactored judge prompt** (judge_prompt.txt): dynamic iteration limit (no longer hard-coded 50), refined extend/reject criteria, explicit JSON output format with Chinese fields
- **Enhanced prompt optimizer** (prompt_optimize.txt): code-request rewrite rules (keep identifiers as-is), 500-char length limit, explicit no-optimization scenarios

### 🔧 Fixes & Optimizations

- **application.yml** tool list now includes `mcp_server_manager`, aligned with the 20 registered built-in tools
- **.gitignore** excludes planning-with-files workspace files (task_plan.md / findings.md / progress.md / .planning/)

### 🏷️ Version Bump

- Backend: `1.1.3` → `1.1.4`
- Frontend: `1.1.3` → `1.1.4`
- Electron: `1.1.3` → `1.1.4`
- MCP Server handshake version: `1.1.3` → `1.1.4`
- Build artifact: `code-craft-1.1.3.jar` → `code-craft-1.1.4.jar`

---

## [1.1.3] - 2026-07-02

### 🌐 Multi LLM Provider Support System

- **Multi-Provider Support**: Supports mainstream LLM platforms including DeepSeek, OpenAI, Anthropic, Ollama, MiMo
- **Dynamic Switching**: Frontend can switch Providers at runtime without restarting the service
- **Agent Binding**: Each Agent can be bound to a specific Provider and model
- **Unified Interface**: All Providers are called through a unified `LLMClient` interface, shielding platform differences
- **Hot Refresh**: Client cache is automatically refreshed after Provider configuration changes

### 🏗️ Core Architecture Changes

- **New LLMClient Abstraction Layer**: Unified interface for DeepSeek/OpenAI/Anthropic/Ollama/MiMo
- **New LLMClientManager**: Core manager for Provider registration, routing, and caching
- **6 New Provider Implementations**: DeepSeekClient, OpenAIClient, AnthropicClient, OllamaClient, MiMoClient, AbstractLLMClient
- **New LLMProviderController**: REST API controller for Provider CRUD operations
- **New llm_provider Database Table**: Stores Provider configuration information

### 🎨 Frontend UI Enhancements

- **New Provider Switching UI**: CodeAssistantView supports runtime Provider switching
- **Dynamic Model List**: Automatically refreshes model list based on current Provider
- **No Provider Guide**: Displays guide interface when no Provider is configured
- **Agent Config Enhancement**: AgentConfigView adds Provider binding configuration

### 🔧 Fixes & Optimizations

- **Tool call parameter accumulation saves partial content on interruption**
- **Judge extension counter memory leak prevention**
- **Sub-agent timeout statistics**
- **NullNode handling fix**

### 🏷️ Version Bump

- Backend: `1.1.2` → `1.1.3`
- Frontend: `1.1.2` → `1.1.3`
- Electron: `1.1.2` → `1.1.3`
- Build artifact: `code-craft-1.1.2.jar` → `code-craft-1.1.3.jar`

### 📦 New Dependencies

- Backend: `LLMClientManager`, `LLMClient` interface and 6 implementation classes
- Frontend: `llm-provider.ts` API interface, `ProviderConfigView.vue` page

---

## [1.1.2] - 2026-07-01

### 🌡️ Agent Temperature Support (Full-Stack)

- **Database**: `agent_config` table adds `temperature` column (DOUBLE, default 0.3), `AgentConfigServiceImpl` auto-creates table / ALTER TABLE for backward compatibility
- **Entity**: `AgentConfig` adds `temperature` field, MyBatis Mapper all SQLs synced
- **API**: `ChatRequest` / `ForkAgentRequest` add `temperature` parameter
- **Service**: `DeepSeekServiceImpl` supports 3-tier priority (frontend > Agent config > default 0.3), `ToolContext` adds `temperature` ThreadLocal
- **Sub-Agent**: `AgentForkManager` sub-agent execution uses configured temperature, `AgentTool` passes it on fork
- **Frontend UI**: `AgentConfigView` adds temperature slider (0~2, step 0.1) with marks and real-time value display

### 🐚 Smart Shell Discovery & Multi-Shell Support

- **Intelligent Shell Discovery**: `CommandUtils` refactored from hardcoded `cmd`/`sh` to auto-detect best available shell
  - Windows: pwsh → powershell → Git Bash → cmd (priority order)
  - Unix/Linux: `$SHELL` env → zsh → bash → sh
- **New `ShellDiscoveryService`**: Unified shell discovery and command wrapping, used by `ProjectBuildService` for all build/run/exec commands
- **Working Directory Switching**: Shell wrapper commands support `cd` prefix (cmd: `cd /d`, pwsh: `Set-Location`, bash: `cd &&`)
- **Git Bash Detection**: Auto-search Program Files / LocalAppData for Git Bash installation paths

### 🖥️ Frontend Terminal Panel with xterm.js

- **New `TerminalPanel.vue`**: Standalone terminal component, integrated into right toolbar "Terminal" tab
- **xterm.js Integration**: `@xterm/xterm` (6.0.0) + `@xterm/addon-fit` (0.11.0), replacing the old hand-written HTML terminal
- **CodeAssistantView Refactor**: Removed old terminal tab (shell-style terminal + run log hybrid), simplified to "Run Log" panel only
- **Log xterm Terminal**: Run log rendered via xterm.js with light/dark theme auto-adaptation (Pinia settingsStore + system `prefers-color-scheme` dual listener)
- **Log Panel Enhancements**: Independent drag resize, `xterm.clear()` for clearing, incremental `writeln` sync

### 📂 Directory Browser Enhancement

- **`DirectoryEntry` adds `directory` property**: Distinguish directories from files for proper icon display
- **`listChildren` adds `includeFiles` parameter**: On-demand file listing (default directories only), used for terminal tab completion
- **Sorting optimization**: Directories first, then alphabetical by name
- **Frontend API**: `project.ts` adds `includeFiles` query param, `DirectoryEntry` interface adds `directory` field

### 🔧 Fixes & Optimizations

- **artifactId fix**: `pom.xml` `artifactId` corrected from `codecraft` to `code-craft` (matching jar filename `code-craft-{version}.jar`)
- **Default Agent name**: Renamed from "编码助手" to "AI 助手"
- **Frontend text alignment**: Multiple CSS fixes adding `text-align: left` to messages/code/logs/tool results
- **Dark theme console cleanup**: Removed deprecated `.console-panel` / `.console-tab-bar` dark theme styles

### 🏷️ Version Bump

- Backend: `1.1.1` → `1.1.2`
- Frontend: `1.1.1` → `1.1.2`
- Electron: `1.1.1` → `1.1.2`
- Build artifact: `code-craft-1.1.1.jar` → `code-craft-1.1.2.jar`

### 📦 New Dependencies

- Frontend: `@xterm/xterm` ^6.0.0, `@xterm/addon-fit` ^0.11.0
- Backend: `ShellDiscoveryService` new service class

### 📄 New Files

- `frontend/src/components/TerminalPanel.vue` — Standalone terminal panel (xterm.js)
- `src/main/java/com/example/agentdeepseek/service/ShellDiscoveryService.java` — Shell auto-discovery service

---

## [1.1.1] - 2026-06-10

### 🎉 Major Tool System Refactoring (Tool Unification)

- **Tool Consolidation (30+ → 19 tools)**: Consolidated original 30+ individual tools into 19 unified tools using `action` parameter to distinguish operation modes, greatly reducing LLM tool selection confusion
  - **File Operations**: `read_file`/`glob_files`/`grep_search`/`read_project_tree` → `file_explorer` (action: read/glob/grep/tree)
  - **File Editing**: `write_file`/`edit_file`/`delete_file` → `file_writer` (action: write/edit/delete)
  - **Command Execution**: `run_command`/`run_server`/`service_control` → `command` (action: exec/start/list/logs/stop)
  - **Git Operations**: `git_status`/`git_diff`/`git_log` → `git_query`; `git_add`/`git_commit`/`git_push` → `git_submit`
  - **Agent Collaboration**: `fork_agent`/`collect_agent`/`inspect_agent` → `agent` (action: fork/collect/inspect)
  - **Skill Management**: `manage_skill`/`report_skill_result` → `skill` (action: create/update/delete/list/report)
- **New Tools**: `chat_attachment` (on-demand PDF/Word/Excel attachment reading), `schedule_task` (scheduled task CRUD and toggle)
- **Action Parameter Iron Rule**: 12 tools with `action` parameter are mandatory, prominently displayed in system prompt header
- **Smart Action Fix**: `ToolExecutor` adds intelligent action completion engine — when LLM forgets to pass `action`, auto-infers from existing parameters (e.g., `file_path` → `read`, `content` → `write`), covering all 12 tools; returns precise fix guidance when inference fails

### 📎 Attachment System (ChatAttachment)

- **PDF/Word/Excel Parsing**: Added PDFBox (3.0.2) + POI (5.2.5) dependencies for text extraction from PDF, Word (.docx), Excel (.xlsx/.xls)
- **Attachment Upload Staging Mode**: Frontend no longer concatenates content to messages; returns `attachmentId` instead. LLM reads via `chat_attachment` tool on demand (saves Tokens)
- **Attachment Icons by Type**: PDF 📕, Word 📘, Excel 📊, Image 🖼️, Text 📄
- **Config Items**: `chat-attachment.store.temp-dir`, `chat-attachment.parse.pdf-max-pages`, etc.

### 🚀 Connection Pool & Performance Optimization

- **WebClient Connection Pool**: Added `ConnectionProvider("deepseek-pool")`, idle 40s timeout proactively closes connections (shorter than server ~60s, prevents dead connections), background 20s cleanup, max 5-minute lifetime forced rotation
- **HTTP/2 Preferred**: `HttpProtocol.H2, HTTP11` configuration, 401 does not close connection under HTTP/2
- **Connection Warmup**: Asynchronously warm up DeepSeek API HTTPS connections (DNS+TCP+TLS) after startup, eliminating 10-20s first-request delay. Prioritizes reading API Key from DB `sys_config`, falls back to config file
- **Performance Diagnostic Logs**: Records TTFB (Time To First Byte) and requestBodySize for each LLM request

### ⚡ Async Tool Execution + Loading Animation

- **Async Tool Calls**: In `DeepSeekServiceImpl`, tool execution switched from sync to `Mono.fromCallable` + `boundedElastic` thread pool, avoiding blocking of Netty event loop
- **SSE Event Stream Optimization**: Send `tool_call_start` event first (tool name + operation summary) → frontend renders purple loading card → replace with result card after tool completes
- **Frontend Pending Cards**: Purple pulsing border + progress bar slide + bouncing dot animation, dark theme adapted, pending cards always expanded (no collapsing)
- **Operation Summary Display**: `OperationDetailGenerator` adds action gateway dispatch, supporting all unified tools like `command` (exec/start/logs/stop), `file_writer` (write/edit/delete), `git_submit` (add/commit/push)

### 🖥️ Frontend Improvements

- **AgentPanel.vue**: Tool events now display `action` field (green tag), fixed empty state when no action and no filePath
- **CodeAssistantView.vue**: Complete attachment system rewrite (`attachmentId` mode, `type` field replacing `image`/`language`), tool call pending loading cards, enhanced tool result cards (operation type tags like "file_explorer · Search" + error detection only checks first line to prevent false positives), attachment icons by type, `attachmentIds` passed to backend
- **Layout.vue**: Theme toggle skips auto loop (light→dark→light direct switch), removed redundant `ThemeMode` type import
- **RightToolbar.vue**: Drawer panel `overflow: hidden` → `overflow-y: auto` to fix unscrollable content
- **sse-client.ts**: Added `tool_call_start` event type and `ToolCallStartData` interface
- **chat.ts**: `ChatRequest`/`StreamChatOptions` now include `attachmentIds` field, `FileUploadResult` returns `attachmentId` and `type`
- **Dark Theme**: Pending cards, action tags, tr-toggle and other components adapted for dark theme

### 👥 Sub-Agent Parallelism Boost

- **Max Concurrency 5 → 20**: `AgentForkManager.MAX_CONCURRENT_AGENTS` raised to 20
- **Thread Pool Refactoring**: `corePoolSize` from 2 to 20 (= MAX), `LinkedBlockingQueue(20)` → `SynchronousQueue` (unbuffered, CallerRuns policy when core threads full)
- **Thread Naming**: Sub-agent threads uniformly named `sub-agent-{id}` for easier log troubleshooting
- **Batch Collection**: New `batchCollectAgents()` method, collects all sub-agents in one call (parallel wait + overall timeout protection), recommended to use `action=batch_collect` in agent tool

### 🏠 API Key Database Storage

- **Config Storage Migration**: API Key set from frontend "Settings" page, stored in `sys_config` table (`deepseek_api_key`), no longer read from environment variables or `application-local.yml`
- **Backward Compatibility**: Warmup and runtime prioritize DB lookup, fall back to config file when DB has no record

### 📝 System Prompt Upgrade

- **Language Enforcement Directive**: Moved to top of prompt and upgraded to "Highest Priority Directive", 5 sub-rules covering thinking/replies/code/tool returns/priority
- **Tool Inventory Table**: Added "Available Tools" table with all 19 tools (tool name + typical usage + description)
- **Action Parameter Iron Rule**: Prominent warning box + mnemonic rhyme + 12-tool self-check checklist
- **Multi-Agent Collaboration**: Updated to action mode (fork → batch_collect/collect → inspect), recommends batch_collect for one-shot collection
- **All Tool Reference Names**: Old tool names in prompt uniformly replaced with new tool names

### 🐛 Fixes

- **DeepSeekAnalyzer Bracket Matching Fix**: `extractJsonFromText()` now uses `findMatchingBrace()` stack counter for precise `{}` matching, fixing nested JSON truncation across multiple JSON blocks
- **DeepSeekAnalyzer Non-Thinking Fallback**: Judge invocation explicitly sets `"non-thinking"` when no `thinking_mode` passed, preventing models like `deepseek-v4-pro` from defaulting to thinking mode causing empty `content=""` JSON extraction failure
- **ScheduleTaskServiceImpl**: Default `max_execute_count` changed from 0 (unlimited) to 100 (safety cap)

### 🗑️ Deleted Files

- Old tool implementations all removed (21 files): `ReadFileTool`, `WriteFileTool`, `EditFileTool`, `DeleteFileTool`, `GlobFilesTool`, `GrepSearchTool`, `ReadProjectTreeTool`, `RunCommandTool`, `RunServerTool`, `ServiceControlTool`, `GitStatusTool`, `GitDiffTool`, `GitLogTool`, `GitAddTool`, `GitCommitTool`, `GitPushTool`, `ForkAgentTool`, `CollectAgentTool`, `InspectAgentTool`, `ManageSkillTool`, `ReportSkillResultTool`
- Config file: `DeleteFileConfig` → renamed to `EditFileConfig` (adapting to `file_writer` system)
- `OperationCategory` enum comments globally updated (old tool names → new tool names)

### 🏷️ Version

- Backend: `1.1.0` → `1.1.1`
- Frontend: `1.1.0` → `1.1.1`
- Electron: `1.1.0` → `1.1.1`
- Artifact: `CodeCraft-Setup-1.1.0.exe` → `CodeCraft-Setup-1.1.1.exe`

### 📝 Documentation

- `README.md`: Tool name updates (`delete_file` → `file_writer action=delete`), sub-agent concurrency updates (5→20)
- `BUILD_AND_RUN.md` version sync to `1.1.1`
- `CHANGELOG.md` added `1.1.1` entry (this document)

---

## [1.1.0] - 2026-06-04

### 🎉 New Features

- **Right Toolbar**: New right-side icon toolbar integrating File Tree, Git Panel, Agent Running Panel; vertical button bar one-click switching; panel width draggable
- **Split Layout**: Universal layout component supporting drag-to-split, files/Git panels can be dragged to four directions (up/down/left/right) for split-screen display; drag files to hot zones for auto split mode
- **HEAD Version File View**: New `git show HEAD:file` API (`/api/git/show`), supports viewing original content of any file in HEAD commit for comparison/reference
- **Hunk Restore**: New `git apply --reverse` API (`/api/git/restore-hunks`), supports selective hunk-by-hunk file restoration instead of full `git restore`
- **Snapshot File Content Diff**: New snapshot file content read API (`/api/snapshots/file-content`), supports diff comparison between workspace files and historical snapshot versions

### 🔧 Fixes & Optimizations

- **Git Status Query Refactoring**: Two-step method to precisely distinguish tracked/untracked files — `git diff --name-only HEAD` (tracked) + `ls-files --others --exclude-standard` (untracked), completely solving false "modified" reports caused by autocrlf
- **Git stderr/stdout Separation**: `GitCommandExecutor` no longer merges error stream (`redirectErrorStream=false`), preventing CRLF warnings from mixing into normal output and causing diff parse failures, also avoids stderr pipe blocking
- **HOME Environment Variable Injection**: Git subprocesses inherit `HOME`/`USERPROFILE` environment variables, ensuring global `.gitconfig` settings (e.g., `core.autocrlf`) take effect in subprocesses
- **Git Diff Baseline Fix**: `git diff` always uses `HEAD` as baseline, showing true differences between working/staging area vs latest commit
- **Permission Approval Enhancement**: Manual mode approval events (`ask_user`) now carry tool details (`toolName`/`filePath`/`fullDetail`), users can see specific operations in the confirmation dialog
- **Changed File Filtering**: Git status query auto-excludes build artifacts/snapshots/logs directories (`target/`, `node_modules/`, `snapshots/`, etc.)
- **Agent Panel Dark Mode**: `AgentPanel.vue` fully adapted for dark theme: event list, skill tags, scrollbar
- **Multi-Component Dark Mode**: `AgentSelector`, `DiffView`, `FileEditor`, `FileTree`, `GitSidebar`, `SkillList`, `TreeNode` dark theme improvements

### 🛠️ Technical Architecture

- **GitCommandExecutor Refactoring**: New `executeWithStdin()` method (supports commands requiring stdin like `git apply --reverse`), stdout/stderr independent thread consumption to prevent pipe deadlocks
- **GitController Refactoring**: Status query logic extracted into `appendTrackedChanges()` / `appendUntrackedFiles()` / `isExcludedPath()` private methods; new `show` and `restore-hunks` endpoints
- **SnapshotService Extension**: New `getSnapshotFileContent()` method, supports retrieving snapshot file content by sessionId + filePath
- **ToolLoopManager Extension**: `createAskUserEvent()` now accepts `toolName`/`filePath`/`fullDetail` parameters
- **DeepSeekServiceImpl Enhancement**: Permission approval flow integrated with tool detail passing, approval dialogs show richer operation info

### 🏷️ Version

- Backend: `1.0.9` → `1.1.0`
- Frontend: `1.0.9` → `1.1.0`
- Electron: `1.0.9` → `1.1.0`
- Artifact: `CodeCraft-Setup-1.0.9.exe` → `CodeCraft-Setup-1.1.0.exe`

### 📝 Documentation

- `BUILD_AND_RUN.md` version sync to `1.1.0`
- `CHANGELOG.md` added `1.1.0` entry (this document)

---

## [1.0.9] - 2026-06-03

### 🎉 New Features

- **Context Mode**: New dual-strategy context injection system supporting full/compact modes, drastically optimizing Token consumption
  - **Full Mode**: All history messages injected intact, LLM has complete context
  - **Compact Mode**: Non-current-turn tool call results only retain success/failure summary, reasoning process (reasoning_content) removed, Token consumption expected to drop 90%+
  - In compact mode, LLM can use `query_tool_history` tool to query full details of historical tool calls on demand
  - Configuration persisted to server-side `sys_config` table, quick toggle at chat input bottom
- **QueryToolHistory Tool**: `query_tool_history` supports querying complete original results of historical tool calls by tool_name, limit, message_id; on-demand retrieval in compact mode, also useful for deep troubleshooting in full mode
- **Context Token Visualization**: Real-time display of current context Token count at chat input bottom; purple "⚡ Compact" marker with precise discount algorithm in compact mode
- **Settings Page Context Mode Management**: New "Context Mode" config card with full/compact dual radio buttons + detailed usage instructions

### 🔧 Fixes & Optimizations

- **Input Not Clearing After Send**: Fixed residual content in input box after AI assistant message sent (root cause: Ant Design Vue `a-textarea` in `disabled` state doesn't respond to `v-model` changes in same render cycle; fixed with `await nextTick()` before disable + fallback clear logic)
- **Server Port Correction**: Corrected service port to 8084 (alignment)
- **application.yml Config Sync**: v1.0.9 config items completed

### 🛠️ Technical Architecture

- **ContextBuilder Refactoring**: New `buildMessagesFromHistory(conversationId, contextMode)` dual-mode message building method; `compactHistoryMessages()` core compact logic (tool result summarization + reasoning removal + token estimation); `buildCompactModeInstruction()` injects intelligent prompt directives
- **DeepSeekAnalyzer Enhancement**: Integrated compact context mode support, optimized analyzer collaboration with ContextBuilder
- **AgentForkManager Adaptation**: Sub-agent creation correctly propagates context mode configuration
- **DeepSeekServiceImpl Refactoring**: Message building pipeline integrated with ContextBuilder, unified context management
- **TokenEstimator**: New Token estimation utility class supporting message-list-level Token estimation
- **Config Layer Extension**: `DeepSeekConfig` adds `contextMode` field, `ChatRequest` adds `contextMode` parameter

### 🗄️ Database Changes

- `sys_config` table added `context_mode` config item (full/compact, default full)

### 🏷️ Version

- Backend: `1.0.8` → `1.0.9`
- Frontend: `1.0.5` → `1.0.9`
- Electron: `1.0.8` → `1.0.9`
- Artifact: `CodeCraft-Setup-1.0.8.exe` → `CodeCraft-Setup-1.0.9.exe`

### 📝 Documentation

- `README.md` updated project feature descriptions
- `BUILD_AND_RUN.md` version sync

---

## [1.0.8] - 2026-06-02

### 🎉 New Features

- **P2P Image/File Transfer**: Support sending images and files in chat
  - Images ≤20MB thumbnail preview + click to enlarge, >20MB auto-degrade to file transfer
  - Files max 2GB, chunked transfer (1MB/chunk), TLS encrypted channel
  - Files stored on disk (`data/p2p/received/{peerId}/{transferId}/`), database stores only metadata
  - Auto-generate thumbnails for received images, click files to open local directory
  - `p2p_chat_message` table adds 7 file metadata fields (`file_name`/`file_size`/`mime_type`/`file_category`/`transfer_id`/`file_status`/`local_path`)
  - New `FileTransferHandler` + `FileTransferManager` for independent file transfer protocol management
- **Input Area Enhancement**: Drag-and-drop send, Ctrl+V paste images, 📎 button file selection
- **P2P Node Management**: Offline nodes support reconnect/delete, auto-disable remote agent when peer offline

### 🔧 Fixes & Optimizations

- **P2P Panel Fixes**: reactive not imported, Token loss (FormData request + img tag), Desktop HeadlessException, filename loss (String.format % conflict), sender image flicker
- **http-client Fix**: FormData requests auto-skip Content-Type setting, headers explicitly merged to prevent token loss
- **TokenAuthenticationFilter**: Fixed authentication filter logic

### 📝 Documentation

- **README.md Streamlined**: Removed redundant descriptions, restructured as core feature overview + key feature summary

### 🗄️ Database Changes

- `p2p_chat_message` table added `file_name`/`file_size`/`mime_type`/`file_category`/`transfer_id`/`file_status`/`local_path` fields
- `P2pChatService` added `saveFileMessage()` and `findByTransferId()` methods

---

## [1.0.7] - 2026-05-31

### 🎉 New Features

- **Prompt Optimization**: Input box adds ✨ Optimize button, uses LLM to auto-rewrite user messages for clarity
  - Backend `PromptOptimizeService` + `PromptOptimizeController`, non-streaming calls via DeepSeek Flash
  - Frontend locks input + loading animation on click, optimized result auto-replaces original text
  - Optimization template focuses on "identifying vague references, clarifying operation intent, preserving original meaning"
- **Supplement Request (Mid-stream Injection)**: Can add supplementary requirements during AI execution, message injected into running ToolLoop
  - New `SupplementStore` message queue
  - Frontend `supplementRequest()` API + backend `/api/deepseek/supplement` endpoint

### 🎨 UI Optimization

- **Send Panel Redesign**: Unified button group style (attachment/optimize/send buttons no longer mismatched), dropdown selectors use emoji icons (🛡️Execute ⚡Model 💡Thinking), rounded corners aligned with Bento design language, full dark theme adaptation

### 🔧 Fixes & Optimizations

- **Optimize Button Loading Fix**: Manually toggle LoadingOutlined to resolve overflow issue with Ant Design `:loading`
- **Prompt Template Correction**: Added "Do not answer user's question" hard constraint to prevent optimizer from acting as dialogue role

---

## [1.0.6] - 2026-05-30

### 🎉 New Features

- **P2P Message Direction Awareness**: Frontend auto-distinguishes "sent" vs "received" messages based on `direction` field
- **P2P Agent Call Loading Animation**: Caller shows "AI is thinking..." loading state after initiating agent call
- **P2P Markdown Rendering**: Agent response content supports full Markdown rendering (code highlighting/tables/lists, etc.)
- **Session Auto-Rebuild**: When user clears chat history, P2P mapping auto-detects and rebuilds new session, preventing empty AI responses

### 🔧 Fixes & Optimizations

- **JSON Parsing Improvement**: `P2pController` switched to Jackson ObjectMapper for complete parsing, replacing string lookup approach
- **P2P Dark Mode**: Loading animation, message bubbles, send button dark theme adapted
- **Message Bubble Spacing Fix**: Fixed inconsistent chat message bubble spacing

### 📝 Documentation System

- **New `docs/` Directory**: Architecture panorama, tool system, core engine, P2P system, snapshot system, dev quickref, release checklist, FAQ (8 documents)
- **New `README` Doc Navigation Table**: Recommended docs by reader role
- **New `BUILD_AND_RUN` Lazy Channel**: One-click script build instructions

### 🤖 CI / Automation

- **New `.github/workflows/release.yml`**: Push `v*` tag auto-triggers Win/Mac/Linux 3-platform build + Release publish
- **New `scripts/` Directory**: One-click build scripts (`build.bat` / `build.sh`) + version sync script

---

## [1.0.5] - 2026-05-28

### 🎉 New Features

- **P2P Remote Collaboration**: New peer-to-peer remote Agent invocation system supporting secure device-to-device direct communication
  - Netty TCP Server/Client for high-performance async network communication
  - Protobuf efficient binary serialization (message protocol)
  - TLS self-signed certificate encrypted communication (BouncyCastle)
  - QR code scan pairing (ZXing), no manual address entry needed
  - Agent authorization sharing (bidirectional authorization management panel)
  - P2P chat messages fully persisted and queryable
- **P2P Frontend Panel**: `P2pPanel.vue` component, supports connection status display, message send/receive, authorization management
- **P2P Menu Item**: Left settings menu adds "P2P Connection" entry

### 🎨 UI Optimization

- **Sidebar Redesign**: Layout.vue upgraded to Bento card style, CSS variable system + micro-interaction animations
- **Theme Toggle**: Supports light/dark/auto three modes, one-click toggle at sidebar bottom
- **Menu Item Overflow Tooltip**: Menu items add title attribute, collapsed state hover shows full name
- **Collapse Animation**: Sidebar collapse/expand transition smoother (cubic-bezier easing)

### 🔧 Fixes & Optimizations

- **Electron Cache Cleanup**: Auto-clear HTTP cache after overwrite install to prevent white screen from old cache
- **Electron Firewall Management**: Auto-register P2P port firewall rule on startup, auto-clean on exit
- **Message Bubble Spacing Fix**: Virtual scroller message items use `padding-bottom` instead of `margin-bottom` to fix bubble sticking
- **Dark Mode Send Button**: disabled state background color adapted for dark theme
- **Thinking Process Header Layout**: Skill tag overflow handling improved, `flex-wrap: nowrap` + reduced max width
- **Skill List Dark Mode**: SkillList component fully adapted for dark mode (cards, text, tags, etc.)
- **Skill Management TransitionGroup**: Added `tag="div"` and `min-height: 0` to fix transition animation layout issues

### 🗄️ Database Changes

- New `p2p_chat_message` table: P2P chat record storage
- New `p2p_agent_authorization` table: P2P Agent authorization records
- New `p2p_agent_conversation` table: P2P Agent session mapping
- New menu item: P2P Connection (menu ID=13, SETTING type)

### 🏷️ Version

- Backend: `1.0.4` → `1.0.5`
- Frontend: `1.0.4` → `1.0.5`
- Electron: `1.0.4` → `1.0.5`
- Artifact: `CodeCraft-Setup-1.0.4.exe` → `CodeCraft-Setup-1.0.5.exe`

### 📄 Documentation

- `README.md` added P2P remote collaboration feature description
- `BUILD_AND_RUN.md` version sync
- All `.md` docs version synced to `1.0.5`

---

## [1.0.4] - 2026-05-26

### 🏷️ Version

- Backend: `1.0.3` → `1.0.4`
- Frontend: `1.0.1` → `1.0.4`
- Electron: `1.0.3` → `1.0.4`
- Artifact: `CodeCraft-Setup-1.0.3.exe` → `CodeCraft-Setup-1.0.4.exe`

### 📄 Documentation

- All `.md` docs version synced to `1.0.4`

---

## [1.0.3] - 2026-05-25

### 🎉 New Features

- **Agent Selector Expand/Collapse**: AgentSelector defaults to showing first 3 agents, "Show All" button when more than 3, preventing crowding
- **Skill List by Confidence**: SkillList sorted by confidence descending, same confidence by creation time ascending, most effective skills shown first
- **Schedule Task by Agent Filter**: ScheduleTaskView adds Agent filter dropdown for quick filtering by specified agent
- **Skill Tag Overflow**: CodeAssistantView skill match tags add title attribute and overflow ellipsis style, long skill names won't break layout

### 🔧 Fixes & Optimizations

- **Main Content Scrolling Fix**: Layout.vue main-content `overflow` from `hidden` to `overflow-y: auto`, fixing unscrollable content in some scenarios
- **Skill Match Forced Truncation**: SkillMatcher.java adds forced truncation logic ensuring returned skills don't exceed TOP_K limit, preventing fallback logic from exceeding skill count

### 🏷️ Version

- Backend: `1.0.2` → `1.0.3`
- Electron: `1.0.2` → `1.0.3`
- Artifact: `CodeCraft-Setup-1.0.2.exe` → `CodeCraft-Setup-1.0.3.exe`

---

## [1.0.2] - 2026-05-25

### 🎉 New Features

- **Tool Selection Grouped by Category**: Agent management and skill management tool selection area changed to collapsible panels grouped by category, each tool with function description and high-risk marker ⚠️
- **Backend Tool Registry API**: New `GET /api/tools/registry` endpoint returning all tools grouped by category (with descriptions and risk levels)
- **Multi-Agent Background Streaming Switching**: Switching agents keeps background streams running, returning to agent auto-restores stream state and stop button, supporting multiple agents streaming in parallel

### 🔧 Fixes & Optimizations

- **Work Directory Check**: Sending message without work directory set prompts user, won't default to project root
- **File Tab Loading State**: Fixed "Loading..." text not hiding after load completes
- **File Tree Default Display**: Fixed file tree defaulting to project root directory when no work directory selected
- **Stream Stop Button**: Fixed stop button not canceling backend task (cancelTask not called)
- **Message Blank After Stream Stop**: Fixed half-output message lost becoming blank after clicking stop
- **Stop Button Needs Double Click**: Fixed first stop ineffective due to `checkAndReconnect` reconnection
- **agent_task Schema SQL**: Fixed H2 incompatible `ENGINE=InnoDB` syntax causing task record creation failure
- **Tool Selection Style Sync**: Agent management and skill management tool selection area styles fully unified

### 🗄️ Database Changes

- `schema.sql` added `agent_task` table creation statement (with `pending_question_uuid` and `pending_question_text` fields and indexes)
- Fixed `agent_task` CREATE TABLE dynamic SQL H2 compatibility

### 🏷️ Version

- Backend: `1.0.1` → `1.0.2`
- Frontend: `1.0.1` → `1.0.2`
- Electron: `1.0.1` → `1.0.2`
- Artifact: `CodeCraft-Setup-1.0.1.exe` → `CodeCraft-Setup-1.0.2.exe`

---

## [1.0.1] - 2026-05-24

### 🎉 New Features

- **Agent Configuration Management**: Support creating and managing multiple custom AI Agents, each independently configurable with system prompt, tool set, AI model (e.g., deepseek-v4-flash), thinking mode (non-thinking/thinking/thinking_max), and execution mode (auto/manual)
- **Agent Selector**: New AgentSelector component at top of chat interface for quick agent switching
- **Skill Management Standalone Page**: New `/skill-manage` route and SkillManageView, supporting visual CRUD for skills, skills can bind to specific Agent configuration
- **Session-Level Work Directory**: Conversation entity adds `workDir` field, sessions can bind independent work directories
- **Agent Config Association**: Conversations, skills, scheduled tasks all add `agentConfigId` field, supporting binding to specified Agent configuration

### 🔧 Improvements

- **Frontend Menu Reorganization**: Left menu bar restructured as grouped layout ("Chat" group + "Settings" group); LINK type menus in chat group, SETTING type menus in settings group
- **Menu Item Name Optimization**: "Code Assistant" → "AI Assistant"
- **Frontend API Unification**: Skill API migrated from native `fetch` to unified `request` utility, interface more standardized
- **Chat API Extension**: `ChatRequest` and `StreamChatOptions` add `agentConfigId` optional parameter
- **Conversation API Extension**: `getConversationList` supports filtering by `agentConfigId`
- **ScheduleTask API Extension**: `ScheduleTaskItem` and `CreateTaskParams` add `agentConfigId` field
- **Frontend Build Script Optimization**: `build` command removes `vue-tsc -b` pre-check, new standalone `typecheck` command

### 🗄️ Database Changes

- New `agent_config` table: stores custom Agent configurations, includes built-in "Code Assistant" Agent (ID=1, immutable/undeletable)
- `conversation` table adds `agent_config_id` and `work_dir` fields
- `skill` table adds `agent_config_id` field (null=global skill)
- `schedule_task` table adds `agent_config_id` field
- New menu items: Agent Management (`/agent-config`), Skill Management (`/skill-manage`)

### 🏷️ Version

- Backend: `0.0.1-SNAPSHOT` → `1.0.1`
- Frontend: `0.0.0` → `1.0.1`
- Electron: `1.0.0` → `1.0.1`
- Artifact: `CodeCraft-Setup-1.0.0.exe` → `CodeCraft-Setup-1.0.1.exe`

### 📄 Documentation

- `README.md` updated feature descriptions and project structure
- `BUILD_AND_RUN.md` updated version references
- New `CHANGELOG.md` (this document)

---

## [1.0.0] - 2026-05-19

### First Official Release

- 🤖 AI Agent multi-tool invocation (30+ tools: file read/write, code search, command execution, Git operations, API calls, etc.)
- 🧩 Task decomposition and parallel sub-agent execution
- 🔄 Auto error correction and retry mechanism
- 🎯 Skill system: supports creating and managing reusable skills
- 👨‍💻 Coding assistance: code generation, file browsing/editing, code search, diff comparison, file snapshots
- 🔧 Project management: Maven build, Git integration, project structure analysis
- 🗄️ H2 embedded database (zero-config) + Caffeine in-memory cache
- 🖥️ Electron desktop application (Windows/macOS/Linux), built-in JRE no Java installation needed
- 🔐 User authentication and permission management (Token auth, role permissions, menu permissions)
- ⏰ Scheduled task scheduling (Cron expressions + one-time tasks)
- 📝 System log viewer
- 🌐 Built-in network proxy support
