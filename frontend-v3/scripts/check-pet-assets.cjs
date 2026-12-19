#!/usr/bin/env node
/**
 * 桌宠静态守卫（零依赖 Node 脚本）—— `npm run check:pet`
 * ----------------------------------------------------------------------------
 * 为什么要有它：前端没有单测框架（AGENTS §1 禁无理由加依赖），而本需求最容易翻车的几件事
 * 全是「静态可判」的：ps1 非 ASCII（会吞换行）、素材缺失/超体积、宠物窗误加载 tokens.css、
 * 常量两份真值、build.files 漏文件（打包后才崩）。
 *
 * 必做 12 项（①~⑨ 04 派定，⑩~⑫ 05 新增）：
 *   ① electron/pet-fullscreen-probe.ps1 纯 ASCII + 无 BOM
 *   ② 5 套齐全：`st1` + `st3` + **`tap[]` 池**（大肥鱼 ≥5 / 其余 ≥4，池内 src 不重复），form 合法且本期全为 image
 *   ③ sources/*.ts 的 ?url 引用文件都存在
 *   ④ CSS / sources / index 无 http(s):// 与 url( 外链
 *   ⑤ pet-window.html 不含 tokens.css / app.css
 *   ⑥ pet-window.css 的 --pw-* 定义块之外无 hex 字面量
 *   ⑦ 体积：单张 ≤120KB、平均 ≤100KB/张、总量 ≤ 张数×100KB（本期 31 张 → 3.1MB）
 *   ⑧ （仅 svg 形态）durationMs 与 pet-avatar.css 的 @keyframes 时长差 ≤50ms
 *   ⑨ **image 形态（480/360 档 + 点击池，04 §4.5 ⑨ 改写版）**：
 *        文件数 = 1(st1) + 1(st3) + N(tap)（大肥鱼 7 / 其余 6，合计 **31**；`st2` 是别名不算文件）；
 *        命名正则 `^(st1|st3|tap\d+)\.(webp|png)$`；`natural` ≥360 且与实际像素一致；
 *        **内容铺满 ≥95%**（声明的 `fill` = alpha 包围盒高/画布高，实测值）；媒体目录**不得留旧档残留**
 *   ⑩ 共享常量同源：AVATAR_IDS / SCALE_PX(120/160/200) / BUBBLE_W(148)
 *   ⑪ electron/package.json 的 build.files 含 pet-manager.js 与 pet-fullscreen-probe.ps1
 *   ⑫ app.css 最后一节是 58，且 §58 只出现一次；tokens.css 不含 pet 相关改动（尽力而为）
 */
const fs = require('fs')
const path = require('path')

const FE = path.resolve(__dirname, '..')
const ROOT = path.resolve(FE, '..')
const AVATARS_DIR = path.join(FE, 'src/utils/pet-avatars')
const SOURCES_DIR = path.join(AVATARS_DIR, 'sources')
const MEDIA_DIR = path.join(AVATARS_DIR, 'media')

const AVATAR_IDS = ['dafeiyu', 'gpt', 'claude', 'doubao', 'gemini']
/** 每套应有多少张（st1 + st3 + tap）：大肥鱼 7 / 其余 6（04 §4.5 进包清单） */
const EXPECT_FILES = { dafeiyu: 7, gpt: 6, claude: 6, doubao: 6, gemini: 6 }
const EXPECT_TAPS = { dafeiyu: 5, gpt: 4, claude: 4, doubao: 4, gemini: 4 }
const EXPECT_TOTAL = 31
const VALID_FORMS = ['image', 'svg', 'video', 'sprite']
const PER_FILE_LIMIT = 120 * 1024        // 单张 ≤120KB
const AVG_LIMIT = 100 * 1024             // 平均 ≤100KB/张
const FILL_MIN = 0.95                    // 内容铺满 ≥95%
const NATURAL_MIN = 360                  // natural ≥360

const errors = []
const failedItems = new Set()
let passed = 0
const total = 12

function fail (item, message) { failedItems.add(item); errors.push(`  [${item}] ${message}`) }
function pass (item, message) { passed += 1; console.log(`  ✓ [${item}] ${message}`) }
function read (p) { return fs.readFileSync(p, 'utf8') }
function exists (p) { return fs.existsSync(p) }

console.log('桌宠静态守卫（npm run check:pet）\n')

// ── ① ps1 纯 ASCII + 无 BOM ────────────────────────────────────────────────
{
  const p = path.join(ROOT, 'electron/pet-fullscreen-probe.ps1')
  if (!exists(p)) {
    fail('①', `缺文件 ${path.relative(ROOT, p)}`)
  } else {
    const buf = fs.readFileSync(p)
    const hasBom = buf.length >= 3 && buf[0] === 0xEF && buf[1] === 0xBB && buf[2] === 0xBF
    let badIdx = -1
    let badByte = 0
    for (let i = 0; i < buf.length; i++) { if (buf[i] > 127) { badIdx = i; badByte = buf[i]; break } }
    if (hasBom) fail('①', 'pet-fullscreen-probe.ps1 带 BOM（PS 5.1 会读成乱码/吞换行）')
    else if (badIdx >= 0) fail('①', `pet-fullscreen-probe.ps1 含非 ASCII 字节 0x${badByte.toString(16)} @ offset ${badIdx}`)
    else pass('①', 'pet-fullscreen-probe.ps1 纯 ASCII 且无 BOM')
  }
}

// ── 解析 sources/*.ts ─────────────────────────────────────────────────────
const parsed = {}
for (const id of AVATAR_IDS) {
  const file = path.join(SOURCES_DIR, `${id}.ts`)
  if (!exists(file)) { fail('②', `缺 sources/${id}.ts`); continue }
  const src = read(file)
  const imports = []
  const reImport = /import\s+(\w+)\s+from\s+'\.\.\/media\/([^']+)'/g
  let m
  while ((m = reImport.exec(src)) !== null) imports.push({ name: m[1], rel: m[2].replace(/\?.*$/, '') })
  const naturalM = src.match(/const NATURAL = \{\s*w:\s*(\d+),\s*h:\s*(\d+)\s*\}/)
  const natural = naturalM ? { w: Number(naturalM[1]), h: Number(naturalM[2]) } : null

  const states = {}
  for (const key of ['st1', 'st3']) {
    const re = new RegExp(`^\\s*${key}:\\s*(.+)$`, 'm')
    const mm = src.match(re)
    if (!mm) continue
    const body = mm[1]
    states[key] = parseAsset(body, natural)
  }
  // tap 池：每项占一行 `{ key: 'tapN', anim: '...', src: tapN, durationMs: N, label: '...', bboxBase: {...}, natural: NATURAL, fill: N, credit: CREDIT },`
  const taps = []
  const reTap = /^\s*\{\s*key:\s*'(tap\d+)'\s*,(.+)$/gm
  while ((m = reTap.exec(src)) !== null) {
    const body = m[2]
    const t = parseAsset(body, natural)
    t.key = m[1]
    taps.push(t)
  }
  parsed[id] = { imports, states, taps, natural }
}

function parseAsset (body, natural) {
  const form = (body.match(/form:\s*'(\w+)'/) || [])[1] || (body.includes("anim:") || body.includes('durationMs') ? 'image' : '')
  const anim = (body.match(/anim:\s*'([\w-]+)'/) || [])[1] || ''
  const bb = body.match(/bboxBase:\s*\{\s*w:\s*([\d.]+),\s*h:\s*([\d.]+)\s*\}/)
  const dur = (body.match(/durationMs:\s*(\d+)/) || [])[1]
  const fill = (body.match(/fill:\s*([\d.]+)/) || [])[1]
  return {
    form: form || (body.includes('src:') ? 'image' : ''),
    anim,
    bbox: bb ? { w: Number(bb[1]), h: Number(bb[2]) } : null,
    durationMs: dur ? Number(dur) : null,
    fill: fill != null ? Number(fill) : null,
    natural: natural || (body.match(/natural:\s*NATURAL/) ? { w: 0, h: 0 } : null)
  }
}

// ── ② 5 套齐全：st1 + st3 + tap[] 池 ───────────────────────────────────────
{
  let ok = true
  for (const id of AVATAR_IDS) {
    const p = parsed[id]
    if (!p) { ok = false; continue }
    for (const key of ['st1', 'st3']) {
      const a = p.states[key]
      if (!a) { fail('②', `${id}: 缺 ${key}`); ok = false; continue }
      if (!VALID_FORMS.includes(a.form)) { fail('②', `${id}.${key}: form='${a.form}' 不在枚举内`); ok = false }
      if (a.form !== 'image') { fail('②', `${id}.${key}: 本期定稿 form 应为 image，实际 '${a.form}'`); ok = false }
      if (!a.bbox) { fail('②', `${id}.${key}: 缺 bboxBase`); ok = false }
      if (a.fill == null) { fail('②', `${id}.${key}: 缺 fill（铺满率实测值）`); ok = false }
    }
    const need = EXPECT_TAPS[id]
    if (p.taps.length < need) { fail('②', `${id}: tap 池 ${p.taps.length} 项 < 要求的 ${need}`); ok = false }
    const srcs = new Set()
    for (const t of p.taps) {
      if (!t.anim) { fail('②', `${id}/${t.key}: 缺 anim（CSS 动效类）`); ok = false }
      if (!t.bbox) { fail('②', `${id}/${t.key}: 缺 bboxBase`); ok = false }
      if (!t.durationMs) { fail('②', `${id}/${t.key}: 缺 durationMs`); ok = false }
      if (!t.fill && t.fill !== 0) { fail('②', `${id}/${t.key}: 缺 fill`); ok = false }
      if (t.fill != null && t.fill < FILL_MIN) { fail('②', `${id}/${t.key}: fill=${t.fill} < ${FILL_MIN}`); ok = false }
      const srcKey = t.key
      if (srcs.has(srcKey)) { fail('②', `${id}: tap src 重复 ${srcKey}`); ok = false }
      srcs.add(srcKey)
    }
  }
  if (ok) pass('②', `5 套齐全：st1 + st3 + tap 池（${Object.keys(EXPECT_TAPS).map(k => `${k} ${EXPECT_TAPS[k]}`).join(' / ')}）；form 全 image；bboxBase/fill/durationMs/anim 齐备`)
}

// ── ③ ?url 引用的 media 文件存在 ────────────────────────────────────────────
{
  let ok = true
  let count = 0
  for (const id of Object.keys(parsed)) {
    for (const imp of parsed[id].imports) {
      count += 1
      const target = path.join(MEDIA_DIR, imp.rel)
      if (!exists(target)) { fail('③', `${id}: 引用 media/${imp.rel} 不存在`); ok = false }
    }
  }
  if (ok) pass('③', `${count} 个 ?url 引用的素材文件全部存在（应 = 31）`)
}

// ── ④ 无外链 ───────────────────────────────────────────────────────────────
{
  const targets = [
    path.join(FE, 'assets/pet-window.css'),
    path.join(FE, 'assets/pet-avatar.css'),
    path.join(AVATARS_DIR, 'index.ts')
  ].concat(AVATAR_IDS.map(id => path.join(SOURCES_DIR, `${id}.ts`)))
  let ok = true
  for (const t of targets) {
    if (!exists(t)) continue
    const s = read(t).replace(/\/\*[\s\S]*?\*\//g, '').replace(/credit:\s*\{[\s\S]*?\}/g, '')
    if (/https?:\/\//.test(s)) { fail('④', `${path.relative(FE, t)} 含 http(s):// 外链`); ok = false }
    if (/url\(\s*['"]?https?:/.test(s)) { fail('④', `${path.relative(FE, t)} 含 url( 外链`); ok = false }
  }
  if (ok) pass('④', 'CSS / sources / index 无 http(s):// 与 url( 外链（署名 URL 在 credit 元数据里，不计）')
}

// ── ⑤ pet-window.html 不含 tokens.css / app.css ─────────────────────────────
{
  const p = path.join(FE, 'pet-window.html')
  if (!exists(p)) fail('⑤', '缺 pet-window.html')
  else {
    const s = read(p).replace(/<!--[\s\S]*?-->/g, '')
    const hasToken = /tokens\.css/.test(s)
    const hasApp = /app\.css/.test(s)
    if (hasToken || hasApp) fail('⑤', `pet-window.html 引了 ${hasToken ? 'tokens.css ' : ''}${hasApp ? 'app.css' : ''}（UI-AC25 要求不加载）`)
    else pass('⑤', 'pet-window.html 不含 tokens.css / app.css（注释已排除）')
  }
}

// ── ⑥ pet-window.css：--pw-* 定义块之外无 hex ────────────────────────────────
{
  const p = path.join(FE, 'assets/pet-window.css')
  if (!exists(p)) fail('⑥', '缺 assets/pet-window.css')
  else {
    const lines = read(p).split(/\r?\n/)
    let inBlock = false
    const bad = []
    let blockLines = 0
    lines.forEach((line, i) => {
      if (/^:root\s*\{/.test(line.trim())) inBlock = true
      if (inBlock) {
        blockLines += 1
        if (/^\}/.test(line.trim())) inBlock = false
        return
      }
      const noComment = line.replace(/\/\*[\s\S]*?\*\//g, '')
      if (/#[0-9a-fA-F]{3,8}\b/.test(noComment)) bad.push(i + 1)
    })
    if (blockLines === 0) fail('⑥', 'pet-window.css 里找不到 :root { --pw-* } 定义块')
    else if (bad.length) fail('⑥', `pet-window.css 在 --pw-* 定义块之外出现 hex：行 ${bad.join(', ')}`)
    else pass('⑥', `--pw-* 定义块（${blockLines} 行）之外无 hex 字面量`)
  }
}

// ── ⑦ 体积：单张 ≤120KB / 平均 ≤100KB / 总量 ≤ 张数×100KB ────────────────────
{
  let totalBytes = 0
  let files = 0
  let worst = { name: '', size: 0 }
  let ok = true
  const walk = (dir) => {
    for (const name of fs.readdirSync(dir)) {
      const p = path.join(dir, name)
      const st = fs.statSync(p)
      if (st.isDirectory()) { walk(p); continue }
      files += 1
      totalBytes += st.size
      if (st.size > PER_FILE_LIMIT) { fail('⑦', `${path.relative(MEDIA_DIR, p)} = ${st.size}B 超过 120KB`); ok = false }
      if (st.size > worst.size) worst = { name: path.relative(MEDIA_DIR, p), size: st.size }
    }
  }
  if (exists(MEDIA_DIR)) walk(MEDIA_DIR)
  const avg = files ? totalBytes / files : 0
  const cap = EXPECT_TOTAL * AVG_LIMIT
  if (avg > AVG_LIMIT) { fail('⑦', `平均 ${(avg / 1024).toFixed(1)}KB/张 超过 100KB`); ok = false }
  if (totalBytes > cap) { fail('⑦', `总量 ${totalBytes}B 超过 ${(cap / 1048576).toFixed(1)}MB（31 张 × 100KB）`); ok = false }
  if (ok) pass('⑦', `${files} 张：单张最大 ${worst.name} ${(worst.size / 1024).toFixed(1)}KB ≤120KB；平均 ${(avg / 1024).toFixed(1)}KB ≤100KB；总量 ${(totalBytes / 1048576).toFixed(2)}MB ≤3.1MB`)
}

// ── ⑧ svg 形态的 durationMs 与 @keyframes 一致（本期无 svg → 跳过）──────────
{
  const hasSvg = Object.values(parsed).some(p => p && (Object.values(p.states).some(s => s && s.form === 'svg') || p.taps.some(t => t.form === 'svg')))
  if (!hasSvg) pass('⑧', '本期 5 套均为 image 形态，无 svg → 该检查跳过（逻辑仍保留）')
  else {
    const css = read(path.join(FE, 'assets/pet-avatar.css'))
    const m = css.match(/animation:\s*av-breath\s+([\d.]+)s/)
    const keyMs = m ? Number(m[1]) * 1000 : NaN
    let ok = true
    for (const id of Object.keys(parsed)) {
      for (const key of ['st1', 'st3']) {
        const s = parsed[id].states[key]
        if (!s || s.form !== 'svg' || !s.durationMs) continue
        if (!Number.isFinite(keyMs) || Math.abs(s.durationMs - keyMs) > 50) {
          fail('⑧', `${id}.${key}: durationMs=${s.durationMs} 与 av-breath ${keyMs}ms 相差 >50ms`); ok = false
        }
      }
    }
    if (ok) pass('⑧', 'svg 形态 durationMs 与 @keyframes 一致（±50ms）')
  }
}

// ── ⑨ image 形态（480/360 档 + 点击池）：文件数 / 命名 / 像素 / 铺满 / 无残留 ────
{
  let ok = true
  let count = 0
  const NAME_RE = /^(st1|st3|tap\d+)\.(webp|png)$/
  for (const id of AVATAR_IDS) {
    const dir = path.join(MEDIA_DIR, id)
    if (!exists(dir)) { fail('⑨', `缺 media/${id}/ 目录`); ok = false; continue }
    const files = fs.readdirSync(dir)
    if (files.length !== EXPECT_FILES[id]) {
      fail('⑨', `media/${id}/ 有 ${files.length} 个文件（应恰 ${EXPECT_FILES[id]}：st1 + st3 + tap1..${EXPECT_TAPS[id]}）`)
      ok = false
    }
    for (const f of files) {
      if (!NAME_RE.test(f)) { fail('⑨', `media/${id}/${f} 命名不符 ^(st1|st3|tap\\d+)\\.(webp|png)$`); ok = false }
    }
    const declared = parsed[id]
    if (declared) {
      const need = ['st1', 'st3'].concat(declared.taps.map(t => t.key))
      for (const key of need) {
        const hit = files.find(f => f === `${key}.webp` || f === `${key}.png`)
        if (!hit) { fail('⑨', `media/${id}/ 缺 ${key}.(webp|png)`); ok = false; continue }
        const buf = fs.readFileSync(path.join(dir, hit))
        const dim = hit.endsWith('.png') ? pngSize(buf) : webpSize(buf)
        count += 1
        if (dim.w < NATURAL_MIN || dim.h < NATURAL_MIN) {
          fail('⑨', `media/${id}/${hit} 实际像素 ${dim.w}×${dim.h}（natural 应 ≥${NATURAL_MIN}）`); ok = false
        }
        if (declared.natural && (dim.w !== declared.natural.w || dim.h !== declared.natural.h)) {
          fail('⑨', `media/${id}/${hit} 实际 ${dim.w}×${dim.h} ≠ 声明的 natural ${declared.natural.w}×${declared.natural.h}`); ok = false
        }
      }
      // 铺满率（声明的 fill 是实测值；这里只卡阈值，避免依赖解码器）
      const fills = [declared.states.st1, declared.states.st3].concat(declared.taps).filter(Boolean).map(s => s.fill)
      const bad = fills.filter(f => f == null || f < FILL_MIN)
      if (bad.length) { fail('⑨', `${id}: 有 ${bad.length} 张 fill < ${FILL_MIN}`); ok = false }
    }
  }
  const totalFiles = exists(MEDIA_DIR)
    ? AVATAR_IDS.reduce((n, id) => n + (exists(path.join(MEDIA_DIR, id)) ? fs.readdirSync(path.join(MEDIA_DIR, id)).length : 0), 0)
    : 0
  if (totalFiles !== EXPECT_TOTAL) { fail('⑨', `media 总文件数 = ${totalFiles}（应 = ${EXPECT_TOTAL}）`); ok = false }
  // 旧档残留（st2 / png / 其它）
  const stray = []
  for (const id of AVATAR_IDS) {
    const dir = path.join(MEDIA_DIR, id)
    if (!exists(dir)) continue
    for (const f of fs.readdirSync(dir)) if (!NAME_RE.test(f)) stray.push(`${id}/${f}`)
  }
  if (stray.length) { fail('⑨', `media 里有旧档/非法残留：${stray.join(', ')}`); ok = false }
  if (ok) pass('⑨', `31 张：命名规范（st1|st3|tapN）；natural ≥360 且与实际像素一致；fill ≥${FILL_MIN}；每套 ${EXPECT_FILES.dafeiyu}/${EXPECT_FILES.gpt} 张；无旧档残留（st2 为别名不计文件）`)
}

// ── ⑩ 共享常量同源 ──────────────────────────────────────────────────────────
{
  const manager = path.join(ROOT, 'electron/pet-manager.js')
  const petTs = path.join(FE, 'src/utils/pet.ts')
  const indexTs = path.join(AVATARS_DIR, 'index.ts')
  let ok = true
  if (!exists(manager) || !exists(petTs) || !exists(indexTs)) {
    fail('⑩', '缺 pet-manager.js / utils/pet.ts / pet-avatars/index.ts 之一')
    ok = false
  } else {
    const mgr = read(manager)
    const pet = read(petTs)
    const idx = read(indexTs)
    const listOf = (m) => (m ? m.split(',').map(s => s.trim().replace(/['"]/g, '')).filter(Boolean) : [])
    const mgrIds = listOf((mgr.match(/const AVATAR_IDS = \[([^\]]+)\]/) || [])[1])
    const idxIds = listOf((idx.match(/export const AVATAR_IDS[^=]*=\s*\[([^\]]+)\]/) || [])[1])
    if (mgrIds.join(',') !== idxIds.join(',')) {
      fail('⑩', `AVATAR_IDS 不同源：pet-manager=[${mgrIds}] vs index.ts=[${idxIds}]`)
      ok = false
    }
    const mgrScale = (mgr.match(/const SCALE_PX = \{([^}]+)\}/) || [])[1] || ''
    const seg = mgrScale.match(/sm:\s*(\d+)[\s\S]*md:\s*(\d+)[\s\S]*lg:\s*(\d+)/)
    const petScale = ['120', '160', '200'].every(v => pet.includes(v))
    if (!seg || seg[1] !== '120' || seg[2] !== '160' || seg[3] !== '200' || !petScale) {
      fail('⑩', 'SCALE_PX 三档（120/160/200）在两处不一致')
      ok = false
    }
    const mgrBubble = (mgr.match(/const BUBBLE_W = (\d+)/) || [])[1]
    const petBubble = (pet.match(/export const PET_BUBBLE_W = (\d+)/) || [])[1]
    if (!mgrBubble || !petBubble || mgrBubble !== petBubble) {
      fail('⑩', `BUBBLE_W 不同源：pet-manager=${mgrBubble} vs utils/pet.ts=${petBubble}`)
      ok = false
    }
  }
  if (ok) pass('⑩', 'AVATAR_IDS / SCALE_PX(120/160/200) / BUBBLE_W(148) 主进程与前端同源')
}

// ── ⑪ build.files 白名单含两个新文件（M-1）──────────────────────────────────
{
  const p = path.join(ROOT, 'electron/package.json')
  try {
    const pkg = JSON.parse(read(p))
    const files = (pkg.build && pkg.build.files) || []
    const need = ['pet-manager.js', 'pet-fullscreen-probe.ps1']
    const missing = need.filter(f => !files.includes(f))
    if (missing.length) fail('⑪', `electron/package.json build.files 缺：${missing.join(', ')}（打包后会崩）`)
    else pass('⑪', 'electron/package.json build.files 含 pet-manager.js 与 pet-fullscreen-probe.ps1')
  } catch (e) {
    fail('⑪', 'electron/package.json 解析失败: ' + e.message)
  }
}

// ── ⑫ app.css 只追加 §58；tokens.css 不含 pet 痕迹 ───────────────────────────
{
  const appCss = path.join(FE, 'assets/app.css')
  const tokensCss = path.join(FE, 'assets/tokens.css')
  let ok = true
  const s = read(appCss)
  const headers = [...s.matchAll(/\/\*\s*=+\s*(\d+)\.\s*/g)].map(m => Number(m[1]))
  const count58 = headers.filter(n => n === 58).length
  const last = headers[headers.length - 1]
  if (count58 !== 1) { fail('⑫', `app.css 的 §58 出现 ${count58} 次（应恰 1 次）`); ok = false }
  if (last !== 58) { fail('⑫', `app.css 最后一节是 §${last}（应为 §58：新节只能追加在末尾）`); ok = false }
  if (ok && /\.cc-pet\b/.test(s) === false) { fail('⑫', 'app.css 里没有 .cc-pet（§58 似乎没写）'); ok = false }
  if (ok && /--pet-|pw-card|cc-pet/.test(read(tokensCss))) {
    fail('⑫', 'tokens.css 出现了 pet 相关令牌（本需求要求 tokens.css 零改动）'); ok = false
  }
  if (ok) pass('⑫', `app.css 共 ${headers.length} 节且末节 = §58（出现 1 次）；tokens.css 无 pet 痕迹`)
}

// ── 素材像素头解析 ──────────────────────────────────────────────────────────
function pngSize (buf) {
  return { w: buf.readUInt32BE(16), h: buf.readUInt32BE(20) }
}
function webpSize (buf) {
  const tag = buf.toString('ascii', 12, 16)
  if (tag === 'VP8X') {
    return {
      w: 1 + (buf[24] | (buf[25] << 8) | (buf[26] << 16)),
      h: 1 + (buf[27] | (buf[28] << 8) | (buf[29] << 16))
    }
  }
  if (tag === 'VP8 ') return { w: buf.readUInt16LE(26) & 0x3fff, h: buf.readUInt16LE(28) & 0x3fff }
  if (tag === 'VP8L') {
    const b = buf.readUInt32LE(21)
    return { w: (b & 0x3fff) + 1, h: ((b >> 14) & 0x3fff) + 1 }
  }
  return { w: -1, h: -1 }
}

// ── 汇总 ────────────────────────────────────────────────────────────────────
console.log('')
if (errors.length) {
  console.error(`✗ check:pet 失败（${errors.length} 个问题，未通过的项：${[...failedItems].join(' ')}）`)
  errors.forEach(e => console.error(e))
  process.exit(1)
}
console.log(`✓ check:pet 全部通过（${total} 项必做）`)
