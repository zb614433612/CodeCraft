#!/usr/bin/env node
/**
 * check:pet —— 桌宠素材 / 守卫静态检查（**S-9 真动画 · video 形态**，共 14 项）
 * ----------------------------------------------------------------------------
 * 必做 14 项（①~⑨ 04 派定；⑩~⑫ v1 05 新增；⑬⑭ 第二版新增；**⑨ 在 S-9 又重写一次**）：
 *   ①  electron/pet-fullscreen-probe.ps1 纯 ASCII + 无 BOM
 *   ②  5 套齐全：form=video，states = idle / walk / drag + tap01..tap10（13 段/套）；bboxBase/durationMs 齐备
 *   ③  sources 的 ?url 引用的 media 文件全部存在（65 个）
 *   ④  CSS / sources / index 无 http(s):// 与 url( 外链（credit 元数据里的署名 URL 不计）
 *   ⑤  pet-window.html 不引 tokens.css / app.css
 *   ⑥  pet-window.css 的 `:root{...}`（--pw-* 定义块）之外不得出现 hex 字面量
 *   ⑦  素材体积粗核算（**硬顶**）：单文件 ≤300KB、总量 ≤19.5MB（细分三态判定见 ⑨-c′）
 *   ⑧  svg 形态：本期 5 套全 video → 跳过（逻辑保留）
 *   ⑨  **S-9 重写**：⑨-a′ 段清单 / ⑨-b′ 可解析 / ⑨-c′ 体积三态 / ⑨-d′ credit 按套 /
 *      ⑨-e′ 无 poster·无旧档 / ⑨-f 命中区
 *   ⑩  共享常量同源：AVATAR_IDS / SCALE_PX(120/160/200) / BUBBLE_W(148) 主进程 ↔ 前端
 *   ⑪  electron/package.json 的 build.files 含 5 个主进程文件
 *   ⑫  app.css 末节 = §59（只出现一次）；tokens.css 不含 pet 痕迹
 *   ⑬  （S-9 口径改）pet-avatar.css **不得再含** S-9 作废的 5 组关键帧/类；E-24/25 的 av-turn / av-settle 在；
 *       prefers-reduced-motion 段在；E-26 是 0ms 硬停（无 CSS 类，天然满足 —— 别去找 av-stop）
 *   ⑭  安全不变式：前端无 deepseek/answer + approve_all；electron 里答复只在 pet-api.js 且 answer 无 action 形参；
 *       src/main/java 内 listPending( 唯一调用点 + 该类含 getOwnedConversation
 */
const fs = require('fs')
const path = require('path')
const crypto = require('crypto')

const FE = path.resolve(__dirname, '..')
const ROOT = path.resolve(FE, '..')
const AVATARS_DIR = path.join(FE, 'src/utils/pet-avatars')
const SOURCES_DIR = path.join(AVATARS_DIR, 'sources')
const MEDIA_DIR = path.join(AVATARS_DIR, 'media')
const MANIFEST = path.join(ROOT, '.codecraft/team/REQ-20261219-001/02-设计图/素材/manifest.json')

const AVATAR_IDS = ['dafeiyu', 'gpt', 'claude', 'doubao', 'gemini']
/** 每套 13 段 = idle 1 + walk 1 + drag 1 + tap01..tap10（S-9：5 套 → 65 段） */
const EXPECT_FILES = { dafeiyu: 13, gpt: 13, claude: 13, doubao: 13, gemini: 13 }
const EXPECT_TAPS = { dafeiyu: 10, gpt: 10, claude: 10, doubao: 10, gemini: 10 }
const EXPECT_TOTAL = 65
/** 画布按套（**不升档**） */
const CANVAS = { gpt: 480, claude: 480, doubao: 480, gemini: 480, dafeiyu: 360 }
/** 体积：默认档 + PM 2026-12-19 预放行的 R12 档（05 §17.6 ⑨-c′ 三态判定） */
const SEG_LIMIT = 200 * 1024
const SEG_HARD = 300 * 1024
const SET_LIMIT = Math.round(2.6 * 1048576)
const SET_HARD = Math.round(3.9 * 1048576)
const ALL_LIMIT = 13 * 1048576
const ALL_HARD = Math.round(19.5 * 1048576)
const VALID_FORMS = ['video', 'frames', 'image']
const NAME_RE = /^(idle|walk|drag|tap\d{2})\.webm$/
/** 时长区间（13 §3.2 / 05 §17.2）—— walk 不设区间（只要求 ≥4 帧 + ≥8fps） */
const DUR_RANGE = { idle: [1500, 3000], drag: [800, 1200], tap: [800, 1500] }

const errors = []
const failedItems = new Set()
let passed = 0
const total = 14

function fail (item, message) { failedItems.add(item); errors.push(`  [${item}] ${message}`) }
function pass (item, message) { passed += 1; console.log(`  ✓ [${item}] ${message}`) }
function read (p) { return fs.readFileSync(p, 'utf8') }
function exists (p) { return fs.existsSync(p) }
function stripComments (s) { return s.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|[^:])\/\/.*$/gm, '$1') }

console.log('桌宠静态守卫（npm run check:pet）\n')

// ── ① pet-fullscreen-probe.ps1 纯 ASCII 无 BOM ───────────────────────────────
{
  const p = path.join(ROOT, 'electron/pet-fullscreen-probe.ps1')
  if (!exists(p)) {
    fail('①', '缺 electron/pet-fullscreen-probe.ps1')
  } else {
    const buf = fs.readFileSync(p)
    const hasBom = buf.length >= 3 && buf[0] === 0xEF && buf[1] === 0xBB && buf[2] === 0xBF
    let badIdx = -1
    let badByte = 0
    for (let i = 0; i < buf.length; i++) { if (buf[i] > 127) { badIdx = i; badByte = buf[i]; break } }
    if (hasBom) fail('①', 'pet-fullscreen-probe.ps1 带 BOM（PS 5.1 会读成乱码/吞换行）')
    else if (badIdx >= 0) fail('①', `pet-fullscreen-probe.ps1 含非 ASCII 字节 0x${badByte.toString(16)} @ ${badIdx}`)
    else pass('①', 'pet-fullscreen-probe.ps1 纯 ASCII 且无 BOM')
  }
}

// ── 解析 sources/*.ts ───────────────────────────────────────────────────────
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
  const bboxM = src.match(/const BBOX = \{\s*w:\s*([\d.]+),\s*h:\s*([\d.]+)\s*\}/)
  const bbox = bboxM ? { w: Number(bboxM[1]), h: Number(bboxM[2]) } : null
  const creditM = src.match(/const CREDIT = '([\w.-]+)' as const/)
  const credit = creditM ? creditM[1] : null

  const states = {}
  for (const key of ['idle', 'walk', 'drag']) {
    const mm = src.match(new RegExp(`^\\s*${key}:\\s*\\{(.+)$`, 'm'))
    if (!mm) continue
    const body = mm[1]
    states[key] = {
      form: (body.match(/form:\s*'(\w+)'/) || [])[1] || '',
      durationMs: Number((body.match(/durationMs:\s*(\d+)/) || [])[1] || 0),
      loop: /loop:\s*true/.test(body)
    }
  }
  const taps = []
  const reTap = /^\s*\{\s*key:\s*'(tap\d{2})'\s*,\s*src:\s*(\w+)\s*,\s*durationMs:\s*(\d+)/gm
  while ((m = reTap.exec(src)) !== null) taps.push({ key: m[1], src: m[2], durationMs: Number(m[3]) })

  // parts（5 部位）：hit / actions / lines
  const parts = {}
  const partsIdx = src.indexOf('parts:')
  const tail = partsIdx >= 0 ? src.slice(partsIdx) : ''
  for (const part of ['head', 'face', 'body', 'hand', 'foot']) {
    const i = tail.indexOf(`${part}:`)
    if (i < 0) { fail('②', `${id}: parts 缺 ${part}`); continue }
    const seg = tail.slice(i, i + 520)
    const hitOk = /hit:\s*[{[]/.test(seg)
    const handOk = part !== 'hand' || /hit:\s*\[/.test(seg)
    const acts = (seg.match(/actions:\s*\[([^\]]*)\]/) || [])[1] || ''
    const lines = (seg.match(/lines:\s*\[([^\]]*)\]/) || [])[1] || ''
    parts[part] = {
      hitOk,
      handOk,
      actions: acts.split(',').map(s => s.trim().replace(/^'|'$/g, '')).filter(Boolean),
      lines: lines.split(',').map(s => s.trim()).filter(Boolean),
      tail: seg
    }
  }

  parsed[id] = { imports, natural, bbox, credit, states, taps, parts }
}

// ── ② 5 套齐全：form=video + idle/walk/drag + tap01..tap10（13 段）────────────
{
  let ok = true
  for (const id of AVATAR_IDS) {
    const p = parsed[id]
    if (!p) { ok = false; continue }
    for (const key of ['idle', 'walk', 'drag']) {
      const a = p.states[key]
      if (!a) { fail('②', `${id}: 缺状态段 ${key}`); ok = false; continue }
      if (!VALID_FORMS.includes(a.form)) { fail('②', `${id}.${key}: form='${a.form}' 不在枚举内`); ok = false }
      if (a.form !== 'video') { fail('②', `${id}.${key}: S-9 定稿 form 应为 video，实际 '${a.form}'`); ok = false }
      if (!a.durationMs) { fail('②', `${id}.${key}: 缺 durationMs`); ok = false }
      if (!a.loop) { fail('②', `${id}.${key}: loop 应为 true`); ok = false }
    }
    if (!p.bbox) { fail('②', `${id}: 缺 bboxBase（命中分母 = idle 首帧实测）`); ok = false }
    const need = EXPECT_TAPS[id]
    if (p.taps.length < need) { fail('②', `${id}: tap 池 ${p.taps.length} 段 < 要求的 ${need}`); ok = false }
    const keys = new Set()
    for (const t of p.taps) {
      if (keys.has(t.key)) { fail('②', `${id}: tap key 重复 ${t.key}`); ok = false }
      keys.add(t.key)
      if (!t.durationMs) { fail('②', `${id}/${t.key}: 缺 durationMs`); ok = false }
    }
  }
  if (ok) pass('②', `5 套齐全：form 全 video；idle + walk + drag + tap01..tap10（每套 ${EXPECT_FILES.gpt} 段 / ${EXPECT_TAPS.gpt} tap）；bboxBase/durationMs/loop 齐备`)
}

// ── ③ ?url 引用的 media 文件存在（应 65）─────────────────────────────────────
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
  if (count !== EXPECT_TOTAL) { fail('③', `?url 引用数 = ${count}（应 = ${EXPECT_TOTAL}）`); ok = false }
  if (ok) pass('③', `${count} 个 ?url 引用的素材文件全部存在（应 = ${EXPECT_TOTAL}）`)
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

// ── ⑥ pet-window.css：--pw-* 定义块之外无 hex ─────────────────────────────────
{
  const p = path.join(FE, 'assets/pet-window.css')
  if (!exists(p)) fail('⑥', '缺 pet-window.css')
  else {
    const src = stripComments(read(p))
    const rootM = src.match(/:root\s*\{[\s\S]*?\}/)
    const outside = rootM ? src.replace(rootM[0], '') : src
    const hex = outside.match(/#[0-9a-fA-F]{3,8}\b/g) || []
    if (hex.length) fail('⑥', `--pw-* 定义块之外出现 hex：${[...new Set(hex)].join(' ')}`)
    else pass('⑥', `--pw-* 定义块之外无 hex 字面量（块内 ${(rootM ? (rootM[0].match(/#[0-9a-fA-F]{3,8}\b/g) || []) : []).length} 处允许）`)
  }
}

// ── ⑦ 素材体积粗核算（硬顶；细分三态见 ⑨-c′）─────────────────────────────────
{
  let ok = true
  let files = 0
  let totalBytes = 0
  let worst = { name: '', size: 0 }
  if (exists(MEDIA_DIR)) {
    for (const id of AVATAR_IDS) {
      const dir = path.join(MEDIA_DIR, id)
      if (!exists(dir)) continue
      for (const name of fs.readdirSync(dir)) {
        const st = fs.statSync(path.join(dir, name))
        if (!st.isFile()) continue
        files += 1
        totalBytes += st.size
        if (st.size > SEG_HARD) { fail('⑦', `${id}/${name} = ${st.size}B 超过硬顶 300KB（回 PM）`); ok = false }
        if (st.size > worst.size) worst = { name: `${id}/${name}`, size: st.size }
      }
    }
  }
  if (files !== EXPECT_TOTAL) { fail('⑦', `media 文件数 = ${files}（应 = ${EXPECT_TOTAL}）`); ok = false }
  if (totalBytes > ALL_HARD) { fail('⑦', `总量 ${totalBytes}B 超过硬顶 ${(ALL_HARD / 1048576).toFixed(1)}MB`); ok = false }
  if (ok) pass('⑦', `${files} 段：单段最大 ${worst.name} ${(worst.size / 1024).toFixed(1)}KiB ≤300KB（硬顶）；总量 ${(totalBytes / 1048576).toFixed(2)}MiB ≤19.5MB（三态判定见 ⑨-c′）`)
}

// ── ⑧ svg 形态的 durationMs 与 @keyframes 一致（本期 5 套全 video → 跳过）────
{
  const hasSvg = Object.values(parsed).some(p => p && Object.values(p.states).some(s => s && s.form === 'svg'))
  if (!hasSvg) pass('⑧', '本期 5 套均为 video 形态，无 svg → 该检查跳过（逻辑仍保留）')
  else pass('⑧', 'svg 形态存在：S-9 起不再使用 svg → 仅提示（不阻断）')
}

// ── ⑨（S-9 重写）⑨-a′ ~ ⑨-f ────────────────────────────────────────────────
const manifest = (() => {
  try { return JSON.parse(read(MANIFEST)) } catch { return null }
})()
const segOf = {}
if (manifest && Array.isArray(manifest.segments)) {
  for (const s of manifest.segments) {
    if (!segOf[s.avatarId]) segOf[s.avatarId] = {}
    segOf[s.avatarId][s.state] = s
  }
}

// ⑨-a′ 段清单（13 段/套 · 命名 · 时长区间）
{
  let ok = true
  for (const id of AVATAR_IDS) {
    const dir = path.join(MEDIA_DIR, id)
    if (!exists(dir)) { fail('⑨', `缺 media/${id}/ 目录`); ok = false; continue }
    const files = fs.readdirSync(dir)
    if (files.length !== EXPECT_FILES[id]) {
      fail('⑨', `media/${id}/ 有 ${files.length} 个文件（应恰 ${EXPECT_FILES[id]} = idle+walk+drag+tap01..tap10）`); ok = false
    }
    for (const f of files) {
      if (!NAME_RE.test(f)) { fail('⑨', `media/${id}/${f} 命名不符 ^(idle|walk|drag|tap\\d{2})\\.webm$`); ok = false }
    }
    const p = parsed[id]
    if (p) {
      const need = ['idle', 'walk', 'drag'].concat(p.taps.map(t => t.key))
      for (const k of need) {
        if (!files.includes(`${k}.webm`)) { fail('⑨', `media/${id}/ 缺 ${k}.webm`); ok = false }
      }
      for (const k of ['idle', 'drag']) {
        const ms = p.states[k] ? p.states[k].durationMs : 0
        const [lo, hi] = DUR_RANGE[k]
        if (ms < lo || ms > hi) { fail('⑨', `${id}.${k}: durationMs=${ms} 不在 [${lo},${hi}]`); ok = false }
      }
      for (const t of p.taps) {
        const [lo, hi] = DUR_RANGE.tap
        if (t.durationMs < lo || t.durationMs > hi) { fail('⑨', `${id}.${t.key}: durationMs=${t.durationMs} 不在 [${lo},${hi}]`); ok = false }
      }
    }
  }
  if (ok) pass('⑨-a′', `${EXPECT_TOTAL} 段齐全（5 套 × 13）：idle+walk+drag+tap01..tap10；命名 ^(idle|walk|drag|tap\\d{2})\\.webm$；时长 idle 1.5~3.0s / drag 0.8~1.2s / tap 0.8~1.5s`)
}

// ⑨-b′ 可解析（EBML 魔数 + VP9 轨 + 画布/帧率/帧数 + sha256_16 与 manifest 对账）
{
  let ok = true
  let checked = 0
  for (const id of AVATAR_IDS) {
    const dir = path.join(MEDIA_DIR, id)
    if (!exists(dir)) { ok = false; continue }
    const p = parsed[id]
    if (p && p.natural && p.natural.w !== CANVAS[id]) {
      fail('⑨', `${id}: NATURAL ${p.natural.w}×${p.natural.h} ≠ 画布 ${CANVAS[id]}（不得升档）`); ok = false
    }
    for (const f of fs.readdirSync(dir)) {
      if (!NAME_RE.test(f)) continue
      const buf = fs.readFileSync(path.join(dir, f))
      if (!(buf[0] === 0x1a && buf[1] === 0x45 && buf[2] === 0xdf && buf[3] === 0xa3)) {
        fail('⑨', `${id}/${f} 不是合法 webm（EBML 魔数缺失）`); ok = false; continue
      }
      if (!buf.includes(Buffer.from('V_VP9'))) { fail('⑨', `${id}/${f} 未见 VP9 视频轨（V_VP9）`); ok = false }
      const state = f.replace(/\.webm$/, '')
      const seg = segOf[id] && segOf[id][state]
      if (seg) {
        checked += 1
        if (seg.bytes !== buf.length) { fail('⑨', `${id}/${f}: 实际 ${buf.length}B ≠ manifest ${seg.bytes}B`); ok = false }
        if (seg.canvas[0] !== CANVAS[id]) { fail('⑨', `${id}/${f}: manifest 画布 ${seg.canvas[0]} ≠ ${CANVAS[id]}`); ok = false }
        if (!(seg.fps >= 8)) { fail('⑨', `${id}/${f}: fps=${seg.fps} < 8（walk/drag ≥8fps，idle/tap 8~24fps）`); ok = false }
        if (!(seg.frames >= 4)) { fail('⑨', `${id}/${f}: frames=${seg.frames} < 4`); ok = false }
        const h = crypto.createHash('sha256').update(buf).digest('hex').slice(0, 16)
        if (seg.sha256_16 && seg.sha256_16 !== h) { fail('⑨', `${id}/${f}: sha256_16 ${h} ≠ manifest ${seg.sha256_16}`); ok = false }
      } else {
        fail('⑨', `${id}/${f}: manifest.segments[] 里找不到对应条目`); ok = false
      }
    }
  }
  if (ok) pass('⑨-b′', `65 段 webm 可解析：EBML 魔数 + VP9 轨；画布按套（4×480 + 1×360，不升档）；fps ≥8、frames ≥4；bytes/sha256_16 与 manifest 逐段对账（${checked} 段）`)
}

// ⑨-c′ 体积三态判定（默认档 FAIL / R12 档 WARN / 超 300KB 回 PM）
{
  let ok = true
  let totalBytes = 0
  let maxSeg = 0
  const warns = []
  const tier = !!(manifest && manifest.sizeTier === 'R12')
  for (const id of AVATAR_IDS) {
    const dir = path.join(MEDIA_DIR, id)
    if (!exists(dir)) { ok = false; continue }
    let setBytes = 0
    for (const f of fs.readdirSync(dir)) {
      const size = fs.statSync(path.join(dir, f)).size
      setBytes += size
      totalBytes += size
      maxSeg = Math.max(maxSeg, size)
      if (size > SEG_HARD) { fail('⑨', `${id}/${f} = ${size}B > 300KB 硬顶（**回 PM**）`); ok = false }
      else if (size > SEG_LIMIT) {
        if (!tier) { fail('⑨', `${id}/${f} = ${size}B > 200KB 且 manifest 未标 sizeTier:'R12'`); ok = false } else { warns.push(`${id}/${f}`) }
      }
    }
    if (setBytes > SET_HARD) { fail('⑨', `${id}: 单套 ${setBytes}B > 3.9MB 硬顶`); ok = false }
    else if (setBytes > SET_LIMIT) {
      if (!tier) { fail('⑨', `${id}: 单套 ${setBytes}B > 2.6MB 且无 R12 标记`); ok = false } else { warns.push(`${id} 单套`) }
    }
  }
  if (totalBytes > ALL_HARD) { fail('⑨', `总量 ${totalBytes}B > 19.5MB 硬顶`); ok = false }
  else if (totalBytes > ALL_LIMIT) {
    if (!tier) { fail('⑨', `总量 ${totalBytes}B > 13MB 且无 R12 标记`); ok = false } else { warns.push('总量') }
  }
  if (ok) pass('⑨-c′', `体积三态：单段最大 ${(maxSeg / 1024).toFixed(1)}KiB ≤200KB、单套 ≤2.6MB、总量 ${(totalBytes / 1048576).toFixed(2)}MiB ≤13MB（${tier ? 'R12 档生效（WARN ' + warns.length + ' 项）' : '默认档，零 WARN'}）`)
}

// ⑨-d′ credit 按套（大肥鱼 CC BY-NC-SA 4.0 / 4 套 MIT + LICENSE 全文 + Co-Creator）
{
  let ok = true
  for (const id of AVATAR_IDS) {
    const p = parsed[id]
    if (!p) { ok = false; continue }
    const want = id === 'dafeiyu' ? 'cc-by-nc-sa-4.0' : 'mit'
    if (p.credit !== want) { fail('⑨', `${id}: CREDIT='${p.credit}'，应为 '${want}'`); ok = false }
    const src = read(path.join(SOURCES_DIR, `${id}.ts`))
    if (/AI\s*生成|AI 视频生成/.test(src)) { fail('⑨', `${id}: sources 出现「AI 生成」字样（只允许走 13 §2.5 自制路径条件句）`); ok = false }
    if (id !== 'dafeiyu' && !/dsh-pet-ai-sisters/.test(src)) { fail('⑨', `${id}: 4 套署名应为 linyucion/dsh-pet-ai-sisters`); ok = false }
    if (/crosspet/i.test(src)) { fail('⑨', `${id}: 仍残留 CrossPet 署名`); ok = false }
  }
  if (manifest && manifest.licenseSummary) {
    const four = manifest.licenseSummary['gpt/claude/doubao/gemini']
    if (!four || four.license !== 'MIT') { fail('⑨', 'manifest.licenseSummary 4 套应为 MIT'); ok = false }
    if (four && four.licenseFile) {
      // licenseFile 的根是 `02-设计图/`（值形如 `素材/LICENSE-dsh-pet-ai-sisters.txt`）
      const lf = path.join(path.dirname(path.dirname(MANIFEST)), four.licenseFile)
      if (!exists(lf)) { fail('⑨', `manifest 指向的 LICENSE 全文不存在：${four.licenseFile}`); ok = false }
      else if (!/Co-Creator/i.test(read(lf))) { fail('⑨', 'LICENSE 全文缺 AI Co-Creator 段'); ok = false }
    } else { fail('⑨', 'manifest.licenseSummary 4 套缺 licenseFile'); ok = false }
    if (!manifest.licenseSummary.dafeiyu || manifest.licenseSummary.dafeiyu.license !== 'CC BY-NC-SA 4.0') {
      fail('⑨', 'manifest.licenseSummary 大肥鱼应为 CC BY-NC-SA 4.0'); ok = false
    }
  } else {
    fail('⑨', `manifest.json 不可读或缺少 licenseSummary（${path.relative(ROOT, MANIFEST)}）`); ok = false
  }
  if (ok) pass('⑨-d′', 'credit 按套：大肥鱼 CC BY-NC-SA 4.0；4 套 MIT + LICENSE 全文（含 Co-Creator 段）；无 CrossPet 残留；无「AI 生成」字样')
}

// ⑨-e′ 无 poster + 无旧档残留
{
  let ok = true
  const stray = []
  for (const id of AVATAR_IDS) {
    const dir = path.join(MEDIA_DIR, id)
    if (!exists(dir)) continue
    for (const f of fs.readdirSync(dir)) {
      if (/poster/i.test(f)) { fail('⑨', `${id}/${f}：不得产出 poster 文件`); ok = false }
      if (!NAME_RE.test(f)) stray.push(`${id}/${f}`)
    }
  }
  if (stray.length) { fail('⑨', `media 里有旧档/非法残留（st1/st3/blink/walk1/walk2/tapN/webp/poster）：${stray.join(', ')}`); ok = false }
  if (ok) pass('⑨-e′', 'media 下只有 65 个 ^(idle|walk|drag|tap\\d{2})\\.webm$；无 poster、无 webp/png 旧档残留')
}

// ⑨-f 命中区（25 条 + hand 2 元数组 + actions 引用存在 + 主段互异 + 并集 ≥95%）
{
  const PARTS = ['head', 'face', 'body', 'hand', 'foot']
  let ok = true
  for (const id of AVATAR_IDS) {
    const p = parsed[id]
    if (!p) { ok = false; continue }
    const tapKeys = new Set(p.taps.map(t => t.key))
    const sigs = new Set()
    for (const part of PARTS) {
      const m = p.parts[part]
      if (!m) { ok = false; continue }
      if (!m.hitOk) { fail('⑨', `${id}.${part}: 缺 hit`); ok = false }
      if (!m.handOk) { fail('⑨', `${id}.hand: hit 必为 Rect[]（左右两颗）`); ok = false }
      if (m.actions.length < 2) { fail('⑨', `${id}.${part}: actions 只有 ${m.actions.length} 项（应 ≥2）`); ok = false }
      for (const a of m.actions) {
        if (!tapKeys.has(a)) { fail('⑨', `${id}.${part}: actions 引用了不存在的 tap key '${a}'`); ok = false }
      }
      if (m.lines.length < 3) { fail('⑨', `${id}.${part}: lines 只有 ${m.lines.length} 项（应 ≥3）`); ok = false }
      const sig = m.actions.join(',') + '|' + m.lines.join(',')
      if (sigs.has(sig)) { fail('⑨', `${id}: ${part} 与另一部位的 actions/lines 完全相同`); ok = false }
      sigs.add(sig)
    }
    const mains = PARTS.map(part => (p.parts[part] && p.parts[part].actions[0]) || '')
    if (new Set(mains).size !== PARTS.length) { fail('⑨', `${id}: 五部位主段（actions[0]）必须互不相同，实际 ${mains.join(',')}`); ok = false }

    // 并集：取每部位 hit 里的归一化矩形（只到 actions 之前的片段）
    const own = []
    for (const part of PARTS) {
      const seg = p.parts[part] ? p.parts[part].tail : ''
      const cut = seg.indexOf('actions:')
      const block = cut > 0 ? seg.slice(0, cut) : seg
      const reRect = /\{\s*x:\s*([\d.]+),\s*y:\s*([\d.]+),\s*w:\s*([\d.]+),\s*h:\s*([\d.]+)\s*\}/g
      let mm
      while ((mm = reRect.exec(block)) !== null) own.push({ x: +mm[1], y: +mm[2], w: +mm[3], h: +mm[4] })
    }
    const N = 200
    let covered = 0
    for (let gy = 0; gy < N; gy++) {
      const v = (gy + 0.5) / N
      for (let gx = 0; gx < N; gx++) {
        const u = (gx + 0.5) / N
        if (own.some(r => u >= r.x && u <= r.x + r.w && v >= r.y && v <= r.y + r.h)) covered += 1
      }
    }
    const union = covered / (N * N)
    if (union < 0.95) { fail('⑨', `${id}: 五部位并集 ${(union * 100).toFixed(1)}% < 95%`); ok = false }
  }
  if (ok) pass('⑨-f', '五部位 25 条齐备（hand.hit 为 2 元数组）；actions ≥2 且引用存在的 tapNN；lines ≥3；两部位不完全相同；主段互不相同；网格并集 ≥95%')
}

// ── ⑩ 共享常量同源 ──────────────────────────────────────────────────────────
{
  const manager = path.join(ROOT, 'electron/pet-manager.js')
  const petTs = path.join(FE, 'src/utils/pet.ts')
  const indexTs = path.join(AVATARS_DIR, 'index.ts')
  let ok = true
  // REQ-20261220-001：新常量也要同源断言（既有断言原样保留，只增量）
  let bubbleM = ''
  let maxM = ''
  let reserveM = ''
  if (!exists(manager) || !exists(petTs) || !exists(indexTs)) {
    fail('⑩', '缺 pet-manager.js / pet.ts / pet-avatars/index.ts'); ok = false
  } else {
    const mgr = read(manager)
    const pt = read(petTs)
    const ix = read(indexTs)
    const idsMgr = (mgr.match(/AVATAR_IDS\s*=\s*\[([^\]]*)\]/) || [])[1] || ''
    const idsFe = (ix.match(/AVATAR_IDS[^=]*=\s*\[([^\]]*)\]/) || [])[1] || ''
    const norm = s => (s.match(/'([\w]+)'/g) || []).map(x => x.replace(/'/g, '')).join(',')
    if (norm(idsMgr) !== norm(idsFe)) { fail('⑩', `AVATAR_IDS 不同源：mgr=[${norm(idsMgr)}] fe=[${norm(idsFe)}]`); ok = false }
    const scaleM = (mgr.match(/SCALE_PX\s*=\s*\{\s*sm:\s*(\d+),\s*md:\s*(\d+),\s*lg:\s*(\d+)\s*\}/) || [])
    if (scaleM[1] !== '120' || scaleM[2] !== '160' || scaleM[3] !== '200') { fail('⑩', 'SCALE_PX 应为 sm:120 / md:160 / lg:200'); ok = false }
    // ★ REQ-20261220-001：以下为**新增**断言（既有 BUBBLE_W === PET_BUBBLE_W 断言不得删改）
    bubbleM = (mgr.match(/BUBBLE_W\s*=\s*(\d+)/) || [])[1]
    const bubbleF = (pt.match(/PET_BUBBLE_W\s*=\s*(\d+)/) || [])[1]
    if (!bubbleM || bubbleM !== bubbleF) { fail('⑩', `BUBBLE_W 不同源：mgr=${bubbleM} / pet.ts=${bubbleF}`); ok = false }
    maxM = (mgr.match(/PET_BUBBLE_MAX_W\s*=\s*(\d+)/) || [])[1]
    const maxF = (pt.match(/PET_BUBBLE_MAX_W\s*=\s*(\d+)/) || [])[1]
    if (!maxM || maxM !== maxF) { fail('⑩', `PET_BUBBLE_MAX_W 不同源：mgr=${maxM} / pet.ts=${maxF}`); ok = false }
    reserveM = (mgr.match(/BUBBLE_RESERVE\s*=\s*(\d+)/) || [])[1]
    if (reserveM !== '100') { fail('⑩', `BUBBLE_RESERVE 应为 100（4 行 88 + 底距 8 = 96 ≤ 100），实际=${reserveM}`); ok = false }
    const winMinPlus = (mgr.match(/WIN_MIN_W\s*=\s*PET_BUBBLE_MAX_W\s*\+\s*(\d+)/) || [])[1]
    if (winMinPlus !== '8') { fail('⑩', `WIN_MIN_W 应为 PET_BUBBLE_MAX_W + 8（公式、不写死两份），实际 +${winMinPlus}`); ok = false }
  }
  if (ok) pass('⑩', `AVATAR_IDS / SCALE_PX(120/160/200) / BUBBLE_W(${bubbleM}) / PET_BUBBLE_MAX_W(${maxM}) / BUBBLE_RESERVE(${reserveM}) / WIN_MIN_W=+8 主进程与前端同源`)
}

// ── ⑪ electron/package.json build.files 含 5 个主进程文件 ────────────────────
{
  const p = path.join(ROOT, 'electron/package.json')
  if (!exists(p)) fail('⑪', '缺 electron/package.json')
  else {
    const j = JSON.parse(read(p))
    const files = (j.build && Array.isArray(j.build.files)) ? j.build.files : []
    const need = ['pet-manager.js', 'pet-fullscreen-probe.ps1', 'pet-api.js', 'pet-watch.js', 'pet-talk.js']
    const missing = need.filter(f => !files.includes(f))
    if (missing.length) fail('⑪', `electron/package.json build.files 缺：${missing.join(', ')}（打包后会崩）`)
    else pass('⑪', 'electron/package.json build.files 含 5 个主进程文件（pet-manager / probe / pet-api / pet-watch / pet-talk）')
  }
}

// ── ⑫ app.css 末节 §59 + tokens.css 不含 pet 痕迹 ────────────────────────────
{
  const appCss = path.join(FE, 'assets/app.css')
  const tokens = path.join(FE, 'assets/tokens.css')
  let ok = true
  if (!exists(appCss)) { fail('⑫', '缺 assets/app.css'); ok = false }
  if (!exists(tokens)) { fail('⑫', '缺 assets/tokens.css'); ok = false }
  if (ok) {
    const headers = [...read(appCss).matchAll(/^\/\*\s*=+\s*(\d+)\./gm)].map(m => Number(m[1]))
    const count59 = headers.filter(n => n === 59).length
    const last = headers[headers.length - 1]
    if (count59 !== 1) { fail('⑫', `app.css 的 §59 出现 ${count59} 次（应恰 1 次）`); ok = false }
    if (last !== 59) { fail('⑫', `app.css 最后一节是 §${last}（应为 §59：新节只能追加在末尾）`); ok = false }
    if (/pet/i.test(read(tokens))) { fail('⑫', 'tokens.css 出现了 pet 痕迹（应零改动）'); ok = false }
  }
  if (ok) pass('⑫', 'app.css 末节 = §59（出现 1 次）；tokens.css 无 pet 痕迹')
}

// ── ⑬（S-9 口径改）CSS：旧关键帧必须删；E-24/25 在；reduced-motion 在 ─────────
{
  const cssPath = path.join(FE, 'assets/pet-avatar.css')
  let ok = true
  if (!exists(cssPath)) { fail('⑬', '缺 assets/pet-avatar.css'); ok = false }
  else {
    const css = stripComments(read(cssPath))
    const dead = ['av-idle', 'av-blink', 'av-micro-arm', 'av-micro-leg', 'av-walk', 'av-breath', 'av-sway']
    for (const d of dead) {
      if (new RegExp(`\\b${d}\\b`).test(css)) { fail('⑬', `pet-avatar.css 仍含已作废的 ${d}（S-9 后旧关键帧在 = FAIL）`); ok = false }
    }
    if (/\.av-anim\.is-st1|\.av-anim\.is-st3/.test(css)) { fail('⑬', 'pet-avatar.css 仍含 .av-anim.is-st1 / is-st3（video 态不挂 CSS 关键帧）'); ok = false }
    for (const k of ['av-turn', 'av-settle']) {
      if (!new RegExp(`@keyframes\\s+${k}\\b`).test(css)) { fail('⑬', `pet-avatar.css 缺 @keyframes ${k}（E-24/E-25 必留）`); ok = false }
    }
    if (!css.includes('prefers-reduced-motion')) { fail('⑬', 'pet-avatar.css 缺 prefers-reduced-motion 段'); ok = false }
    if (/clip-path/.test(css)) { fail('⑬', 'pet-avatar.css 不得使用 clip-path'); ok = false }
  }
  if (ok) pass('⑬', 'CSS 口径：作废的 5 组关键帧（idle/blink/micro-arm/micro-leg/walk + breath/sway）已删；E-24/E-25（av-turn/av-settle）保留；reduced-motion 段在；E-26 无 CSS 类（天然满足）')
}

// ── ⑭ 安全不变式 ─────────────────────────────────────────────────────────────
{
  let ok = true
  const walkDeep = (dir, out = []) => {
    for (const name of fs.readdirSync(dir)) {
      const p = path.join(dir, name)
      const st = fs.statSync(p)
      if (st.isDirectory()) walkDeep(p, out)
      else if (/\.(ts|vue|js|cjs)$/.test(name)) out.push(p)
    }
    return out
  }
  const isPetFile = (f) =>
    /[\\/]components[\\/]pet[\\/]/.test(f) ||
    /[\\/]pet-avatars[\\/]/.test(f) ||
    /[\\/](Pet[A-Za-z]*\.vue|usePet[A-Za-z]*\.ts|pet\.ts|pet-window\.ts)$/.test(f)
  const feSrc = path.join(FE, 'src')
  if (exists(feSrc)) {
    for (const f of walkDeep(feSrc)) {
      if (!isPetFile(f)) continue
      const s = read(f)
      if (/deepseek\/answer/.test(s)) { fail('⑭', `${path.relative(FE, f)} 出现了 deepseek/answer（桌宠的答复只允许主进程发）`); ok = false }
      if (/approve_all/.test(s)) { fail('⑭', `${path.relative(FE, f)} 出现了 approve_all（禁止）`); ok = false }
    }
  }
  const elDir = path.join(ROOT, 'electron')
  if (exists(elDir)) {
    for (const name of fs.readdirSync(elDir)) {
      if (!name.endsWith('.js')) continue
      const s = read(path.join(elDir, name))
      if (/api\/deepseek\/answer/.test(s) && name !== 'pet-api.js') {
        fail('⑭', `electron/${name} 出现了 /api/deepseek/answer（只允许在 pet-api.js）`); ok = false
      }
    }
    const apiFile = path.join(elDir, 'pet-api.js')
    if (exists(apiFile)) {
      const s = read(apiFile)
      const fn = (s.match(/async answer\s*\(([^)]*)\)/) || [])[1] || ''
      if (/action/.test(fn)) { fail('⑭', `pet-api.js 的 answer(${fn}) 带上了 action 形参（必须硬编码 approve）`); ok = false }
      if (!/action:\s*'approve'/.test(s)) { fail('⑭', 'pet-api.js 里 answer 的 action 不是硬编码 approve'); ok = false }
    } else { fail('⑭', '缺 electron/pet-api.js'); ok = false }
  }
  const chatDir = path.join(ROOT, 'src/main/java/com/example/agentdeepseek/chat')
  if (exists(chatDir)) {
    const callers = []
    const walkJava = (dir) => {
      for (const name of fs.readdirSync(dir)) {
        const p = path.join(dir, name)
        const st = fs.statSync(p)
        if (st.isDirectory()) { walkJava(p); continue }
        if (!name.endsWith('.java')) continue
        if (name === 'PendingQuestionStore.java') continue
        if (/\.listPending\s*\(/.test(stripComments(read(p)))) callers.push(p)
      }
    }
    walkJava(chatDir)
    if (callers.length !== 1) {
      fail('⑭', `chat 域里 listPending( 的调用点 = ${callers.length} 个（应恰 1 个：PetApprovalQueryServiceImpl）`); ok = false
    } else {
      const only = callers[0]
      if (!/PetApprovalQueryServiceImpl\.java$/.test(only)) {
        fail('⑭', `listPending( 的唯一调用点应是 PetApprovalQueryServiceImpl，实际 ${path.basename(only)}`); ok = false
      } else if (!/getOwnedConversation/.test(read(only))) {
        fail('⑭', 'PetApprovalQueryServiceImpl 里没有 getOwnedConversation（归属过滤被删了？）'); ok = false
      }
    }
  }
  if (ok) pass('⑭', '安全不变式：前端无 deepseek/answer 与 approve_all；electron 里答复只在 pet-api.js 且 answer 无 action 形参；listPending( 全后端唯一调用点 + getOwnedConversation 在位')
}

// ── 汇总 ────────────────────────────────────────────────────────────────────
console.log('')
if (errors.length) {
  console.error(`✗ check:pet 失败（${errors.length} 个问题，未通过的项：${[...failedItems].join(' ')}）`)
  errors.forEach(e => console.error(e))
  process.exit(1)
}
console.log(`✓ check:pet 全部通过（${total} 项必做）`)
