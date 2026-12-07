#!/usr/bin/env node
/**
 * 批量运行 src/test/java 下的 main() 自检程序（P1-13 配套工具）。
 * ----------------------------------------------------------------------------
 * 背景：项目里 70 个「测试」都是 main() 自检，没有 @Test，Maven 不会执行。
 * 这些自检程序大多用 System.exit(失败码) 报告结果 —— 直接在同一 JVM 里反射调用
 * 会把构建进程杀掉，所以必须逐个起子进程（本脚本与 SelfCheckSuite 同一策略）。
 *
 * 用法：
 *   mvn -q test-compile -DskipFrontend=true
 *   mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt -DskipFrontend=true
 *   node scripts/run-selfchecks.cjs [类名过滤]
 *
 * 输出：
 *   - 逐类 PASS/FAIL 与耗时
 *   - 失败类的输出尾部（便于判断是环境缺失还是真回归）
 *   - target/selfcheck-result.json（供 CI / 人工分析）
 */
const fs = require('fs')
const path = require('path')
const { spawnSync } = require('child_process')

const ROOT = process.cwd()
const cpFile = path.join(ROOT, 'target/cp.txt')
if (!fs.existsSync(cpFile)) {
  console.error('缺少 target/cp.txt，请先执行：mvn -q dependency:build-classpath -Dmdep.outputFile=target/cp.txt -DskipFrontend=true')
  process.exit(2)
}
const deps = fs.readFileSync(cpFile, 'utf8').trim()
const fullCp = ['target/classes', 'target/test-classes', deps].join(path.delimiter)

const filter = process.argv[2] || ''
const files = []
function walk(dir) {
  for (const f of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, f.name)
    if (f.isDirectory()) walk(p)
    else if (p.endsWith('.java')) files.push(p)
  }
}
walk(path.join(ROOT, 'src/test/java'))

/*
  只跑「有 main 方法」的自检类（2026-12-08 修复误扫）。

  项目里现在混着两类测试：老的 main() 自检（System.exit 报结果，Maven 不执行）
  与 JUnit @Test 类（由 mvn test 驱动）。旧实现按文件名全收，把 JUnit 类也当 main
  程序跑，表现为批量「找不到或无法加载主类 / 需要一个 main 方法」的假失败。
  以源码里是否有 `static void main(String` 为准，比按类名后缀猜更可靠。
 */
const targets = files
  .map(f => {
    const source = fs.readFileSync(f, 'utf8')
    if (!/static\s+void\s+main\s*\(\s*String/.test(source)) return null
    return path.relative(path.join(ROOT, 'src/test/java'), f).replace(/\.java$/, '').replace(/[\\/]/g, '.')
  })
  .filter(Boolean)
  // SelfCheckSuiteTest 是 JUnit 入口（没有 main），由 mvn test 驱动，不进本脚本
  .filter(cls => !cls.endsWith('SelfCheckSuiteTest'))
  .filter(cls => !filter || cls.toLowerCase().includes(filter.toLowerCase()))
  .sort()

const results = []
for (const cls of targets) {
  const t0 = Date.now()
  const r = spawnSync('java', ['-cp', fullCp, cls], { encoding: 'utf8', timeout: 180000 })
  const ms = Date.now() - t0
  const out = `${r.stdout || ''}${r.stderr || ''}`
  results.push({ cls, code: r.status, signal: r.signal, ms, out })
  const mark = r.status === 0 ? 'PASS' : 'FAIL'
  console.log(`${mark} ${String(ms).padStart(6)}ms ${cls}${r.signal ? ` [${r.signal}]` : ''}`)
}

const pass = results.filter(r => r.code === 0)
const fail = results.filter(r => r.code !== 0)
console.log(`\n===== 汇总: ${pass.length} 通过 / ${fail.length} 失败 / 共 ${results.length} =====`)
for (const r of fail) {
  console.log(`\n[FAIL] ${r.cls} (code=${r.code}${r.signal ? `, signal=${r.signal}` : ''}, ${r.ms}ms)`)
  console.log(r.out.trim().split('\n').slice(-6).join('\n'))
}

fs.writeFileSync(
  path.join(ROOT, 'target/selfcheck-result.json'),
  JSON.stringify(results.map(r => ({ cls: r.cls, code: r.code, ms: r.ms })), null, 2)
)
