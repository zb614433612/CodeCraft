> 🌐 English Version：[🇬🇧 THIRD-PARTY-ASSETS_EN](./THIRD-PARTY-ASSETS_EN.md)

# 第三方素材与署名（Third-Party Assets）

本文件列出自本仓库**不适用根目录 MIT 许可**的第三方素材（file-level carve-out：这些文件各自的许可
取代仓库级 MIT 许可）。目前只有一处：桌宠（`/pet`）内置的 5 套形象素材。

> **S-9 变更（REQ-20261219-001 第 9 轮 · 真动画）**：素材形态由 `image`（单帧 webp + CSS 变换）
> 换成 **`video`（VP9-alpha webm 帧动画）**，每套 **13 段**（`idle` 1 + `walk` 1 + `drag` 1 +
> `tap01..tap10`）→ 5 套共 **65 段**（≤13 MB）。**4 套形象已更换来源**（CrossPet → `dsh-pet-ai-sisters`
> 的 Q 版 chibi），因此**署名与许可改为「按套」**（不再统一 CC BY-NC-SA 4.0）。

---

## 1. 桌宠形象素材（5 套 · 按套许可）

| 形象 | 进包文件 | 原作者 / 仓库 | 许可 | 是否修改 |
|---|---|---|---|---|
| **大肥鱼**（DeepSeek 鲸鱼娘） | `media/dafeiyu/{idle,walk,drag,tap01..tap10}.webm`（13 段 · 360×360） | 形象原型「溟月」**@上善无形**（B 站）；DeepSeek 版设计 **@ZipZipPipe**（B 站）；素材来自 **[PC2005-cloud/dsh-pet](https://github.com/PC2005-cloud/dsh-pet)**（`dsh-pet/assets/webm/`） | **CC BY-NC-SA 4.0**（署名 · **非商业** · 相同方式共享） | **是**：从 dsh-pet 的 webm 选段 → 按 13 段规格重编码为 VP9-alpha / 24fps |
| **GPT** | `media/gpt/{idle,walk,drag,tap01..tap10}.webm`（13 段 · 480×480） | **[linyucion/dsh-pet-ai-sisters](https://github.com/linyucion/dsh-pet-ai-sisters)**（`pet/chatgpt-animation/`） | **MIT**（Copyright (c) 2026 linyucion） | **是**：选段 + 重编码（VP9-alpha / 24fps） |
| **Claude** | `media/claude/…webm`（13 段 · 480×480） | 同上（`pet/claude-animation/`） | **MIT** | 同上 |
| **豆包** | `media/doubao/…webm`（13 段 · 480×480） | 同上（`pet/doubao-animation/`） | **MIT** | 同上 |
| **Gemini** | `media/gemini/…webm`（13 段 · 480×480） | 同上（`pet/gemini-animation/`） | **MIT** | 同上 |

### 1.1 4 套 MIT 素材的**必须保留内容**

1. **原样附 LICENSE 全文**（上游 MIT 全文，含 `AI Co-Creator & Ecosystem Attribution Notice` 段）——
   随包文件：`02-设计图/素材/LICENSE-dsh-pet-ai-sisters.txt`（1,762 字符，与本文件同仓库可查）；
2. **Co-Creator 段**：Gemini / OpenAI gpt-image-1.5 / MiniMax-H3 / 阿里通义 Wan 等工具署名 + **上游 `dsh-pet` 致谢**；
3. **不支持**「AI 生成 + 工具/日期」这套写法用于本路径 —— 它**只在走 13 §2.5 自制路径时**才适用（条件句）。

### 1.2 大肥鱼（CC BY-NC-SA 4.0）的硬约束

**「非商业」是硬约束**：大肥鱼素材**不得用于商业发行版**（Q12 假设 = 非商业用途）。若将来商业化，
必须替换大肥鱼素材（`sources/dafeiyu.ts` + `media/dafeiyu/*`）—— **代码零改动**（`/pet` 页脚的形象署名行
由素材清单的 `credit` 字段渲染，不是硬编码 ⇒ 换清单即换署名）。
**4 套 MIT 素材可商用**（须保留 MIT 署名与 LICENSE 全文）。

**「非官方」声明（必须随素材一起保留）**：

> 本页形象为原创 Q 版二次创作，与各 AI 品牌官方无关，非官方形象，仅供个人使用。

5 套均为**非官方同人角色**：与 OpenAI / Anthropic / 字节跳动 / Google **无关联**，未使用任何官方立绘、
官方 logo 或官方字标。

**再分发要求**：

- 大肥鱼：公开二创须附 `github.com/PC2005-cloud/dsh-pet` 与
  [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/deed.zh) 协议链接；派生作品须以相同协议共享；
- 4 套（MIT）：保留 MIT 署名 + 上方 LICENSE 全文（含 Co-Creator 段）。

---

## 2. 这些素材出现在产品的哪些地方

| 位置 | 说明 |
|---|---|
| `/pet` 页页脚 | **3 行**：① 非官方声明（固定句）② 大肥鱼 CC BY-NC-SA 4.0 行 ③ 4 套 MIT/LS 行 —— 由素材清单 `credit` 渲染（每套一行） |
| 桌宠悬浮窗 | 通过 `PetAvatarMedia.vue` 播入包 `<video>`（**离线内置、无外链**） |
| 本文件 + `README.md` / `README_EN.md` + `docs/ARCHITECTURE.md`（中英成对） | 署名与许可说明（**按套**） |
| `frontend-v3/src/utils/pet-avatars/sources/*.ts` | 每个文件头部注释含**按套**的作者 / 仓库 / 许可，`credit` 字段进包可查 |
| `02-设计图/素材/LICENSE-dsh-pet-ai-sisters.txt` | 4 套 MIT 的 **LICENSE 全文 + Co-Creator 段**（随包） |

---

## 3. 核对方式

`cd frontend-v3 && npm run check:pet` 会校验（**⑨-d′**）：`sources/*.ts` 的 `credit` 常量按套
（大肥鱼 `cc-by-nc-sa-4.0` / 4 套 `mit`）、4 套署名指向 `linyucion/dsh-pet-ai-sisters`、
**无 CrossPet 残留**、无「AI 生成」字样、manifest 的 `licenseSummary` 按套且 `licenseFile` 存在并含
`Co-Creator` 段。发布前另需人工核对本表署名是否与 `sources/*.ts` 的 `credit` 一致。

---

## 4. 仓库许可与素材许可的关系

- 仓库其余代码：**[MIT](./LICENSE)**（含已移除的旧静态帧 webp 与全 code）。
- **大肥鱼素材**：**CC BY-NC-SA 4.0**，**不适用** MIT（file-level carve-out）。
- **GPT / Claude / 豆包 / Gemini 素材**：**MIT**（与仓库同源许可，但**仍须保留署名 + LICENSE 全文 + Co-Creator 段**）。
- 二者不冲突：MIT 只覆盖代码与 4 套 MIT 素材；大肥鱼素材的复制、修改、分发一律以 CC BY-NC-SA 4.0 为准。
