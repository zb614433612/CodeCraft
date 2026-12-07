/**
 * 快捷键清单（单一真相源）。
 *
 * <h3>为什么单独抽一个文件</h3>
 * <p>快捷键文档必然过期——加了新键位忘了改说明，用户按了没反应。项目里
 * {@code menu.config.ts} 已经是「唯一权威」的先例，这里沿用同一原则：
 * 设置页的快捷键页、将来的 {@code ?} 速查浮层、以及 {@code docs/KEYBOARD_SHORTCUTS.md}
 * 都从这份数据渲染，改一处即可。</p>
 *
 * <h3>数据来源</h3>
 * <p>全部来自代码扫描，不是凭记忆写的：</p>
 * <ul>
 *   <li>{@code CodeEditor.vue} 的 {@code ghostKeymap} / {@code saveKeymap}（保存 / 格式化）+ {@code goDefinition}（Ctrl+左键跳转定义）+ CM6 内置 keymap</li>
 *   <li>{@code WorkspacePanel.vue} 的标签切换与关闭（Ctrl+Tab / Ctrl+Shift+Tab / Ctrl+Alt+W）</li>
 *   <li>{@code ChatView.vue} 的 {@code onIdeShortcut}（Ctrl+B / Ctrl+J / Ctrl+Shift+L / Ctrl+Alt+C / Ctrl+Alt+F / 全屏 Esc）</li>
 *   <li>{@code ProjectFileTree.vue} 的 {@code onTreeKeydown}</li>
 *   <li>{@code ChatComposer.vue} 的 {@code @keydown.enter.exact}</li>
 *   <li>{@code ImageLightbox.vue} / {@code ConfirmHost.vue} / {@code PromptHost.vue} 等弹层的键盘处理</li>
 * </ul>
 *
 * <h3>平台差异</h3>
 * <p>{@code Ctrl} 在 macOS 上是 {@code Cmd}（代码里统一写 {@code Mod-} 就是为了这个）。
 * 展示时统一显示 {@code Ctrl}，并在页面底部注明 mac 用户的对应关系。</p>
 */

export interface ShortcutItem {
  /** 按键序列，如 ['Ctrl', 'S'] 或 ['Alt', 'Q'] */
  keys: string[]
  /** 这个组合做什么 */
  label: string
  /** 补充说明：触发条件、边界行为等。没有就不写 */
  note?: string
}

export interface ShortcutGroup {
  /** 分组标题 */
  title: string
  /** 分组图标（项目 sprite，如 'i-file'） */
  icon: string
  /** 一句话说明这组快捷键在哪个上下文生效 */
  scope: string
  items: ShortcutItem[]
}

export const SHORTCUT_GROUPS: ShortcutGroup[] = [
  {
    title: '聊天输入',
    icon: 'i-chat',
    scope: '光标在聊天输入框内时',
    items: [
      { keys: ['Enter'], label: '发送消息' },
      { keys: ['Shift', 'Enter'], label: '换行（不发送）' }
    ]
  },
  {
    title: '代码编辑器',
    icon: 'i-file',
    scope: '光标在代码编辑器内时（抽屉与标签页模式通用）',
    items: [
      { keys: ['Ctrl', 'S'], label: '保存文件' },
      { keys: ['Ctrl', 'F'], label: '查找', note: '打开 CM6 官方查找面板，支持正则与逐个跳转' },
      {
        keys: ['Alt', 'Q'],
        label: '触发 AI 代码补全',
        note: '自动模式下也可用来跳过 350ms 等待；手动模式下这是唯一的触发方式'
      },
      { keys: ['Tab'], label: '接受灰字补全', note: '没有灰字时是普通的缩进' },
      { keys: ['Esc'], label: '取消灰字补全' },
      { keys: ['Ctrl', 'Z'], label: '撤销' },
      { keys: ['Ctrl', 'Y'], label: '重做', note: 'macOS 上也可用 Cmd+Shift+Z' },
      {
        keys: ['Shift', 'Alt', 'F'],
        label: '格式化当前文件',
        note: 'VS Code 同款键位。只改写编辑器内容、不落盘，Ctrl+Z 可撤销；Java 走后端 palantir-java-format，其余语言走前端 Prettier'
      },
      {
        keys: ['Ctrl', 'Alt', 'L'],
        label: '格式化当前文件（IDEA 键位）',
        note: '与 Shift+Alt+F 等价，照顾从 IDEA 迁过来的手感'
      },
      {
        keys: ['Ctrl', '左键'],
        label: '跳转到定义',
        note: '按住 Ctrl / ⌘ 时，可跳转的符号会显示虚线。基于项目代码符号索引，JDK 类型等外部符号不参与跳转'
      }
    ]
  },
  {
    title: 'Markdown 预览',
    icon: 'i-book',
    scope: '打开 .md 文件时（编辑器头部的视图按钮与它等效）',
    items: [
      {
        keys: ['Ctrl', 'Alt', 'P'],
        label: '切换 Markdown 视图',
        note: '在「源码 → 左右对照 → 仅预览」之间循环；预览里的相对链接会用新标签打开对应文件'
      }
    ]
  },
  {
    title: '工作区与标签页',
    icon: 'i-task',
    scope: '代码视图的编辑器标签区（输入框内不触发）',
    items: [
      { keys: ['Ctrl', 'Tab'], label: '切换到下一个标签' },
      { keys: ['Ctrl', 'Shift', 'Tab'], label: '切换到上一个标签' },
      {
        keys: ['Ctrl', 'Alt', 'W'],
        label: '关闭当前标签',
        note: '标签有未保存修改时会先弹出确认，不会静默丢弃改动'
      }
    ]
  },
  {
    title: '代码视图布局',
    icon: 'i-fold',
    scope: '代码视图（聊天页左侧 IDE 布局）内',
    items: [
      {
        keys: ['Ctrl', 'Shift', 'L'],
        label: '切换视角（聊天 / 代码）',
        note: '在聊天输入框里也生效，切换不会打断正在输入的内容'
      },
      {
        keys: ['Ctrl', 'B'],
        label: '折叠 / 展开侧边面板',
        note: '输入框与编辑器内不触发，避免打断打字'
      },
      {
        keys: ['Ctrl', 'J'],
        label: '折叠 / 展开底部终端',
        note: '输入框与编辑器内不触发'
      },
      { keys: ['Ctrl', 'Alt', 'C'], label: '折叠 / 展开聊天面板' },
      { keys: ['Ctrl', 'Alt', 'F'], label: '进入 / 退出全屏阅读' },
      {
        keys: ['Esc'],
        label: '退出全屏',
        note: '仅在全屏状态下生效；其余场景 Esc 仍用于关闭弹层 / 取消操作'
      }
    ]
  },
  {
    title: '文件树',
    icon: 'i-folder',
    scope: '文件树面板获得焦点时（点一下任意行即可）',
    items: [
      { keys: ['Ctrl', 'C'], label: '复制选中项' },
      { keys: ['Ctrl', 'X'], label: '剪切选中项' },
      {
        keys: ['Ctrl', 'V'],
        label: '粘贴',
        note: '选中目录 → 粘进去；选中文件 → 粘到它旁边；什么都没选中 → 粘到项目根目录。剪贴板为空时会尝试读取系统剪贴板里的文件'
      },
      { keys: ['Ctrl', 'Z'], label: '撤销上一次删除', note: '删除是移到回收站，可连续撤销' },
      { keys: ['Delete'], label: '删除到回收站' },
      { keys: ['F2'], label: '重命名选中项' }
    ]
  },
  {
    title: '图片预览',
    icon: 'i-image',
    scope: '灯箱打开时',
    items: [
      { keys: ['←'], label: '上一张' },
      { keys: ['→'], label: '下一张' },
      { keys: ['+'], label: '放大' },
      { keys: ['-'], label: '缩小' },
      { keys: ['0'], label: '重置缩放' },
      { keys: ['Esc'], label: '关闭预览' }
    ]
  },
  {
    title: '通用',
    icon: 'i-cog',
    scope: '任意界面',
    items: [
      { keys: ['Esc'], label: '关闭当前弹层 / 取消当前操作', note: '对话框、下拉菜单、附件菜单、文件树右键菜单都遵循这个约定' },
      { keys: ['Enter'], label: '确认（输入框 / 对话框的主按钮）' }
    ]
  }
]

/** 快捷键页底部要提示的平台差异 */
export const PLATFORM_NOTE = 'macOS 上 Ctrl 对应 Cmd，Alt 对应 Option。'
