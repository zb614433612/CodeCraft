<!--
  新手引导页（安装完成后第一次启动展示一次）
  ----------------------------------------------------------------------------
  布局：独立全屏，不套 AppShell（和登录页一样是路由守卫的落地页）。
  路由：/welcome，由 router 守卫在「待引导」时强制进入；看完（或跳过）后跳登录页 / 聊天页。

  四步：欢迎 → 功能速览 → 个性化（先过场预览、再揭幕设置页）→ 完成

  维护提示：
    · 样式在 assets/onboarding.css，颜色全部来自 tokens.css 的变量，随主题自动变；
    · 交互全在 composables/useOnboardingGuide.ts（DOM 驱动，原因见那个文件头部说明）；
    · 第 2 步的 6 张功能卡片必须是 .ob-flow 的直接子元素且顺序固定 ——
      onboarding.css 用 .ob-item:nth-child(1..6) 固定了每块在舞台里的位置；
    · 主题 / 字体清单只从 utils/themes.ts 与 utils/fonts.ts 读，不在这里另写一份。
-->
<template>
  <div ref="rootEl" class="ob-root">
    <!-- 图标符号表（本页专用：AppShell 的 AppIcons 不在这个路由里渲染） -->
    <svg width="0" height="0" style="position: absolute" aria-hidden="true" focusable="false">
      <symbol id="i-chat" viewBox="0 0 24 24"><path d="M21 11.5a8 8 0 0 1-8 8H7l-4 3v-7a8 8 0 0 1 8-8h2a8 8 0 0 1 8 4z" /></symbol>
      <symbol id="i-agent" viewBox="0 0 24 24"><rect x="4" y="8" width="16" height="12" rx="3" /><path d="M12 8V4M9 14h.01M15 14h.01" /></symbol>
      <symbol id="i-bolt" viewBox="0 0 24 24"><path d="M13 2L4 14h6l-1 8 9-12h-6l1-8z" /></symbol>
      <symbol id="i-term" viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="16" rx="2" /><path d="M7 9l3 3-3 3M13 15h4" /></symbol>
      <symbol id="i-plug" viewBox="0 0 24 24"><path d="M9 3v4M15 3v4M7 7h10v4a5 5 0 0 1-10 0V7zM12 16v5" /></symbol>
      <symbol id="i-brush" viewBox="0 0 24 24"><path d="M4 20l4-1 10-10a2.5 2.5 0 0 0-3.5-3.5L4.5 15.5 4 20z" /></symbol>
      <symbol id="i-type" viewBox="0 0 24 24"><path d="M4 7V5h16v2M12 5v14M9 19h6" /></symbol>
      <symbol id="i-spark" viewBox="0 0 24 24"><path d="M12 3l1.8 4.7L18.5 9.5l-4.7 1.8L12 16l-1.8-4.7L5.5 9.5l4.7-1.8zM18 15l.8 2.2L21 18l-2.2.8L18 21l-.8-2.2L15 18l2.2-.8z" /></symbol>
      <symbol id="i-shield" viewBox="0 0 24 24"><path d="M12 3l7 3v6c0 4.5-3 8-7 9-4-1-7-4.5-7-9V6l7-3z" /><path d="M9.5 12.5l1.8 1.8L15 10.5" /></symbol>
      <symbol id="i-check" viewBox="0 0 24 24"><path d="M20 6L9 17l-5-5" /></symbol>
      <symbol id="i-arrow" viewBox="0 0 24 24"><path d="M5 12h14M13 6l6 6-6 6" /></symbol>
      <symbol id="i-sun" viewBox="0 0 24 24"><circle cx="12" cy="12" r="4" /><path d="M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5L19 19M19 5l-1.5 1.5M6.5 17.5L5 19" /></symbol>
      <symbol id="i-moon" viewBox="0 0 24 24"><path d="M21 13A9 9 0 1 1 11 3a7 7 0 0 0 10 10z" /></symbol>
      <symbol id="i-monitor" viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="13" rx="2" /><path d="M8 21h8M12 17v4" /></symbol>
      <symbol id="i-db" viewBox="0 0 24 24"><ellipse cx="12" cy="6" rx="8" ry="3" /><path d="M4 6v12c0 1.7 3.6 3 8 3s8-1.3 8-3V6" /><path d="M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3" /></symbol>
      <symbol id="i-book" viewBox="0 0 24 24"><path d="M4 5a2 2 0 0 1 2-2h13v16H6a2 2 0 0 0-2 2V5z" /><path d="M6 17h13" /></symbol>
      <symbol id="i-clock" viewBox="0 0 24 24"><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></symbol>
      <!-- 返工轮新增 6 个（A1 / A1s / A2 / O3 面板用；02 §4.1） -->
      <symbol id="i-lock" viewBox="0 0 24 24"><rect x="5" y="11" width="14" height="9" rx="2" /><path d="M8 11V8a4 4 0 0 1 8 0v3" /></symbol>
      <symbol id="i-image" viewBox="0 0 24 24"><rect x="3" y="5" width="18" height="14" rx="2" /><path d="M3 16l5-4 4 3 3-2 6 5" /><circle cx="9" cy="10" r="1.4" /></symbol>
      <symbol id="i-eye" viewBox="0 0 24 24"><path d="M2 12s3.6-6 10-6 10 6 10 6-3.6 6-10 6-10-6-10-6z" /><circle cx="12" cy="12" r="2.6" /></symbol>
      <symbol id="i-eye-off" viewBox="0 0 24 24"><path d="M2 12s3.6-6 10-6c1.6 0 3 .3 4.2.8M22 12s-3.6 6-10 6c-1.6 0-3-.3-4.2-.8" /><path d="M4 4l16 16" /></symbol>
      <symbol id="i-plus" viewBox="0 0 24 24"><path d="M12 5v14M5 12h14" /></symbol>
      <symbol id="i-trash" viewBox="0 0 24 24"><path d="M4 7h16M9 7V5h6v2M6 7l1 13h10l1-13" /></symbol>
    </svg>

    <div id="progress" class="ob-progress" aria-hidden="true"></div>

    <div class="ob-bg" aria-hidden="true">
      <span class="ob-orb ob-orb--a"></span>
      <span class="ob-orb ob-orb--b"></span>
      <span class="ob-orb ob-orb--c"></span>
      <span class="ob-bg__grid"></span>
    </div>

    <div class="ob-page">
      <header class="ob-header">
        <div class="ob-header__in">
          <div class="ob-brand">
            <span class="ob-brand__logo">C</span>
            <span class="ob-brand__name">CodeCraft</span>
            <span class="ob-brand__tag">新手引导</span>
          </div>
          <!-- 顶部步骤条已删（01 F4-1 / H5）；「跳过引导」保留原样（H1）：
               永远可点（不禁用、不改外观），未就绪时点击 = 跳到阻塞点（A1 账号设置 / A2 模型配置），
               见 useOnboardingGuide.skipReadiness；只在 title 里放不可见的原因 -->
          <button id="skipBtn" class="ob-skip" type="button">跳过引导</button>
        </div>
      </header>

      <main class="ob-main">
        <!-- ============ 第 1 步：欢迎（LOGO → 标题幕布擦开 → 一行小字） ============ -->
        <section class="ob-slide is-active" data-step="0" aria-label="欢迎">
          <div class="ob-slide__in">
            <div class="ob-oobe">
              <div class="ob-oobe__logo" data-st="0">
                <span class="ob-ring"></span>
                <span class="ob-ring"></span>
                <span class="ob-oobe__mark">C</span>
              </div>
              <h1 class="ob-oobe__title ob-oobe__title--welcome" data-st="1">欢迎使用 CodeCraft</h1>
              <p class="ob-oobe__sub" data-st="2">本地运行的 AI 编程工作台</p>
            </div>
          </div>
        </section>

        <!-- ============ 第 2 步：功能速览（6 块拼图舞台，顺序与 CSS nth-child 一一对应） ============ -->
        <section class="ob-slide" data-step="1" aria-label="功能介绍">
          <div class="ob-slide__in">
            <header class="ob-sec-head ob-anim" style="--i: 0">
              <h2>功能速览</h2>
            </header>

            <div id="flow" class="ob-flow">
              <!-- 功能 1：智能对话 -->
              <article class="ob-item" data-item="0">
                <div class="ob-item__head">
                  <span class="ob-item__ico"><svg class="ob-icon"><use href="#i-chat"></use></svg></span>
                  <div class="ob-item__t"><b>智能对话</b><small>多模型切换 · 深度思考 · 成本透明</small></div>
                  <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
                  <span class="ob-item__ok"><svg class="ob-icon"><use href="#i-check"></use></svg></span>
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
                  <span class="ob-item__ico"><svg class="ob-icon"><use href="#i-agent"></use></svg></span>
                  <div class="ob-item__t"><b>智能体 · 技能 · 任务</b><small>并行拆活 · 定时触发</small></div>
                  <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
                  <span class="ob-item__ok"><svg class="ob-icon"><use href="#i-check"></use></svg></span>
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
                  <span class="ob-item__ico"><svg class="ob-icon"><use href="#i-term"></use></svg></span>
                  <div class="ob-item__t"><b>编辑器 · 终端 · Git</b><small>改码 · 跑命令 · 看差异提提交</small></div>
                  <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
                  <span class="ob-item__ok"><svg class="ob-icon"><use href="#i-check"></use></svg></span>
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
                  <span class="ob-item__ico"><svg class="ob-icon"><use href="#i-plug"></use></svg></span>
                  <div class="ob-item__t"><b>MCP · 知识库 · 数据库</b><small>工具 · 资料 · 数据都接进来</small></div>
                  <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
                  <span class="ob-item__ok"><svg class="ob-icon"><use href="#i-check"></use></svg></span>
                </div>
                <div class="ob-item__demo">
                  <div class="ob-item__demo-in">
                    <div class="ob-demo__body">
                      <div class="ob-link ob-seq" style="--d: 0.2s">
                        <span class="ob-link__ico"><svg class="ob-icon"><use href="#i-plug"></use></svg></span>
                        <span class="ob-link__t"><b>MCP 工具</b><small>浏览器、文件系统与自定义工具</small></span>
                        <span class="ob-link__st">已连接</span>
                      </div>
                      <div class="ob-link ob-seq" style="--d: 0.45s">
                        <span class="ob-link__ico"><svg class="ob-icon"><use href="#i-db"></use></svg></span>
                        <span class="ob-link__t"><b>数据库</b><small>查表结构、查数据、验结果</small></span>
                        <span class="ob-link__st">已连接</span>
                      </div>
                      <div class="ob-link ob-seq" style="--d: 0.7s">
                        <span class="ob-link__ico"><svg class="ob-icon"><use href="#i-book"></use></svg></span>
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
                  <span class="ob-item__ico"><svg class="ob-icon"><use href="#i-brush"></use></svg></span>
                  <div class="ob-item__t"><b>好用的工作台</b><small>分屏 · 19 套皮肤 · 13 种字体</small></div>
                  <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
                  <span class="ob-item__ok"><svg class="ob-icon"><use href="#i-check"></use></svg></span>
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
                      <span>多标签分屏</span><span>19 套皮肤 · <b>13 种字体</b></span><span>背景图</span>
                    </div>
                  </div>
                </div>
              </article>

              <!-- 功能 6：定时任务 -->
              <article class="ob-item" data-item="5">
                <div class="ob-item__head">
                  <span class="ob-item__ico"><svg class="ob-icon"><use href="#i-clock"></use></svg></span>
                  <div class="ob-item__t"><b>定时任务</b><small>到点自动跑 · 结果写进会话</small></div>
                  <span class="ob-item__live"><i class="ob-pulse"></i>演示中</span>
                  <span class="ob-item__ok"><svg class="ob-icon"><use href="#i-check"></use></svg></span>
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
        </section>

        <!-- ============ 新增：A1 账号设置 / A1s 管理员登录 / A2 LLM 配置（data-step 只用标识） ============ -->
        <section class="ob-slide" data-step="a1" aria-label="账号设置">
          <OnboardingAccountStep />
        </section>

        <section class="ob-slide" data-step="a1s" aria-label="管理员登录">
          <OnboardingLoginStep variant="step" />
        </section>

        <section class="ob-slide" data-step="a2" aria-label="模型配置">
          <OnboardingModelStep />
        </section>

        <!-- ============ 第 3 步：个性化（先进过场预览，再揭幕设置页） ============ -->
        <section class="ob-slide" data-step="2" aria-label="个性化设置">
          <div class="ob-slide__in">
            <header class="ob-sec-head">
              <h2 class="ob-anim" style="--i: 0">个性化</h2>
            </header>
            <div class="ob-prefs">
              <section class="ob-panel ob-panel--theme ob-anim" style="--i: 1">
                <div class="ob-panel__head">
                  <div class="ob-panel__t">
                    <span class="ob-ico-tile"><svg class="ob-icon"><use href="#i-brush"></use></svg></span>
                    <div>
                      <h3>主题</h3>
                      <small>当前：<b id="themeCur">跟随系统</b></small>
                    </div>
                  </div>
                  <!-- 浅色 / 深色 / 跟随系统（useOnboardingGuide.buildThemeControls 填充） -->
                  <div id="basicThemes" class="ob-basic"></div>
                </div>
                <!-- 19 套皮肤分组（useOnboardingGuide.buildThemeControls 填充） -->
                <div id="skinGroups" class="ob-skins"></div>
              </section>

              <section class="ob-panel ob-panel--font ob-anim" style="--i: 5">
                <div class="ob-panel__head">
                  <div class="ob-panel__t">
                    <span class="ob-ico-tile"><svg class="ob-icon"><use href="#i-type"></use></svg></span>
                    <div>
                      <h3>字体</h3>
                      <small>当前：<b id="fontCur">默认</b></small>
                    </div>
                  </div>
                </div>
                <!-- 6 套系统字体（useOnboardingGuide.buildFontControls 填充） -->
                <div id="fontList" class="ob-fonts ob-anim" style="--i: 6"></div>
                <div class="ob-preview ob-anim" style="--i: 7">
                  <span class="ob-preview__tag">实时预览</span>
                  <p class="ob-preview__text">把想法敲成现实。<br />The quick brown fox · 0123456789</p>
                </div>
                <p class="ob-panel__note ob-anim" style="--i: 8">另有 7 套开源字体随应用内置</p>
              </section>
            </div>

            <!-- 背景图面板（返工轮新增，旁挂）：在 ob-prefs 之后、#reel 之前，不进过场 -->
            <OnboardingBgPanel />

            <!-- 过场预览对话框：独立于设置页，过场放完才揭幕设置页 -->
            <div id="reel" class="ob-reel" aria-hidden="true">
              <div class="ob-reel__win">
                <div class="ob-reel__bar">
                  <span class="ob-dots"><i></i><i></i><i></i></span>
                  <span class="ob-reel__name">CodeCraft — 预览</span>
                  <em class="ob-reel__tag">主题预览</em>
                  <span class="ob-reel__skip">点击跳过</span>
                </div>
                <div class="ob-reel__body">
                  <aside class="ob-reel__side">
                    <span class="is-on"><svg class="ob-icon"><use href="#i-chat"></use></svg></span>
                    <span><svg class="ob-icon"><use href="#i-agent"></use></svg></span>
                    <span><svg class="ob-icon"><use href="#i-term"></use></svg></span>
                    <span><svg class="ob-icon"><use href="#i-brush"></use></svg></span>
                  </aside>
                  <div class="ob-reel__main">
                    <p id="reelPoem" class="ob-reel__poem"></p>
                    <p class="ob-reel__msg">帮我给登录页补上主题切换动画～</p>
                    <div class="ob-reel__code">
                      <div><span class="ob-c-key">document</span>.documentElement.dataset.<span class="ob-c-prop">theme</span> = <span class="ob-c-str">'paper'</span></div>
                      <div><span class="ob-c-key">setFont</span>(<span class="ob-c-str">'kai'</span>)</div>
                    </div>
                    <div class="ob-reel__chips">
                      <span>主题 <b id="reelThemeTxt">跟随系统</b></span>
                      <span>字体 <b id="reelFontTxt">默认</b></span>
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- ============ 第 4 步：完成 ============ -->
        <section class="ob-slide" data-step="3" aria-label="完成">
          <div class="ob-slide__in">
            <div class="ob-done">
              <div class="ob-done__ring ob-anim" style="--i: 0"><svg class="ob-icon"><use href="#i-check"></use></svg></div>
              <h2 class="ob-anim ob-wipe" style="--i: 1">一切就绪</h2>
              <p class="ob-lead ob-anim" style="--i: 2">偏好已记在这台电脑上，随时可在「外观设置」里改。</p>
              <div class="ob-sum ob-anim" style="--i: 3">
                <button class="ob-sum__item" type="button" data-go="2"><span>主题</span><b id="doneTheme">跟随系统</b></button>
                <button class="ob-sum__item" type="button" data-go="2"><span>字体</span><b id="doneFont">默认</b></button>
              </div>
              <div class="ob-anim" style="--i: 4">
                <button id="launchBtn" class="ob-btn ob-btn--primary ob-btn--xl" type="button">
                  进入 CodeCraft<svg class="ob-icon"><use href="#i-arrow"></use></svg>
                </button>
              </div>
              <p class="ob-done__tip ob-anim" style="--i: 5">下一步：登录后即可开始你的第一个对话</p>
            </div>
          </div>
        </section>
      </main>

      <footer class="ob-footer">
        <div class="ob-footer__in">
          <div class="ob-hint"><kbd>←</kbd><kbd>→</kbd> 切换步骤<i class="ob-hint__sep"></i><kbd>Enter</kbd> 下一步</div>
          <div class="ob-footer__btns">
            <button id="prevBtn" class="ob-btn ob-btn--ghost" type="button">上一步</button>
            <button id="nextBtn" class="ob-btn ob-btn--primary" type="button">
              <span id="nextLabel">开始探索</span><svg class="ob-icon"><use href="#i-arrow"></use></svg>
            </button>
          </div>
        </div>
      </footer>
    </div>

    <!-- ST-9 就地阻塞卡（BUG-11）：blockerVisible = blocked && pending。浮在页脚上方，
         不遮主题/字体等其它控件（只包住被阻塞的那次提交的重登 + 重放） -->
    <div v-if="blockerVisible" class="ob-blocker-dock">
      <OnboardingLoginStep variant="blocker" />
    </div>

    <canvas id="confetti" aria-hidden="true"></canvas>
  </div>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useOnboardingGuide } from '../composables/useOnboardingGuide'
import { useOnboardingSession } from '../composables/useOnboardingSession'
import OnboardingAccountStep from '../components/onboarding/OnboardingAccountStep.vue'
import OnboardingLoginStep from '../components/onboarding/OnboardingLoginStep.vue'
import OnboardingModelStep from '../components/onboarding/OnboardingModelStep.vue'
import OnboardingBgPanel from '../components/onboarding/OnboardingBgPanel.vue'
import '../../assets/onboarding.css'
import '../../assets/onboarding-v2.css'

const rootEl = ref<HTMLElement | null>(null)
useOnboardingGuide(rootEl)

// ST-9 就地阻塞卡渲染点（BUG-11）：401 被接管后 blocked && pending → 弹卡；
// 登录成功后重放一次被阻塞的提交（不重算快照、不重置落点）；刷新后 pending 不在 → 回落 A1s 步骤
const { blockerVisible } = useOnboardingSession()
</script>
