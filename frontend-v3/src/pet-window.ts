/**
 * 桌宠悬浮窗入口（与 src/main.ts 平行的**单文件入口**，不是新增顶层目录 —— AGENTS §11 白名单合规）
 * ----------------------------------------------------------------------------
 * 不引 pinia / router / http-client：宠物窗只与主进程通 IPC，不访问后端接口。
 * 只 import 两个 CSS（红线 11）：
 *   · pet-avatar.css  —— 三态动效单一真源（主入口也引）
 *   · pet-window.css  —— 桌宠窗专用：--pw-* 局部令牌 + 悬浮窗样式（不加载 tokens.css）
 */
import { createApp } from 'vue'
import PetWindowApp from './components/pet/PetWindowApp.vue'
import '../assets/pet-avatar.css'
import '../assets/pet-window.css'

createApp(PetWindowApp).mount('#app')
