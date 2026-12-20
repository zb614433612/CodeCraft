> 🌐 中文版：[🇨🇳 THIRD-PARTY-ASSETS](./THIRD-PARTY-ASSETS.md)

# Third-Party Assets & Attribution

Files listed here are **NOT covered by the repository-level MIT license** (file-level carve-out: the
license of each asset below supersedes the repository MIT license). Today there is exactly one group:
the 5 built-in desktop-pet avatars (`/pet`).

> **S-9 change (REQ-20261219-001 round 9 · real animation)**: the asset form went from `image`
> (single-frame webp + CSS transforms) to **`video` (VP9-alpha webm frame animation)**, **13 segments
> per set** (`idle` 1 + `walk` 1 + `drag` 1 + `tap01..tap10`) → **65 segments** across 5 sets (≤13 MB).
> **The 4 sets changed source** (CrossPet → the Q-style chibi sets of `dsh-pet-ai-sisters`), so
> **attribution & license are now per-set** (no longer a uniform CC BY-NC-SA 4.0).

---

## 1. Desktop pet avatars (5 sets · per-set license)

| Avatar | Shipped files | Original author / repository | License | Modified? |
|---|---|---|---|---|
| **大肥鱼** (DeepSeek whale girl) | `media/dafeiyu/{idle,walk,drag,tap01..tap10}.webm` (13 segments · 360×360) | Concept "溟月" by **@上善无形** (bilibili); DeepSeek edition design by **@ZipZipPipe** (bilibili); assets from **[PC2005-cloud/dsh-pet](https://github.com/PC2005-cloud/dsh-pet)** (`dsh-pet/assets/webm/`) | **CC BY-NC-SA 4.0** (Attribution · **NonCommercial** · ShareAlike) | **Yes**: segments picked from the dsh-pet webm and re-encoded to the 13-segment spec (VP9-alpha / 24fps) |
| **GPT** | `media/gpt/{idle,walk,drag,tap01..tap10}.webm` (13 segments · 480×480) | **[linyucion/dsh-pet-ai-sisters](https://github.com/linyucion/dsh-pet-ai-sisters)** (`pet/chatgpt-animation/`) | **MIT** (Copyright (c) 2026 linyucion) | **Yes**: segment selection + re-encode (VP9-alpha / 24fps) |
| **Claude** | `media/claude/…webm` (13 segments · 480×480) | Same (`pet/claude-animation/`) | **MIT** | Same |
| **豆包** | `media/doubao/…webm` (13 segments · 480×480) | Same (`pet/doubao-animation/`) | **MIT** | Same |
| **Gemini** | `media/gemini/…webm` (13 segments · 480×480) | Same (`pet/gemini-animation/`) | **MIT** | Same |

### 1.1 What MUST be preserved for the 4 MIT sets

1. **The full MIT LICENSE text, verbatim** (upstream, including its `AI Co-Creator & Ecosystem Attribution
   Notice` section) — shipped as `02-设计图/素材/LICENSE-dsh-pet-ai-sisters.txt` (1,762 chars);
2. **The Co-Creator section**: Gemini / OpenAI gpt-image-1.5 / MiniMax-H3 / Alibaba Tongyi Wan credits plus
   an acknowledgement of the upstream **`dsh-pet`**;
3. Do **not** use the "AI-generated + tool/date" wording for this path — it only applies to the self-made
   path of 13 §2.5 (conditional clause).

### 1.2 Hard constraint for 大肥鱼 (CC BY-NC-SA 4.0)

**"NonCommercial" is a hard constraint**: the 大肥鱼 assets **must not ship in a commercial release**
(assumption Q12 = non-commercial use). If the product ever goes commercial, replace the 大肥鱼 assets
(`sources/dafeiyu.ts` + `media/dafeiyu/*`) — **no code change is required** (the `/pet` footer attribution
line is rendered from the manifest's `credit` field, not hard-coded).
**The 4 MIT sets may be used commercially** (keep the MIT attribution and the full LICENSE text).

**"Unofficial" notice (must be kept together with the assets)**:

> These avatars are original Q-style fan art, unrelated to any AI brand; they are unofficial and for personal use only.

All 5 are **unofficial fan characters**: not affiliated with OpenAI / Anthropic / ByteDance / Google; no
official artwork, official logo or official wordmark is used.

**Redistribution**:

- 大肥鱼: include `github.com/PC2005-cloud/dsh-pet` and the
  [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/) link; derivatives must be shared
  under the same license;
- 4 sets (MIT): keep the MIT attribution and the full LICENSE text (with the Co-Creator section).

---

## 2. Where these assets appear

| Location | Notes |
|---|---|
| `/pet` page footer | **3 lines**: (1) the fixed unofficial statement (2) 大肥鱼 CC BY-NC-SA 4.0 line (3) the 4-set MIT/LS line — rendered from the manifest `credit` fields |
| Desktop pet window | Plays bundled `<video>` via `PetAvatarMedia.vue` (**offline, no external links**) |
| This file + `README.md` / `README_EN.md` + `docs/ARCHITECTURE.md` (+ `_EN`) | Attribution & license (**per set**) |
| `frontend-v3/src/utils/pet-avatars/sources/*.ts` | File header carries the **per-set** author / repo / license; `credit` field ships in the bundle |
| `02-设计图/素材/LICENSE-dsh-pet-ai-sisters.txt` | Full MIT LICENSE + Co-Creator section for the 4 sets |

---

## 3. How to verify

`cd frontend-v3 && npm run check:pet` checks (**⑨-d′**): the `credit` constant in `sources/*.ts` is per-set
(大肥鱼 `cc-by-nc-sa-4.0` / 4 sets `mit`), the 4 sets point to `linyucion/dsh-pet-ai-sisters`, **no CrossPet
residue**, no "AI generated" wording, and the manifest `licenseSummary` is per-set with an existing
`licenseFile` containing the `Co-Creator` section. Before a release, manually confirm this table matches the
`credit` fields in `sources/*.ts`.

---

## 4. Repository license vs. asset license

- Everything else in this repository: **[MIT](./LICENSE)** (all code + the removed legacy static webp frames).
- **大肥鱼 assets**: **CC BY-NC-SA 4.0**, **not** MIT (file-level carve-out).
- **GPT / Claude / 豆包 / Gemini assets**: **MIT** (same as the repo, but you must still keep the
  attribution + full LICENSE text + Co-Creator section).
- No conflict: MIT covers the code and the 4 MIT sets; copying, modifying and distributing the 大肥鱼 assets
  is governed by CC BY-NC-SA 4.0.
