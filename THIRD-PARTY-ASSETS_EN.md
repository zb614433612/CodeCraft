> 🌐 中文版：[🇨🇳 THIRD-PARTY-ASSETS](./THIRD-PARTY-ASSETS.md)

# Third-Party Assets & Attribution

Files listed here are **NOT covered by the repository-level MIT license** (file-level carve-out: the
license of each asset below supersedes the repository MIT license). Today there is exactly one group:
the 5 built-in desktop-pet avatars (`/pet`).

---

## 1. Desktop pet avatars (5 sets)

**License (uniform): [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/)** — Attribution · NonCommercial · ShareAlike.
**"NonCommercial" is a hard constraint**: these assets **must not ship in a commercial release** (assumption Q12 = non-commercial use).
If the product ever goes commercial, replace `frontend-v3/src/utils/pet-avatars/sources/dafeiyu.ts`
(and any other `sources/*.ts` referencing CC assets) plus `frontend-v3/src/utils/pet-avatars/media/*` —
**no code change is required** (the `/pet` footer attribution line is rendered from the manifest's `credit`
field, it is not hard-coded).

| Avatar | Shipped files | Original author / repository | License | Modified? |
|---|---|---|---|---|
| **大肥鱼** (DeepSeek whale girl) | `media/dafeiyu/st{1,2,3}.png` (320×320, transparent) | Illustration concept "溟月" by **@上善无形** (bilibili); DeepSeek edition design by **@ZipZipPipe** (bilibili); assets from **[PC2005-cloud/dsh-pet](https://github.com/PC2005-cloud/dsh-pet)** | CC BY-NC-SA 4.0 | **Yes**: frames extracted from the dsh-pet preview GIF, re-laid out on a 320×320 transparent canvas |
| **GPT** | `media/gpt/st{1,2,3}.webp` | **[CrossPet](https://github.com/lokicorvus/crosspet)** (`characters/gpt/`); character design @ZipZipPipe; art re-drawn by CrossPet AI | CC BY-NC-SA 4.0 | **Yes**: scaled and composited onto a 320×320 transparent canvas |
| **Claude** | `media/claude/st{1,2,3}.webp` | Same as above (`characters/claude/`) | CC BY-NC-SA 4.0 | Same |
| **豆包** | `media/doubao/st{1,2,3}.webp` | Same as above (`characters/doubao/`) | CC BY-NC-SA 4.0 | Same |
| **Gemini** | `media/gemini/st{1,2,3}.webp` | Same as above (`characters/gemini/`) | CC BY-NC-SA 4.0 | Same |

**"Unofficial" notice (must be kept together with the assets)**:

> These avatars are original Q-style fan art, unrelated to any AI brand; they are unofficial and for personal use only.

All 5 are **unofficial fan characters**: not affiliated with OpenAI / Anthropic / ByteDance / Google; no official
artwork, official logo or official wordmark is used. The CrossPet license text lives in the upstream
repository's `LICENSE` (CC BY-NC-SA 4.0).

**Redistribution**: when publishing derivative works, include the upstream repository URLs
(`github.com/PC2005-cloud/dsh-pet`, `github.com/lokicorvus/crosspet`) and the CC BY-NC-SA 4.0 link;
derivatives must be shared under the same license.

---

## 2. Where these assets appear

| Location | Notes |
|---|---|
| `/pet` page footer | Line 1 is the fixed statement; line 2+ is rendered from each avatar's `credit` field |
| Desktop pet window | Bitmaps rendered by `PetAvatar.vue` (bundled offline, no external links) |
| This file + `README.md` / `README_EN.md` + `docs/ARCHITECTURE.md` (+ `_EN`) | Attribution & license |
| `frontend-v3/src/utils/pet-avatars/sources/*.ts` | File header carries author / repo / license / "not MIT" note; `credit` field ships in the bundle |

---

## 3. How to verify

`cd frontend-v3 && npm run check:pet` checks: 5 sets × 3 states present, files exist, size/pixel budgets,
no `http(s)` external links (attribution URLs only live inside the `credit` metadata). Before a release,
manually confirm this table matches the `credit` fields in `sources/*.ts`.

---

## 4. Repository license vs. asset license

- Everything else in this repository: **[MIT](./LICENSE)**.
- The assets listed above: **CC BY-NC-SA 4.0**, **not** MIT (file-level carve-out).
- No conflict: MIT covers the code only; copying, modifying and distributing the assets is governed by CC BY-NC-SA 4.0.
