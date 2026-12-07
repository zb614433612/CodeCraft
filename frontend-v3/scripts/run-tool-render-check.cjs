/**
 * 工具渲染回归（策略级，不启动应用）
 * ----------------------------------------------------------------------------
 * 把 `scripts/tool-render-check.ts` 编译成 CommonJS 后直接跑断言：
 *   - 用真实工具输出样本驱动 22 个策略；
 *   - 断言成败推断 / 折叠摘要 / 展开形态 / 已知误判案例；
 *   - 退出码非 0 表示有断言失败，可直接接进 CI。
 *
 * 用法：npm run check:tool-render
 *
 * 为什么要先编译：前端包是 `"type": "module"`，而回归脚本在 Node 里跑，
 * 用 tsc 输出 CommonJS 最省事（临时目录自带 package.json 覆盖模块类型）。
 */
const { execFileSync } = require('node:child_process')
const fs = require('node:fs')
const path = require('node:path')

const frontendRoot = path.resolve(__dirname, '..')
const outDir = path.resolve(frontendRoot, '..', '.tmp-tool-check')
const tscBin = process.platform === 'win32' ? 'tsc.cmd' : 'tsc'
const tsc = path.join(frontendRoot, 'node_modules', '.bin', tscBin)

fs.mkdirSync(outDir, { recursive: true })
fs.writeFileSync(path.join(outDir, 'package.json'), '{"type":"commonjs"}')

execFileSync(
  tsc,
  [
    'scripts/tool-render-check.ts',
    '--ignoreConfig',
    '--outDir', outDir,
    '--module', 'commonjs',
    '--target', 'es2020',
    '--moduleResolution', 'node',
    '--skipLibCheck',
    '--esModuleInterop',
    '--ignoreDeprecations', '6.0',
    '--types', 'node'
  ],
  { cwd: frontendRoot, stdio: 'inherit', shell: process.platform === 'win32' }
)

require(path.join(outDir, 'scripts', 'tool-render-check.js'))
