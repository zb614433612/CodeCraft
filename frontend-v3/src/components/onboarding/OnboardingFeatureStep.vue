<!--
  S2 · 功能速览（6 张卡片：标题行 + 演示块 + 底部 meta）
  ----------------------------------------------------------------------------
  ⚠️ 结构约束（旧 onboarding.css 依赖，不要改）：
    · 6 张卡片必须是 `.ob-flow` 的**直接子元素**且顺序固定 ——
      `assets/onboarding.css` 用 `.ob-item:nth-child(1..6)` 固定每块在舞台里的位置；
    · 动画全部由 CSS（`ob-seq --d` 延迟序列）驱动，**不需要 JS**；
    · 图标一律用页面级的本地 symbol（`obi-*`）：本路由不渲染 AppShell 的全局 sprite。
  （按 PM 偏差裁定 D8：偏差 1 已恢复为旧版 6 卡演示，样式全部复用 onboarding.css 既有类。）
-->
<template>
  <div class="ob-slide__in">
    <header class="ob-sec-head">
      <h2>功能速览</h2>
    </header>

    <div id="flow" class="ob-flow">
      <!-- 功能 1：智能对话 -->
      <article class="ob-item" data-item="0">
        <div class="ob-item__head">
          <span class="ob-item__ico"><svg class="ob-icon"><use href="#obi-chat" /></svg></span>
          <div class="ob-item__t"><b>智能对话</b><small>多模型切换 · 深度思考 · 成本透明</small></div>
          <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
          <span class="ob-item__ok"><svg class="ob-icon"><use href="#obi-check" /></svg></span>
        </div>
        <div class="ob-item__demo">
          <div class="ob-item__demo-in">
            <div class="ob-demo__body">
              <div class="ob-dmsg ob-dmsg--user ob-seq" style="--d: 0.2s">帮我给登录页补上主题切换动画～</div>
              <div class="ob-dmsg ob-dmsg--ai ob-seq" style="--d: 0.8s">
                <div class="ob-dmsg__who">
                  <span class="ob-avatar">C</span>CodeCraft
                  <span class="ob-think"><i class="ob-typing"><b></b><b></b><b></b></i>深度思考中</span>
                </div>
                <p>先看现有的切换逻辑，再把主题和字体一起接上：</p>
                <div class="ob-code">
                  <div class="ob-seq" style="--d: 1.15s"><span class="ob-c-key">document</span>.documentElement.dataset.<span class="ob-c-prop">theme</span> = <span class="ob-c-str">'dark'</span></div>
                  <div class="ob-seq" style="--d: 1.4s"><span class="ob-c-key">setFont</span>(<span class="ob-c-str">'wenkai'</span>)<i class="ob-c-cur"></i></div>
                </div>
              </div>
            </div>
            <div class="ob-demo__meta ob-seq" style="--d: 1.75s">
              <span>模型 <b>可随时切换</b></span><span>上下文 12.4k tokens</span><span>本次花费 <b>¥0.03</b></span>
            </div>
          </div>
        </div>
      </article>

      <!-- 功能 2：智能体 · 技能 · 任务 -->
      <article class="ob-item" data-item="1">
        <div class="ob-item__head">
          <span class="ob-item__ico"><svg class="ob-icon"><use href="#obi-agent" /></svg></span>
          <div class="ob-item__t"><b>智能体 · 技能 · 任务</b><small>并行拆活 · 定时触发</small></div>
          <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
          <span class="ob-item__ok"><svg class="ob-icon"><use href="#obi-check" /></svg></span>
        </div>
        <div class="ob-item__demo">
          <div class="ob-item__demo-in">
            <div class="ob-demo__body">
              <div class="ob-task ob-seq" style="--d: 0.2s">
                <span class="ob-task__t">① 探索代码结构</span>
                <span class="ob-bar"><i style="--d: 0.3s"></i></span>
                <span class="ob-task__ok">✓</span>
              </div>
              <div class="ob-task ob-seq" style="--d: 0.5s">
                <span class="ob-task__t">② 修改主题与字体逻辑</span>
                <span class="ob-bar"><i style="--d: 0.6s"></i></span>
                <span class="ob-task__ok">✓</span>
              </div>
              <div class="ob-task ob-seq" style="--d: 0.8s">
                <span class="ob-task__t">③ 跑测试与构建</span>
                <span class="ob-bar"><i style="--d: 0.9s"></i></span>
                <span class="ob-task__ok">✓</span>
              </div>
            </div>
            <div class="ob-demo__meta ob-seq" style="--d: 1.5s">
              <span>子智能体 <b>并行执行</b></span><span>重复的活也能设成 <b>定时任务</b></span>
            </div>
          </div>
        </div>
      </article>

      <!-- 功能 3：编辑器 · 终端 · Git -->
      <article class="ob-item" data-item="2">
        <div class="ob-item__head">
          <span class="ob-item__ico"><svg class="ob-icon"><use href="#obi-term" /></svg></span>
          <div class="ob-item__t"><b>编辑器 · 终端 · Git</b><small>改码 · 跑命令 · 看差异提提交</small></div>
          <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
          <span class="ob-item__ok"><svg class="ob-icon"><use href="#obi-check" /></svg></span>
        </div>
        <div class="ob-item__demo">
          <div class="ob-item__demo-in">
            <div class="ob-demo__body">
              <div class="ob-code ob-code--demo">
                <div class="ob-seq" style="--d: 0.2s"><span class="ob-c-key">const</span> theme = <span class="ob-c-str">'paper'</span></div>
                <div class="ob-seq" style="--d: 0.45s"><span class="ob-c-del">- document.documentElement.dataset.theme = 'light'</span></div>
                <div class="ob-seq" style="--d: 0.7s"><span class="ob-c-add">+ root.dataset.theme = resolveBase(theme)</span></div>
                <div class="ob-seq" style="--d: 0.95s"><span class="ob-c-add">+ root.dataset.skin = 'paper'</span></div>
              </div>
              <div class="ob-term ob-seq" style="--d: 1.15s">
                <span class="ob-term__p">$</span><span>npm run build</span>
                <span class="ob-term__ok ob-seq" style="--d: 1.5s">✓ built in 2.1s</span>
              </div>
            </div>
            <div class="ob-demo__meta ob-seq" style="--d: 1.75s">
              <span>git diff · <b>3 处修改</b></span><span>编辑器、终端就在聊天旁边</span>
            </div>
          </div>
        </div>
      </article>

      <!-- 功能 4：MCP · 知识库 · 数据库 -->
      <article class="ob-item" data-item="3">
        <div class="ob-item__head">
          <span class="ob-item__ico"><svg class="ob-icon"><use href="#obi-plug" /></svg></span>
          <div class="ob-item__t"><b>MCP · 知识库 · 数据库</b><small>工具 · 资料 · 数据都接进来</small></div>
          <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
          <span class="ob-item__ok"><svg class="ob-icon"><use href="#obi-check" /></svg></span>
        </div>
        <div class="ob-item__demo">
          <div class="ob-item__demo-in">
            <div class="ob-demo__body">
              <div class="ob-link ob-seq" style="--d: 0.2s">
                <span class="ob-link__ico"><svg class="ob-icon"><use href="#obi-plug" /></svg></span>
                <span class="ob-link__t"><b>MCP 工具</b><small>浏览器、文件系统与自定义工具</small></span>
                <span class="ob-link__st">已连接</span>
              </div>
              <div class="ob-link ob-seq" style="--d: 0.45s">
                <span class="ob-link__ico"><svg class="ob-icon"><use href="#obi-db" /></svg></span>
                <span class="ob-link__t"><b>数据库</b><small>查表结构、查数据、验结果</small></span>
                <span class="ob-link__st">已连接</span>
              </div>
              <div class="ob-link ob-seq" style="--d: 0.7s">
                <span class="ob-link__ico"><svg class="ob-icon"><use href="#obi-book" /></svg></span>
                <span class="ob-link__t"><b>知识库</b><small>项目文档与资料，随问随查</small></span>
                <span class="ob-link__st">已连接</span>
              </div>
            </div>
            <div class="ob-demo__meta ob-seq" style="--d: 1.3s">
              <span>把工具、资料、数据接进来，<b>AI 就能用你的家底干活</b></span>
            </div>
          </div>
        </div>
      </article>

      <!-- 功能 5：好用的工作台 -->
      <article class="ob-item" data-item="4">
        <div class="ob-item__head">
          <span class="ob-item__ico"><svg class="ob-icon"><use href="#obi-brush" /></svg></span>
          <div class="ob-item__t"><b>好用的工作台</b><small>分屏 · 多套皮肤 · 多种字体</small></div>
          <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
          <span class="ob-item__ok"><svg class="ob-icon"><use href="#obi-check" /></svg></span>
        </div>
        <div class="ob-item__demo">
          <div class="ob-item__demo-in">
            <div class="ob-demo__body ob-demo__look">
              <div class="ob-mini ob-seq" style="--d: 0.2s">
                <span class="ob-mini__side"><i></i><i></i><i></i></span>
                <span class="ob-mini__main"><i></i><i></i><i></i></span>
                <span class="ob-mini__pane"><i></i><i></i></span>
              </div>
              <div class="ob-swatches ob-seq" style="--d: 0.45s">
                <i style="background: linear-gradient(135deg, #f4efe3, #a0522d)"></i>
                <i style="background: linear-gradient(135deg, #0b1220, #35e0be)"></i>
                <i style="background: linear-gradient(135deg, #0a0a14, #ff2d95)"></i>
                <i style="background: linear-gradient(135deg, #f7f9f0, #5e8434)"></i>
                <i style="background: linear-gradient(135deg, #14101f, #a78bfa)"></i>
                <span class="ob-swatch-pick"></span>
              </div>
              <div class="ob-fonts-demo ob-seq" style="--d: 0.75s">
                <span style="font-family: 'KaiTi', '楷体', serif">楷体</span>
                <span style="font-family: 'SimSun', '宋体', serif">宋体</span>
                <span style="font-family: 'LiSu', '隶书', serif">隶书</span>
                <span style="font-family: 'YouYuan', '幼圆', sans-serif">幼圆</span>
              </div>
            </div>
            <div class="ob-demo__meta ob-seq" style="--d: 1.1s">
              <span>多标签分屏</span><span>多套皮肤 · <b>多种字体</b></span><span>背景图</span>
            </div>
          </div>
        </div>
      </article>

      <!-- 功能 6：定时任务 -->
      <article class="ob-item" data-item="5">
        <div class="ob-item__head">
          <span class="ob-item__ico"><svg class="ob-icon"><use href="#obi-clock" /></svg></span>
          <div class="ob-item__t"><b>定时任务</b><small>到点自动跑 · 结果写进会话</small></div>
          <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
          <span class="ob-item__ok"><svg class="ob-icon"><use href="#obi-check" /></svg></span>
        </div>
        <div class="ob-item__demo">
          <div class="ob-item__demo-in">
            <div class="ob-demo__body">
              <div class="ob-task ob-seq" style="--d: 0.2s">
                <span class="ob-task__t">① 每天 09:00 · 代码审查</span>
                <span class="ob-bar"><i style="--d: 0.3s"></i></span>
                <span class="ob-task__ok">✓</span>
              </div>
              <div class="ob-task ob-seq" style="--d: 0.5s">
                <span class="ob-task__t">② 每周一 10:00 · 跑一遍测试</span>
                <span class="ob-bar"><i style="--d: 0.6s"></i></span>
                <span class="ob-task__ok">✓</span>
              </div>
              <div class="ob-task ob-seq" style="--d: 0.8s">
                <span class="ob-task__t">③ 每小时 · 巡检服务日志</span>
                <span class="ob-bar"><i style="--d: 0.9s"></i></span>
                <span class="ob-task__ok">✓</span>
              </div>
            </div>
            <div class="ob-demo__meta ob-seq" style="--d: 1.5s">
              <span>到点自动跑</span><span>结果直接写进 <b>会话历史</b></span>
            </div>
          </div>
        </div>
      </article>
    </div>

    <p class="ob-flow__done">6 个功能全部介绍完毕 —— 点「下一步」继续</p>
  </div>
</template>

<script setup lang="ts">
// 纯展示组件：6 张卡片的演示完全由 CSS 序列动画驱动（ob-seq + --d），无需任何逻辑。
</script>
