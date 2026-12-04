# 网页抓取能力调研报告

> 调研目的：为 `web_fetch` 工具「本地抓取兜底」层的两个痛点（正文提取不准、被反爬屏蔽）寻找业界可借鉴方案。
> 性质：纯调研，不含代码改动。
> 调研时间：2026-12-04

## 一、现状与痛点定位

当前 `WebFetchTool` 的本地抓取路径：连通性预检 → 多 UA 轮换重试 → 反爬关键词识别 → Jsoup 删噪声标签 → `body.wholeText()` 取全文。

两个痛点的技术根因：

| 痛点 | 根因 |
|---|---|
| 抓取内容不对 | 正文提取退化为「去标签」：只删 script/style/nav/footer/header/aside/iframe 六个标签，正文区的推荐位、评论区、相关阅读、广告文案仍会全部混入；且输出为纯文本，丢失标题层级/列表/表格结构 |
| 被反爬屏蔽 | UA 与请求头伪装无法覆盖传输层特征。标准 HTTP 客户端的 TLS Client Hello 具有固定 JA3 指纹，反爬系统可直接判定为非浏览器流量，UA 轮换无效 |

## 二、业界主流方案

### 2.1 抓取通道分层（引擎分层）是共识

几乎所有成熟方案都不依赖单一抓取通道，而是按「成本从低到高」分层，失败自动降级：

| 方案 | 通道分层 | 反爬手段 | 输出 |
|---|---|---|---|
| **Jina Reader**（r.jina.ai） | ① CURL 引擎（curl-impersonate，无 JS）② Browser 引擎（Puppeteer headless Chrome）③ Cloudflare Browser Rendering API；Auto 模式按内容特征自动组合 | curl-impersonate 指纹 + 内置代理（ThorData / BrightData） | Markdown（默认）/ HTML / text / 截图 / JSON |
| **Firecrawl** | 隐身浏览器集群（Playwright 池）+ 代理轮换 + 反爬绕过网格 + DOM 清洗 | 自动绕过 Cloudflare / Datadome / Akamai，支持住宅代理 | Markdown / 结构化 JSON |
| **Claude Code WebFetch** | 直接抓取（浏览器 UA，手动跟随同源重定向）→ 失败降级 Jina Reader | 依赖 Jina 兜底 | Markdown 正文 |
| **Crawl4AI** | 本地 Playwright 渲染 + 浏览器上下文轮换 | 上下文轮换 | raw_markdown + fit_markdown 双版本 |

**关键设计**：Jina 的 Auto 模式先用便宜的 CURL 引擎试，判断需要 JS 渲染才升级到浏览器——不是所有页面都值得付渲染成本。

### 2.2 反爬的真正关键：TLS 指纹，而非 UA

这是本次调研最重要的发现。

- 标准 HTTP 库（Python requests/httpx、Java HttpClient/RestTemplate）产生的 TLS Client Hello 携带固定 JA3 指纹，反爬系统识别为非浏览器流量。
- `curl-impersonate` / `curl-cffi` 链接 BoringSSL（Chrome 同款 SSL 库），复刻浏览器的 JA3 哈希构成与 HTTP/2 帧顺序，并用 `impersonate` 参数选择浏览器版本档案。
- 实战数据（TheWebScrapingClub 公开记录）：
  - Akamai 目标上，httpx **静默失败**（无异常、仅超时），确认根因为 TLS 指纹不匹配；换 curl-cffi 后解决
  - 同一目标下 curl-cffi 比完整浏览器快约 **27 倍**
  - Cloudflare 保护的 Harrods.com：`scrapy-impersonate` 成功率 **100%**
  - Akamai 保护的 Gucci.com：首次尝试成功率约 **90%**
- 局限：只处理 HTTP 层，JS 执行与人机验证挑战仍需浏览器；指纹档案落后于目标检测的最新浏览器版本时会失效。

对 CodeCraft 的直接含义：**在 Java 里继续优化 UA 池和 Sec-Fetch 头，无法解决 TLS 指纹层面的识别**。当前配置里已有 6 个 UA 轮换 + client hints 配套，这一层已经做得比较细了，边际收益很低。

### 2.3 正文提取：算法之间的差距是数量级的

基准数据来自 python-readability 仓库对 181 个带标注页面（ideal.html）的横向评测：

| 引擎 | F1（全量 181 页） | F1（非 Mozilla 语料 51 页） | 秒/页 |
|---|---|---|---|
| Mozilla Readability 0.6.0 | 0.986（注：130/181 来自其自家测试集，非中立） | — | 0.136 |
| Readability 0.9 | 0.975 | **0.975** | 0.083 |
| Trafilatura 2.2.0 | 0.960 | 0.943 | **0.050** |
| Readability 0.8.4.1 | 0.929 | 0.941 | 0.077 |
| Arc90 Readability.js 1.7.1 | 0.919 | 0.942 | 0.433 |

另一组 22 个合成样本、91 个标注单元的精确度量：

| 库 | 文章召回 | boilerplate 泄漏 | 内容 token 精确率 |
|---|---|---|---|
| Mozilla Readability | 1.0000 | **0.2353** | 0.9109 |
| Trafilatura | 0.9865 | **0.0588** | 0.9411 |

结论：
- Readability 系召回极高但噪音明显更多（23.5% boilerplate 泄漏）
- Trafilatura 召回略低但干净得多（5.9% 泄漏），且速度快约 2.7 倍
- **「去标签」与「正文提取」不是同一个问题**——前者只是删若干固定标签，后者需要基于链接密度、文本密度、段落长度、块级结构等信息做内容判定

### 2.4 质量闸门：判断「抽到了空壳」比继续优化抽取更重要

Claude Code 2.1.229 的 WebFetch 在降级 Jina 前有四个触发条件：

1. 传输层失败
2. 返回 400 以上状态码（404 / 410 除外）
3. 返回二进制内容
4. **提取到的可见字符少于 300 个**

第 4 条最值得借鉴：它把「抓到了、但抓到的是空壳」判定为失败并切换通道。现代 SPA 页面首屏 HTML 往往只有容器 div + 加载脚本，当前实现里 `text.isBlank()` 为 false 就会当作成功返回，模型拿到的是无意义内容而不知情。

Claude Code WebFetch 其他值得注意的细节：
- URL 校验：仅 http/https、拒绝内嵌凭据、长度上限 2048、http 自动升级 https
- 私网校验作用于 **DNS 解析后的所有地址**（RFC1918 / loopback / link-local / CGNAT / ULA / IPv6 各种映射形式），且**每个重定向跳都重新校验**
- 重定向策略：只跟随同协议 + 同端口 + 同主机（忽略 www），最多 10 跳；**跨主机重定向直接中止并返回 REDIRECT DETECTED**，由 agent 用新地址重新调用——避免被悄悄重定向到登录页或广告页
- 响应大小上限 10 MB，30 秒超时；Jina 通道 60 秒超时
- Jina 返回体只保留 `Markdown Content:` 标记之后的文本

### 2.5 Java 生态可用的正文提取库

| 库 | 说明 | 状态 |
|---|---|---|
| **Readability4J** | Mozilla Readability.js 的 Kotlin/Java 移植，输出与 Firefox 阅读模式一致 | 活跃，Apache 2.0 |
| **Boilerpipe** | Java 原生，机器学习方法（浅层文本特征） | 老旧，多年未更新 |
| **Crux** | Snacktory 作者推荐的替代方案 | 可用 |
| **Snacktory** | 轻量正文抽取 | 有已知缺陷：charset 检测在超过 2048 字节时抛 StringIndexOutOfBounds |
| **jsoup** | HTML 解析与选择器 | 只能「去标签」，不具备正文判定能力 |
| **Boilerpy3 / Trafilatura** | Python，效果最好 | 需跨语言调用，不适合纯 Java 部署 |

### 2.6 输出格式：Markdown 是业界共识

Jina Reader、Firecrawl、Crawl4AI 默认都输出 Markdown，而非纯文本。原因：标题层级、列表、表格、代码块、链接在 Markdown 中得以保留，模型对结构的理解显著优于扁平文本。

Crawl4AI 还提供双版本输出：
- `raw_markdown`：完整转换，不做过滤
- `fit_markdown`：经 `PruningContentFilter` / BM25 过滤后的核心内容

双版本的价值在于：默认给精简版省 token，需要时还能回看全文。

## 三、方案对比总表

| 维度 | 当前实现 | 业界最佳实践 |
|---|---|---|
| 抓取通道 | 单一（RestTemplate 直连/代理） | 分层：轻量 HTTP → 指纹伪装 HTTP → 真实浏览器 → 第三方服务 |
| 反爬对抗 | UA 池 + 浏览器请求头 + 关键词识别 | TLS/JA3 指纹伪装、代理池、真实浏览器渲染 |
| 正文提取 | jsoup 删 6 类标签 + wholeText | Readability / Trafilatura 算法 |
| 质量判定 | 空内容 / 全空白 | 可视字符数阈值（300）、二进制检测、状态码分类 |
| 输出格式 | 纯文本 | Markdown（结构保留） |
| SPA 处理 | 无法识别，静默返回空壳 | 检测到内容过少 → 切换渲染通道 |
| 重定向 | 自动跟随 | 同源才跟随，跨源中止并上报 |

## 四、对 CodeCraft 的启示（按投入产出排序）

> 以下仅为方向性建议，本次不做代码改动。

**1. 换掉正文提取算法（最高性价比）**
纯本地改动，无新增外部依赖风险。`Readability4J` 是 Java/Kotlin 生态与 Mozilla Readability 对齐度最高的选择，可替代当前 `extractText()` 的「删标签 + wholeText」。预期收益：正文准确率数量级提升，噪音大幅下降。

**2. 加质量闸门（成本极低）**
在判定成功前增加「可视字符数」阈值（业界用 300 字符）。低于阈值不返回内容，而是明确告知模型「疑似空壳页面 / SPA，建议改用 browser 或 http_request」。这比返回垃圾内容更有价值——模型能据此换策略。

**3. 把 SPA 场景明确交给已有的 browser 工具**
项目已有完整的 `browser` 工具链（DOM 级操作 + 快照）。本地抓取识别出「内容过少」后，工具描述或错误提示应主动引导切换到 `browser`，形成「web_fetch 快速通道 + browser 渲染通道」的分工，避免重复造渲染能力。

**4. 输出 Markdown 而非纯文本**
保留标题层级、列表、表格、代码块。可考虑同时保留「精简版」与「完整版」两个视图（Crawl4AI 做法），默认给精简版。

**5. TLS 指纹层面（投入大，需权衡）**
Java 生态没有 curl-impersonate 的成熟绑定，自研复刻 JA3 工程量与维护成本都高。更现实的路径是：本地抓取层只承担宽松站点，强反爬站点继续依赖已有的 Jina 通道，或在未来引入第三方抓取服务（Firecrawl 等）。UA 池继续微调的边际收益已很低。

**6. 重定向策略可收紧**
当前自动跟随任意重定向，存在被引导到登录页 / 广告页后「抓取成功但内容不对」的风险。可参考 Claude Code：仅同主机跟随，跨主机中止并回传新地址。

**7. 反爬判定的补充信号**
现有「关键词 + 正文极短」双重条件方向正确。可补充的廉价信号：响应状态码分类（403/429/503 才重试）、二进制内容检测、`Retry-After` 处理（已实现）。

## 五、参考来源

- Crawl4AI 官方文档（Markdown 生成、内容过滤器、Fit Markdown）：https://docs.crawl4ai.com
- Firecrawl 抓取架构与反爬能力说明：https://firecrawldocs.com
- python-readability 仓库正文提取引擎评测（181 fixtures）：https://github.com/buriy/python-readability/blob/master/docs/quality/comparison.md
- 22 样本 91 单元精确度量（Readability vs Trafilatura）：Thunderbit 技术博客
- curl-impersonate / curl-cffi 指纹伪装原理与实战数据（TheWebScrapingClub scraping-wiki）：https://github.com/TheWebScrapingClub/scraping-wiki
- Jina Reader 实现细节（引擎分层、依赖、输出格式）：https://github.com/jina-ai/reader
- Claude Code WebFetch 实现行为（pi-web-fetch 移植说明，含降级条件与重定向策略）：https://www.npmjs.com/package/@tylerho/pi-web-fetch
- Java 正文提取库比较（Readability4J / Boilerpipe / Snacktory / Crux）：StackOverflow「A Java-based Readability-like parser」
- Java 与 Python 正文提取库评估论文（181 文件 Article Extraction Benchmark）：OSTI 2429881
