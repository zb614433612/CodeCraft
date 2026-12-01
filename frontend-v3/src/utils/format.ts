import { formatJavaCode } from '../api/project'

/**
 * 代码格式化调度。
 *
 * <p><b>分工</b>：</p>
 * <ul>
 *   <li><b>Java → 后端</b>（palantir-java-format）：前端没有可靠的 Java 格式化器，
 *       而且 Java 格式化本来就在 JVM 生态里；</li>
 *   <li><b>其余语言 → 前端 Prettier</b>：行业标准，覆盖 TS/JS/Vue/CSS/HTML/JSON/MD/YAML。</li>
 * </ul>
 *
 * <p><b>为什么按需 import</b>：Prettier 3 的各语言 parser 加起来好几 MB，
 * 全量静态引入会把编辑器 chunk 撑大一倍。这里用动态 import，
 * Vite 会把每种 parser 打成独立 chunk，用到哪个才下载哪个。</p>
 */

interface PrettierSpec {
  parser: string
  plugins: string[]
}

/** 扩展名 → Prettier 解析器配置（键必须是小写扩展名） */
const PRETTIER_SPECS: Record<string, PrettierSpec> = {
  ts: { parser: 'typescript', plugins: ['typescript', 'estree'] },
  tsx: { parser: 'typescript', plugins: ['typescript', 'estree'] },
  mts: { parser: 'typescript', plugins: ['typescript', 'estree'] },
  cts: { parser: 'typescript', plugins: ['typescript', 'estree'] },
  js: { parser: 'babel', plugins: ['babel', 'estree'] },
  jsx: { parser: 'babel', plugins: ['babel', 'estree'] },
  mjs: { parser: 'babel', plugins: ['babel', 'estree'] },
  cjs: { parser: 'babel', plugins: ['babel', 'estree'] },
  vue: { parser: 'vue', plugins: ['html', 'babel', 'estree', 'typescript', 'postcss'] },
  html: { parser: 'html', plugins: ['html'] },
  htm: { parser: 'html', plugins: ['html'] },
  css: { parser: 'css', plugins: ['postcss'] },
  scss: { parser: 'scss', plugins: ['postcss'] },
  less: { parser: 'less', plugins: ['postcss'] },
  json: { parser: 'json', plugins: ['babel'] },
  jsonc: { parser: 'json', plugins: ['babel'] },
  md: { parser: 'markdown', plugins: ['markdown'] },
  markdown: { parser: 'markdown', plugins: ['markdown'] },
  yml: { parser: 'yaml', plugins: ['yaml'] },
  yaml: { parser: 'yaml', plugins: ['yaml'] }
}

/**
 * 插件加载器。
 *
 * <p>必须写成静态字面量（不能用变量拼路径），否则 Vite 无法静态分析出 chunk 依赖。</p>
 */
const PLUGIN_LOADERS: Record<string, () => Promise<unknown>> = {
  babel: () => import('prettier/plugins/babel'),
  estree: () => import('prettier/plugins/estree'),
  typescript: () => import('prettier/plugins/typescript'),
  html: () => import('prettier/plugins/html'),
  postcss: () => import('prettier/plugins/postcss'),
  markdown: () => import('prettier/plugins/markdown'),
  yaml: () => import('prettier/plugins/yaml')
}

/** 取文件扩展名（小写，不含点） */
export function extensionOf(path: string): string {
  const name = path.split(/[\\/]/).pop() || path
  const dot = name.lastIndexOf('.')
  return dot > 0 ? name.slice(dot + 1).toLowerCase() : ''
}

/** 这个文件是否支持一键格式化 */
export function canFormat(path: string): boolean {
  const ext = extensionOf(path)
  return ext === 'java' || ext in PRETTIER_SPECS
}

/**
 * 格式化代码，返回格式化后的全文。
 *
 * <p>不落盘：调用方把结果写回编辑器（进 undo 历史），保存与否由用户决定。</p>
 *
 * @throws 文件类型不支持、语法错误等 —— 调用方负责提示用户
 */
export async function formatCode(path: string, content: string): Promise<string> {
  const ext = extensionOf(path)

  if (ext === 'java') {
    const res = await formatJavaCode(path, content)
    const data = res.data
    if (!data) {
      /*
       * 接口没返回 data：多半是后端还在跑旧版本（没有 /project/format 这个接口），
       * 或者服务没起来。直接说「不支持」会把用户带偏 —— 文件明明是 .java。
       */
      throw new Error('格式化服务不可用：请确认后端已重启（本次更新新增了 /api/project/format 接口）')
    }
    if (!data.supported) {
      throw new Error('该文件类型暂不支持格式化')
    }
    if (data.error) {
      throw new Error(data.error)
    }
    return data.content ?? content
  }

  const spec = PRETTIER_SPECS[ext]
  if (!spec) {
    throw new Error(ext ? `暂不支持格式化 .${ext} 文件` : '无法识别文件类型')
  }

  const [prettier, ...plugins] = await Promise.all([
    import('prettier/standalone'),
    ...spec.plugins.map(name => PLUGIN_LOADERS[name]())
  ])

  return prettier.format(content, {
    parser: spec.parser,
    // Prettier 3 的 plugin 模块本身就是 plugin 对象，直接传命名空间即可
    plugins: plugins as never[],
    // 与本项目现有代码风格保持一致：120 列 / 2 空格 / 无分号 / 单引号
    printWidth: 120,
    tabWidth: 2,
    useTabs: false,
    semi: false,
    singleQuote: true,
    trailingComma: 'none',
    // Vue 模板里过密换行会破坏布局，交给 Prettier 按敏感度处理
    htmlWhitespaceSensitivity: 'ignore',
    vueIndentScriptAndStyle: false
  })
}
