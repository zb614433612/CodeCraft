/**
 * 工具渲染回归（策略级，无需启动应用）
 * ----------------------------------------------------------------------------
 * 用真实工具输出样本驱动策略，断言四件事：
 *   1. 成败推断（历史消息走文本判据：不许把【任务台账】这类成功输出判失败）；
 *   2. 折叠摘要（标签 / 目标 / 徽章）；
 *   3. 展开模型的形态（表格 / 列表 / 错误卡 / 代码块）；
 *   4. 已知误判案例（双层标题、失败标题词、退出码、取消）。
 *
 * 运行方式见 scripts/run-tool-render-check.cjs（tsc 编译后 node 执行）。
 */
import {
  clipToolDetail,
  extractErrorTitle,
  inferToolState,
  isCancelledText,
  isErrorText,
  renderToolModel,
  splitToolWrapper,
  toolHeadline
} from '../src/utils/tool-render/index'

let pass = 0
let fail = 0
const failures: string[] = []

function check(name: string, cond: boolean, detail?: string): void {
  if (cond) {
    pass += 1
    console.log(`PASS  ${name}`)
  } else {
    fail += 1
    failures.push(`${name}${detail ? ` — ${detail}` : ''}`)
    console.log(`FAIL  ${name}${detail ? ` — ${detail}` : ''}`)
  }
}

/* ============================ 样本 ============================ */

const S = {
  taskList: `【任务台账】本工作目录进行中的任务（自动维护，供跨会话恢复）：
- [ ] T1 创建接口
- [x] T2 补测试`,

  ledger: `【项目记录】本工作目录已沉淀 15 个模块：build-test、command-tool、tool-render`,

  projectInfo: `【模块结构】
  - demo (root)
    - demo-api
【依赖列表】
  - spring-boot 3.4.0`,

  agentInvoke: `【最终答复】已完成重构。
【工具轨迹摘要】12 次工具调用，4 个文件变更`,

  mcpEmpty: `【MCP-GitHub】工具 create_issue 执行完成，无返回内容`,

  writerBatch: `✅ 批量编辑成功：C:\\work\\demo\\src\\App.ts
共修改 2 处：第 3、8 行

[TOOL_RESULT]
{
  "status": "success",
  "filePath": "C:\\\\work\\\\demo\\\\src\\\\App.ts",
  "size": 1200,
  "additions": 6,
  "deletions": 2
}
[/TOOL_RESULT]`,

  writerMatchFail: `【匹配失败】在文件中未找到 old_text 的精确匹配。
建议：先用 file_explorer(action=read) 读取文件。`,

  desktopError: `【错误类型】【参数错误】缺少动作定义：请使用 actions 数组（批量形态）或顶层 action 字段`,

  cmdOk: `执行命令：npm run build
工作目录：C:\\work\\demo
────────────────────────────────────────
退出码：0
耗时：3.2 秒
✓ built in 3.2s
error: some warning in dependency`,

  cmdFail: `执行命令：npm run build
工作目录：C:\\work\\demo
────────────────────────────────────────
退出码：1
耗时：2.0 秒
Failed to compile`,

  sql: `目标库：CodeCraft 系统库
查询完成，返回 2 行

[{"id":1,"name":"alpha"},{"id":2,"name":"beta"}]`,

  readFile: `路径: C:\\work\\demo\\src\\App.ts
编码: UTF-8
类型: 文件
总行数: 877 行
本次显示: 第 1 - 877 行（读到 100%）
────────────────────────────────────────
   1 │ import x
   2 │ export y`,

  gitStatus: `文件变更状态：
 M src/App.ts
?? new.ts`,

  imageMulti: `【图像生成成功】
模型：qwen-image-3.0-pro
提示词：两只猫
文件：.codecraft/generated-media/image-20261231-120000-aaa-1.png
绝对路径：C:\\work\\demo\\.codecraft\\generated-media\\image-20261231-120000-aaa-1.png
资产ID：101
预览：/api/files/101/preview
尺寸：1024×1024
数量：3 张
其余图片：
[2] 文件：.codecraft/generated-media/image-20261231-120000-aaa-2.png
[2] 绝对路径：C:\\work\\demo\\.codecraft\\generated-media\\image-20261231-120000-aaa-2.png
[2] 资产ID：102
[2] 预览：/api/files/102/preview
[3] 文件：.codecraft/generated-media/image-20261231-120000-aaa-3.png
[3] 绝对路径：C:\\work\\demo\\.codecraft\\generated-media\\image-20261231-120000-aaa-3.png
[3] 资产ID：103
[3] 预览：/api/files/103/preview
计费：阿里百炼 Credits（按次抵扣，非 token 结算）`,

  imageSingle: `【图像生成成功】
模型：qwen-image-3.0-pro
提示词：一只猫
文件：.codecraft/generated-media/image-20261231-120000-bbb.png
绝对路径：C:\\work\\demo\\.codecraft\\generated-media\\image-20261231-120000-bbb.png
资产ID：55
预览：/api/files/55/preview
尺寸：1024×1024
计费：阿里百炼 Credits（按次抵扣，非 token 结算）`,

  executorError: `工具执行异常: Connection reset`,

  cancelled: `操作未获批准，已取消`,

  unknownToolJson: `{"foo":"bar"}`
} as const

/* ============================ 1. 成败推断 ============================ */

check('task_manager list 不被判失败', inferToolState('task_manager', S.taskList) === 'success')
check('task_manager ledger 不被判失败', inferToolState('task_manager', S.ledger) === 'success')
check('project_info 不被判失败', inferToolState('project_info', S.projectInfo) === 'success')
check('agent_invoke 不被判失败', inferToolState('agent_invoke', S.agentInvoke) === 'success')
check('MCP 空结果不被判失败', !isErrorText(S.mcpEmpty))
check('file_writer 匹配失败被判失败', inferToolState('file_writer', S.writerMatchFail) === 'error')
check('desktop 双层标题被判失败', inferToolState('desktop', S.desktopError) === 'error')
check('命令退出码 0 判成功（输出含 error 字样）', inferToolState('command', S.cmdOk) === 'success')
check('命令退出码 1 判失败', inferToolState('command', S.cmdFail) === 'error')
check('工具执行异常被判失败', isErrorText(S.executorError))
check('空内容推断为 unknown', inferToolState('file_explorer', '') === 'unknown')
check('权限拒绝被识别为取消', isCancelledText(S.cancelled))
// 历史消息的完整状态推断：取消必须映射成 cancelled，而不是成功/失败（与后端 deriveStatus 同序）
check('历史取消状态推断为 cancelled', inferToolState('desktop', S.cancelled) === 'cancelled')
check('未知工具不判失败', inferToolState('some_new_tool', S.unknownToolJson) === 'success')

/* ============================ 2. 错误标题 ============================ */

check('双层标题取第二个括号', extractErrorTitle(S.desktopError) === '参数错误', extractErrorTitle(S.desktopError))
check('匹配失败标题正确', extractErrorTitle(S.writerMatchFail) === '匹配失败', extractErrorTitle(S.writerMatchFail))

/* ============================ 3. 折叠摘要 ============================ */

const taskHeadline = toolHeadline('task_manager', S.taskList)
check('台账摘要标签', taskHeadline.label === '任务台账', taskHeadline.label)
check('台账摘要不显示失败', taskHeadline.failed === false)

const writerHeadline = toolHeadline('file_writer', S.writerBatch)
check('批量编辑摘要含路径', !!writerHeadline.target && writerHeadline.target.includes('App.ts'), writerHeadline.target)
check('批量编辑徽章 +6 -2', writerHeadline.badge === '+6 -2', writerHeadline.badge)

const cmdHeadline = toolHeadline('command', S.cmdOk)
check('命令摘要徽章退出码 0', cmdHeadline.badge === '退出码 0', cmdHeadline.badge)
check('命令摘要不显示失败', cmdHeadline.failed === false)

const readHeadline = toolHeadline('file_explorer', S.readFile)
check('读取摘要徽章 877 行', readHeadline.badge === '877 行', readHeadline.badge)
check('读取摘要标签', readHeadline.label === '文件读取', readHeadline.label)

/* ============================ 4. 展开模型 ============================ */

const sqlModel = renderToolModel('execute_sql', S.sql)
check('SQL 渲染为表格', sqlModel.kind === 'table', sqlModel.kind)
check('SQL 表格 2 行', sqlModel.table?.rows.length === 2, String(sqlModel.table?.rows.length))
check('SQL 表格列名', sqlModel.table?.columns.join(',') === 'id,name', sqlModel.table?.columns.join(','))

const readModel = renderToolModel('file_explorer', S.readFile)
check('文件读取渲染为代码', readModel.kind === 'code', readModel.kind)
check('文件读取元信息含总行数', readModel.meta.some(m => m.includes('877')), readModel.meta.join(' | '))
check('文件读取正文不含「路径:」', !(readModel.text || '').startsWith('路径:'), (readModel.text || '').slice(0, 20))

const gitModel = renderToolModel('git', S.gitStatus)
check('Git 状态渲染为列表', gitModel.kind === 'list', gitModel.kind)

const writerModel = renderToolModel('file_writer', S.writerBatch)
// 批量编辑的真实输出没有 diff 行（工具只回「共修改 N 处」），所以是文本卡片 + 规模元信息
check('批量编辑渲染为文本卡片', writerModel.kind === 'text', writerModel.kind)
check('批量编辑元信息含共修改处数', writerModel.meta.some(m => m.includes('共修改 2 处')), writerModel.meta.join(' | '))

// 图像多图（n>1）：首张走行首「键：值」，第 2 张起是「其余图片：」下的 [n] 编号块
const multiImageModel = renderToolModel('image_generate', S.imageMulti)
check('图像多图渲染为 image 卡', multiImageModel.kind === 'image', multiImageModel.kind)
check('图像多图不被判失败', multiImageModel.failed === false)
check('图像多图首张资产 101', multiImageModel.image?.assetId === 101, String(multiImageModel.image?.assetId))
check('图像多图共 3 张', multiImageModel.images?.length === 3, String(multiImageModel.images?.length))
check('图像多图第 2 张资产 102', multiImageModel.images?.[1]?.assetId === 102, String(multiImageModel.images?.[1]?.assetId))
check('图像多图第 3 张预览地址', multiImageModel.images?.[2]?.src === '/api/files/103/preview', String(multiImageModel.images?.[2]?.src))

const singleImageModel = renderToolModel('image_generate', S.imageSingle)
check('图像单图不产生多图列表', singleImageModel.images === undefined)

// 状态优先：已判定失败时强制错误卡（即使文本本身像成功）
const forcedError = renderToolModel('file_writer', S.writerBatch, undefined, undefined, 'failed')
check('failed 状态强制错误卡', forcedError.kind === 'error', forcedError.kind)
check('错误卡带标题', !!forcedError.error?.title, String(forcedError.error?.title))

const cancelledModel = renderToolModel('command', S.cancelled, undefined, undefined, 'cancelled')
check('cancelled 不显示成失败', cancelledModel.failed === false)
check('cancelled 徽章已取消', cancelledModel.badge === '已取消', cancelledModel.badge)

const fallbackModel = renderToolModel('some_new_tool', S.unknownToolJson)
check('未知工具 JSON 走 json 形态', fallbackModel.kind === 'json', fallbackModel.kind)
check('未知工具不判失败', fallbackModel.failed === false)

/* ======================= 5. 同一次工具调用只出一张卡 ======================= */

/*
  真实链路：后端把同一次调用的结果发两遍 ——
    ① 结构化 tool_result：content = 干净正文；
    ② thinking 文本包装：虚线头 + `> **工具名**` + 同一份正文。
  前端靠「正文前 200 字符」认领，若不剥离名字行，两边前缀永远不同 → 建两张卡
  （用户看到的就是「一个工具显示两次调用」）。
*/
const thinkingData = `\n\n${
  '-'.repeat(48)
}工具调用:${
  '-'.repeat(48)
}\n> **file_explorer**\n${S.readFile}\n\n`
const markerIdx = thinkingData.indexOf('----工具调用:----')
const lineEnd = thinkingData.indexOf('\n', markerIdx)
const toolContent = lineEnd !== -1 ? thinkingData.slice(lineEnd + 1).trim() : ''

const wrapperSplit = splitToolWrapper(toolContent)
const structuredDetail = clipToolDetail(S.readFile, 4000).trim()
const wrappedDetail = clipToolDetail(wrapperSplit.body, 4000).trim()

check('包装解析出工具名', wrapperSplit.name === 'file_explorer', wrapperSplit.name)
check('包装正文与结构化结果同源', wrapperSplit.body === S.readFile.trim(), wrapperSplit.body.slice(0, 30))
check(
  '两路内容指纹一致（同一次调用只建一张卡）',
  wrappedDetail.slice(0, 200) === structuredDetail.slice(0, 200)
)
// 反向锁：不剥离时前缀必然不同。这正是「一个工具显示两次」的根因，禁止删掉剥离逻辑。
check(
  '不剥离则指纹不同（防回退）',
  clipToolDetail(toolContent, 4000).trim().slice(0, 200) !== structuredDetail.slice(0, 200)
)

/* ============================ 汇总 ============================ */

console.log('')
console.log(`结果：${pass} 通过 / ${fail} 失败`)
if (fail) {
  console.log('失败项：')
  failures.forEach(item => console.log(`  - ${item}`))
  process.exit(1)
}
process.exit(0)
