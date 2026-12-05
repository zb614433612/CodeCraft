#!/usr/bin/env node
/**
 * 初始化自检（TC-INIT 用例的自动化部分）
 * ============================================================================
 * 读取 H2 的 trace 文件，判定「全新库首次启动」是否健康：
 *   · CREATE TABLE 语法错误数必须为 0 —— 建不出来等于全站不可用；
 *   · CREATE INDEX 语法错误数必须为 0 —— 索引丢了会让列表查询变慢；
 *   · 其余错误按类型统计，供人工判断是否属于可接受的已知项
 *     （老库迁移用的 ALTER ... MODIFY COLUMN、已存在列的 ADD COLUMN）。
 *
 * 用法：node scripts/check-init.cjs [tracePath]
 *   默认 data-test/codecraft.trace.db
 */
const fs = require('fs')
const path = require('path')

const file = process.argv[2] || path.join('data-test', 'codecraft.trace.db')
if (!fs.existsSync(file)) {
  console.error(`trace 文件不存在: ${file}`)
  process.exit(2)
}

const text = fs.readFileSync(file, 'utf8')

/** 统计「形如 <keyword> 的语句出现语法错误」的次数 */
function countSyntaxErrors(keyword) {
  const re = new RegExp(`Syntax error in SQL statement\\s*"${keyword}`, 'gi')
  return (text.match(re) || []).length
}

const createTableErrors = countSyntaxErrors('CREATE TABLE')
const createIndexErrors = countSyntaxErrors('CREATE INDEX')

/** 按异常首行归类 */
const types = new Map()
for (const line of text.split('\n')) {
  const m = line.match(/JdbcSQL\w+Exception:\s*(.*?)(?:\s*\[|$)/)
  if (!m) continue
  const key = m[1].replace(/\s+/g, ' ').trim().slice(0, 80)
  types.set(key, (types.get(key) || 0) + 1)
}

console.log('===== 初始化自检 =====')
console.log(`trace 文件: ${file}`)
console.log(`CREATE TABLE 语法错误: ${createTableErrors}  ${createTableErrors === 0 ? '✅' : '❌'}`)
console.log(`CREATE INDEX 语法错误: ${createIndexErrors}  ${createIndexErrors === 0 ? '✅' : '❌'}`)
console.log('--- 其他异常（按类型） ---')
if (types.size === 0) {
  console.log('（无）')
} else {
  for (const [type, count] of [...types.entries()].sort((a, b) => b[1] - a[1])) {
    console.log(`  ${count}×  ${type}`)
  }
}

const pass = createTableErrors === 0 && createIndexErrors === 0
console.log(`\n结论: ${pass ? '✅ 建表与索引全部成功' : '❌ 存在建表/索引失败，需修复 schema.sql'}`)
process.exit(pass ? 0 : 1)
