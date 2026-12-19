> 🌐 English Version：[🇬🇧 THIRD-PARTY-ASSETS_EN](./THIRD-PARTY-ASSETS_EN.md)

# 第三方素材与署名（Third-Party Assets）

本文件列出自本仓库**不适用根目录 MIT 许可**的第三方素材（file-level carve-out：这些文件各自的许可
取代仓库级 MIT 许可）。目前只有一处：桌宠（`/pet`）内置的 5 套形象素材。

---

## 1. 桌宠形象素材（5 套）

**统一许可：[CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/deed.zh)**（署名 · 非商业性使用 · 相同方式共享）
**其中「非商业」是硬约束**：这些素材**不得用于商业发行版**（Q12 假设 = 非商业用途）。若将来商业化，
必须替换 `frontend-v3/src/utils/pet-avatars/sources/dafeiyu.ts`（及其它引用 CC 素材的 `sources/*.ts`）
与 `frontend-v3/src/utils/pet-avatars/media/*`，**代码零改动**（注：`/pet` 页脚的形象署名行由
素材清单的 `credit` 字段渲染，不是硬编码 —— 换清单即换署名）。

| 形象 | 进包文件 | 原作者 / 仓库 | 许可 | 是否修改 |
|---|---|---|---|---|
| **大肥鱼**（DeepSeek 鲸鱼娘） | `media/dafeiyu/st{1,2,3}.png`（320×320 透明画布） | 形象原型「溟月」**@上善无形**（B 站）；DeepSeek 版设计 **@ZipZipPipe**（B 站）；素材来自 **[PC2005-cloud/dsh-pet](https://github.com/PC2005-cloud/dsh-pet)**（`dsh-pet/assets/preview`） | CC BY-NC-SA 4.0 | **是**：由 dsh-pet 的 preview GIF 抽帧 → 重排版为 320×320 透明画布 |
| **GPT**（ChatGPT 娘） | `media/gpt/st{1,2,3}.webp` | **[CrossPet](https://github.com/lokicorvus/crosspet)**（`characters/gpt/`）；角色设定 @ZipZipPipe（B 站）；立绘为 CrossPet AI 重绘 | CC BY-NC-SA 4.0 | **是**：等比缩放并合成到 320×320 透明画布 |
| **Claude**（Claude 娘） | `media/claude/st{1,2,3}.webp` | 同上（`characters/claude/`） | CC BY-NC-SA 4.0 | 同上 |
| **豆包**（豆包娘） | `media/doubao/st{1,2,3}.webp` | 同上（`characters/doubao/`） | CC BY-NC-SA 4.0 | 同上 |
| **Gemini**（Gemini 娘） | `media/gemini/st{1,2,3}.webp` | 同上（`characters/gemini/`） | CC BY-NC-SA 4.0 | 同上 |

**「非官方」声明（必须随素材一起保留）**：

> 本页形象为原创 Q 版二次创作，与各 AI 品牌官方无关，非官方形象，仅供个人使用。

5 套均为**非官方同人角色**：与 OpenAI / Anthropic / 字节跳动 / Google **无关联**，未使用任何官方立绘、
官方 logo 或官方字标。CrossPet 的角色许可原文见素材来源仓库的 `LICENSE`（CC BY-NC-SA 4.0）。

**再分发要求**：二创作品公开时须附原作者仓库地址（`github.com/PC2005-cloud/dsh-pet`、
`github.com/lokicorvus/crosspet`）与 CC BY-NC-SA 4.0 协议链接；派生作品须以相同协议共享。

---

## 2. 这些素材出现在产品的哪些地方

| 位置 | 说明 |
|---|---|
| `/pet` 页页脚 | 第 1 行固定声明句；第 2 行起由素材清单 `credit` 渲染（每套一行） |
| 桌宠悬浮窗 | 通过 `PetAvatar.vue` 渲染进包位图（离线内置，无外链） |
| 本文件 + `README.md` / `README_EN.md` + `docs/ARCHITECTURE.md`（中英成对） | 署名与许可说明 |
| `frontend-v3/src/utils/pet-avatars/sources/*.ts` | 每个文件头部注释含作者 / 仓库 / 许可 / 「不适用 MIT」声明，`credit` 字段进包可查 |

---

## 3. 核对方式

`cd frontend-v3 && npm run check:pet` 会校验：5 套 × 3 态齐全、素材文件存在、体积与像素符合预算、
无 http(s) 外链（署名 URL 只出现在 `credit` 元数据里）。发布前另需人工核对本表的署名是否与
`sources/*.ts` 的 `credit` 一致。

---

## 4. 仓库许可与素材许可的关系

- 仓库其余代码：**[MIT](./LICENSE)**。
- 本文件列出的素材：**CC BY-NC-SA 4.0**，**不适用** MIT（file-level carve-out）。
- 二者不冲突：MIT 只覆盖代码；素材的复制、修改、分发一律以 CC BY-NC-SA 4.0 为准。
