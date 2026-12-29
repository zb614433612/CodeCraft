package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.chat.support.ChatRequestFields;
import com.example.agentdeepseek.config.DeepSeekConfig;
import com.example.agentdeepseek.conversation.model.entity.CompactionRecord;
import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.conversation.model.entity.MessageRole;
import com.example.agentdeepseek.conversation.service.ConversationService;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.example.agentdeepseek.llm.support.ToolCallSequenceSanitizer;
import com.example.agentdeepseek.llm.support.VisionFallbackSupport;
import com.example.agentdeepseek.util.HistorySummaryFormat;
import com.example.agentdeepseek.util.OutboundMessageNormalizer;
import com.example.agentdeepseek.util.TokenEstimator;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 上下文压缩服务（一次性压缩 · 复用主对话请求前缀）。
 *
 * <h3>这个类只做两件事</h3>
 * <ol>
 *   <li><b>压缩</b>：把「水位线之前的旧消息」折进一条<b>摘要</b>，然后把水位线往前推。
 *       压缩<b>只调用一次</b> LLM：请求体直接复用主对话那份请求体（system + tools + 全部历史），
 *       只在最后补一句压缩指令 —— 前缀逐 token 与主对话一致，因此<span>整段命中上下文缓存</span>。</li>
 *   <li><b>重建</b>：{@link #applyCompactionRecords} 把 {@code id <= 水位线} 的消息换成
 *       一条<b>普通 user 消息</b>形态的历史背景文本，其余消息原样保留。</li>
 * </ol>
 *
 * <h3>为什么必须复用主对话请求前缀（2026-12-28 重写）</h3>
 * <p>旧实现「按 15 万字符/批 + 每批带累进摘要」串行分批：11 批 = 11 次 LLM 往返，
 * 每批都要重新 prefill、每批只写 3000 字，实测一次压缩要十几分钟；而且每一批都是
 * 一个<b>全新的单条 user 请求</b>，与主对话的真实前缀毫无关系，<b>一次缓存都吃不到</b>。</p>
 * <p>新实现的关键观察：上下文缓存只认「提示词前缀」（system + tools + messages 的 token 序列），
 * 与 temperature / max_tokens / thinking 参数无关。因此只要把主对话发生过的那份请求体
 * 原样拿来、只在尾巴补一句「把上面的对话整理成摘要，不超过 N token」，
 * 公共前缀 = 主对话整个 prompt → 命中率接近 100%。输出也从「11 批各写一份」
 * 变成「只写一份摘要」，两次叠加把耗时从十几分钟压到几十秒。</p>
 *
 * <h3>硬性约束（改这段代码前必读）</h3>
 * <ul>
 *   <li><b>只允许一次性</b>：禁止再拆批（拆批 = 前缀断掉 = 60 万 token 无缓存输入，费用爆炸）。</li>
 *   <li><b>请求体的发送前收敛必须与主对话逐字节一致</b>：去 {@code _} 内部字段 →
 *       {@link OutboundMessageNormalizer#reorder} → {@link ToolCallSequenceSanitizer} →
 *       {@code ensureReasoningContent}，顺序不许调换。</li>
 *   <li><b>失败就是重试 3 次然后报错</b>：不降级、不拆批（见 {@link #COMPACT_ATTEMPTS}）。</li>
 *   <li><b>本轮永不被压</b>：压缩上界仍是「倒数第 {@code protectRounds} 条 user 消息的 id」。</li>
 *   <li><b>刚压完不重复压</b>：水位线之后至少再积累 {@link #COMPACT_COOLDOWN_CHARS} 字符才允许下一次压缩。</li>
 *   <li><b>全部成功才落库</b>：摘要不落地、水位线不动、下次重新来（零副作用）。</li>
 * </ul>
 */
@Slf4j
@Service
public class CompactionService {

    /**
     * 异步预压缩触发阈值（占 max-context-tokens 的比例）。
     *
     * <p><b>取 0.60</b>：尽量少压缩——每次压缩都会改变前缀，让下一次请求全量未命中
     * （命中 0.02 vs 未命中 1.0 元/百万）。60% 触发 + 40 万字符冷却，
     * 相当于「大约每涨 17 万 token 压一次」，不会频繁扰动缓存。</p>
     */
    private static final double ASYNC_PRECOMPRESS_THRESHOLD = 0.60;

    /**
     * 压缩冷却：水位线之后累计新增的<b>文本字符量</b>达到此值，才允许下一次压缩。
     *
     * <p>压缩必然改变上下文前缀 → 一次性全量未命中（命中 0.02 vs 未命中 1.0 元/百万，约 50 倍）。
     * 压缩只有在「之后还能跑一阵」时才划算，所以要冷却。</p>
     *
     * <p><b>为什么按字符而不是按轮数</b>：一轮工具循环可能只有几条消息，也可能上百条。
     * 按轮数冷却在「大轮次会话」里会让上下文在冷却期内暴涨到窗口上限；
     * 按字符量则与真实上下文增长线性对应。</p>
     */
    private static final long COMPACT_COOLDOWN_CHARS = 400_000L;

    /**
     * 单次压缩的「最小收益」下限（字符）。实际阈值 =
     * {@code max(本值, 生效上限 × 5% 折算字符)}。
     *
     * <p>压缩上界是「倒数第 protectRounds 条 user」，它会随用户每次新提问向前移动。
     * 若不做收益判断，只要上下文仍在阈值附近，用户每发一句就会「压掉刚空出来的一小段」，
     * 改前缀的成本远大于省下的 token。</p>
     */
    private static final long MIN_PENDING_CHARS_FLOOR = 30_000L;

    /**
     * 摘要正文的体积上限（字符）。
     *
     * <p>硬上限兜底：模型长度不可控，摘要一旦滚大，会原样拼进下一次请求并顶到窗口上限。
     * 超过本上限时截断、只保留「较晚发生的事实」。</p>
     */
    private static final int MAX_SUMMARY_CHARS = 30_000;

    /** 连续压缩失败达到该次数后进入熔断，避免每次请求都白等一次 LLM 超时 */
    private static final int MAX_CONSECUTIVE_FAILURES = 3;

    /** 压缩失败熔断时长（毫秒）：熔断期内视为「刚压缩过」，直接跳过压缩 */
    private static final long FAILURE_CIRCUIT_MILLIS = 10 * 60 * 1000L;

    /**
     * 一次压缩的失败重试次数（不含首次尝试）。
     *
     * <p><b>为什么是 3 次而不是「拆批降级」</b>：拆批会让前缀缓存全部失效
     * （每批都是一份独立的新 prompt，60 万 token 无缓存输入 —— 费用与耗时都会爆炸），
     * 且旧的「劈半重试」已被验证效果不行。慢 Provider 上的偶发超时/限流用重试消化即可：
     * 同一份请求体重发，前缀缓存还在，成本几乎不变。</p>
     */
    private static final int COMPACT_RETRIES = 3;

    /** 总尝试次数 = 首次 1 次 + 重试 {@link #COMPACT_RETRIES} 次 */
    private static final int COMPACT_ATTEMPTS = COMPACT_RETRIES + 1;

    /** 重试前的等待（毫秒）：第 n 次重试前等 {@code RETRY_BACKOFF[n-1]}；遇到限流时给服务端一点喘息 */
    private static final long[] COMPACT_RETRY_BACKOFF_MILLIS = {1_500L, 3_000L, 6_000L};

    /** 记住「最近一次主对话请求体快照」的会话数上限（手动压缩用它复用前缀，LRU 淘汰） */
    private static final int MAX_REMEMBERED_TEMPLATES = 64;

    /** 历史摘要的降权前缀（摘要以 role=user 注入，见 {@link HistorySummaryFormat}） */
    private static final String HISTORY_SUMMARY_PREFIX = HistorySummaryFormat.PREFIX;

    private static final String HISTORY_SUMMARY_SUFFIX = HistorySummaryFormat.SUFFIX;

    private final DeepSeekConfig deepSeekConfig;
    /** 会话域门面（跨域只调门面，不碰他域 mapper） */
    private final ConversationService conversationService;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final LLMClientManager llmClientManager;

    /** 显式事务模板：只用于「新摘要插入 + 旧记录废弃」两步的原子落库 */
    private final TransactionTemplate transactionTemplate;

    /**
     * 预压缩执行器（最多 3 个并发压缩，排队上限 32）。
     *
     * <p>有界队列：超出容量会明确拒绝，由提交侧负责释放会话锁（见 {@link #asyncPrecompress} 的 catch）。</p>
     */
    private final ExecutorService precompressExecutor = new ThreadPoolExecutor(
            3, 3, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(32),
            r -> {
                Thread t = new Thread(r, "compaction-precompress-");
                t.setDaemon(true);
                return t;
            },
            new ThreadPoolExecutor.AbortPolicy()
    );

    /** 会话是否正在压缩中（防止同一会话并发压缩） */
    private final Set<Long> precompressingConversations = ConcurrentHashMap.newKeySet();

    /** 会话 → 压缩开始时间戳（毫秒）：供前端轮询「异步压缩是否仍在进行」 */
    private final Map<Long, Long> compactingStartedAt = new ConcurrentHashMap<>();

    /** 会话 → 压缩阶段（guard = 请求前守卫 / async = 请求后异步预压缩 / manual = 手动） */
    private final Map<Long, String> compactingPhase = new ConcurrentHashMap<>();

    /** 会话 → 连续压缩失败次数（一次成功即清零） */
    private final Map<Long, Integer> consecutiveFailures = new ConcurrentHashMap<>();

    /** 会话 → 熔断截止时间戳（毫秒）；存在且未过期表示「压缩暂停」 */
    private final Map<Long, Long> failureCircuitUntil = new ConcurrentHashMap<>();

    /** 会话 → 最近一次压缩失败时间戳（毫秒），供前端「上下文」面板展示 */
    private final Map<Long, Long> lastFailureAt = new ConcurrentHashMap<>();

    /** 会话 → 最近一次压缩失败原因（一句话），供前端「上下文」面板展示 */
    private final Map<Long, String> lastFailureReason = new ConcurrentHashMap<>();

    /**
     * 会话 → 最近一次主对话请求体快照（<b>只在内存</b>）。
     *
     * <p>手动压缩（用户点「立即整理上下文」）发生在请求之外，手里没有现成的请求体；
     * 没有它就没法复用主对话前缀（→ 60 万 token 无缓存输入）。所以每次主对话请求
     * 准备完就登记一份浅快照，手动压缩时取最近这份。LRU 上限 64 个会话。</p>
     */
    private final Map<Long, Map<String, Object>> lastRequestTemplates =
            Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, Map<String, Object>> eldest) {
                    return size() > MAX_REMEMBERED_TEMPLATES;
                }
            });

    public CompactionService(DeepSeekConfig deepSeekConfig,
                             ConversationService conversationService,
                             LLMClientManager llmClientManager,
                             PlatformTransactionManager transactionManager) {
        this.deepSeekConfig = deepSeekConfig;
        this.conversationService = conversationService;
        this.llmClientManager = llmClientManager;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 初始化：自动创建压缩记录表（如果不存在）
     */
    @PostConstruct
    public void init() {
        try {
            conversationService.ensureTables();
            log.info("压缩记录表初始化完成");
        } catch (Exception e) {
            log.warn("压缩记录表初始化失败: {}", e.getMessage());
        }
    }

    /**
     * 容器关闭时收敛预压缩线程池。
     */
    @PreDestroy
    public void destroy() {
        try {
            precompressExecutor.shutdownNow();
            if (!precompressExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("预压缩线程池在 5 秒内未能完全终止，已强制放弃等待");
            }
            log.info("预压缩线程池已关闭");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("关闭预压缩线程池时被中断");
        } catch (Exception e) {
            log.warn("关闭预压缩线程池失败: {}", e.getMessage());
        }
    }

    // ==================== 对外接口：请求体快照登记 ====================

    /**
     * 登记「主对话最近一次请求体」的浅快照（手动压缩时用它复用前缀缓存）。
     *
     * <p>只做浅拷贝：顶层 Map 复制 + messages 列表复制（消息对象本身共享引用，正常流程
     * 此后不会再改它们）。</p>
     */
    public void rememberRequestTemplate(Long conversationId, Map<String, Object> apiRequest) {
        if (conversationId == null || apiRequest == null) {
            return;
        }
        try {
            Map<String, Object> snapshot = snapshotRequest(apiRequest);
            if (snapshot != null) {
                lastRequestTemplates.put(conversationId, snapshot);
            }
        } catch (Exception e) {
            log.debug("登记请求体快照失败（忽略，仅影响手动压缩）: {}", e.getMessage());
        }
    }

    /** 顶层浅拷贝 + messages 列表浅拷贝（防异步任务读取时被后续请求改动） */
    private static Map<String, Object> snapshotRequest(Map<String, Object> apiRequest) {
        if (apiRequest == null) {
            return null;
        }
        Map<String, Object> copy = new LinkedHashMap<>(apiRequest);
        Object messagesObj = copy.get("messages");
        if (messagesObj instanceof List<?> list) {
            copy.put("messages", new ArrayList<>(list));
        }
        return copy;
    }

    // ==================== 对外接口：压缩 ====================

    /**
     * 执行压缩（守卫路径：请求前守卫 / 工具循环守卫）。
     *
     * <p>流程：一次性压缩 → 成功才落库 → 再把内存里的 {@code messages} 同步成压缩后的形态。
     * 内存同步是必需的：否则本次请求仍带着全量历史（继续超限），而且与下次重建的前缀不一致，
     * 会导致连续两次未命中。</p>
     *
     * @param conversationId  会话 ID
     * @param requestTemplate 主对话请求体（messages 会被原地改写为「摘要 + 其后消息」）
     * @return 压缩后的 token 估算；未压缩返回 -1
     */
    @SuppressWarnings("unchecked")
    public int compact(Long conversationId, Map<String, Object> requestTemplate) {
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();
        if (!cfg.isEnabled() || conversationId == null) {
            return -1;
        }
        if (requestTemplate == null) {
            log.warn("同步压缩跳过：没有主对话请求体模板（无法复用前缀）: conversationId={}", conversationId);
            return -1;
        }
        // 同一会话互斥：同步压缩与异步预压缩共用这把「会话级锁」
        if (!precompressingConversations.add(conversationId)) {
            log.debug("会话已有压缩在进行中，跳过本次同步压缩：conversationId={}", conversationId);
            return -1;
        }
        markCompacting(conversationId, "guard");
        try {
            String providerCode = ChatRequestFields.resolveProviderCode(requestTemplate);
            CompactionRecord record = doCompact(conversationId, providerCode, requestTemplate, true);
            if (record == null) {
                return -1;
            }
            Object messagesObj = requestTemplate.get("messages");
            if (messagesObj instanceof List<?> raw && !raw.isEmpty()) {
                List<Map<String, Object>> messages = (List<Map<String, Object>>) raw;
                if (record.getSummary() != null) {
                    replaceInMemory(messages, cfg.getProtectRounds(), record.getSummary());
                }
                return TokenEstimator.estimateMessages(messages, providerCode);
            }
            return -1;
        } finally {
            precompressingConversations.remove(conversationId);
            clearCompacting(conversationId);
        }
    }

    /**
     * 异步预压缩：在请求返回后，后台提前压缩最早的历史。
     *
     * <p>压缩成功后，下一次 {@code buildMessagesFromHistory} 会自动使用新水位线，
     * 因此本次请求不需要等待它完成。</p>
     *
     * @param conversationId 会话 ID
     * @param apiRequest     刚结束那次请求的请求体（会被快照后交给异步线程，做前缀复用）
     * @param toolsRawTokens 本次请求 tools 定义的 raw token 估算（与真实口径同源）
     */
    public void asyncPrecompress(Long conversationId, Map<String, Object> apiRequest, int toolsRawTokens) {
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();
        if (!cfg.isEnabled() || !cfg.isAsyncPrecompress() || conversationId == null) {
            return;
        }
        /*
         * 会话锁在提交前占上 —— 防止同一会话并发提交多个异步任务；
         * 「压缩运行态」（compactingStartedAt）延后到「阈值判断通过、确定要真正压缩」之后再标记，
         * 避免前端在「仅判断、未压缩」的窗口里误显示整理中并锁定输入框。
         */
        if (!precompressingConversations.add(conversationId)) {
            return;
        }

        // 在调用线程立刻快照：异步线程稍后才读，期间主对话可能继续往原 messages 里追加消息
        final Map<String, Object> snapshot = snapshotRequest(apiRequest);
        final String providerCode = ChatRequestFields.resolveProviderCode(snapshot);

        Runnable precompressTask = () -> {
            boolean compactingMarked = false;
            try {
                if (snapshot == null) {
                    return;
                }
                Object messagesObj = snapshot.get("messages");
                if (!(messagesObj instanceof List<?> rawList) || rawList.isEmpty()) {
                    return;
                }
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> apiMessages = (List<Map<String, Object>>) rawList;

                // 与真实 prompt_tokens 同口径：messages raw + tools raw
                int rawTokens = TokenEstimator.estimateMessagesRaw(apiMessages) + Math.max(0, toolsRawTokens);
                int estimatedTokens = TokenEstimator.measureContextTokens(conversationId, rawTokens, providerCode);
                int maxTokens = deepSeekConfig.resolveMaxContextTokens(providerCode);
                double ratio = (double) estimatedTokens / maxTokens;

                if (ratio < ASYNC_PRECOMPRESS_THRESHOLD) {
                    return;
                }
                if (isRecentlyCompacted(conversationId)) {
                    log.debug("异步预压缩跳过：冷却期内（水位线之后新增不足 {} 字符），conversationId={}",
                            COMPACT_COOLDOWN_CHARS, conversationId);
                    return;
                }

                log.info("异步预压缩触发：conversationId={}, provider={}, 估算 tokens={}（messagesRaw={} + toolsRaw={}）, 生效上限={}, 比例={}",
                        conversationId, providerCode, estimatedTokens,
                        TokenEstimator.estimateMessagesRaw(apiMessages), Math.max(0, toolsRawTokens),
                        maxTokens, String.format("%.4f", ratio));

                markCompacting(conversationId, "async");
                compactingMarked = true;

                // 异步路径受冷却约束：它是「提前小步压」，不值得为它频繁改前缀
                doCompact(conversationId, providerCode, snapshot, false);
            } catch (Exception e) {
                log.warn("异步预压缩失败: conversationId={}, error={}", conversationId, e.getMessage());
            } finally {
                precompressingConversations.remove(conversationId);
                if (compactingMarked) {
                    clearCompacting(conversationId);
                }
            }
        };
        /*
          提交被拒时必须释放会话锁：线程池一旦饱和或已关闭，拒绝异常从提交点抛出，
          而会话锁在上面就已经占上，lambda 里的 finally 永远不会执行 —— 该会话此后
          每次异步预压缩都会被「已有任务在跑」挡掉，永久失去自动压缩能力。
         */
        try {
            CompletableFuture.runAsync(precompressTask, precompressExecutor);
        } catch (RejectedExecutionException ree) {
            precompressingConversations.remove(conversationId);
            log.warn("异步预压缩提交被拒绝（线程池繁忙），已释放会话锁: conversationId={}", conversationId);
        }
    }

    /**
     * 是否处于压缩后的冷却期（水位线之后累计新增不足 {@link #COMPACT_COOLDOWN_CHARS} 字符）。
     *
     * <p>供同步压缩路径与工具循环守卫使用：冷却期内直接跳过，避免「刚压完又压」
     * 导致前缀每轮都变、缓存命中率永远上不去。</p>
     *
     * @param conversationId 会话 ID
     * @return {@code true} 表示刚压缩过，应跳过本次压缩
     */
    public boolean isRecentlyCompacted(Long conversationId) {
        try {
            // 熔断期内视为「刚压缩过」：连续失败后不再每次请求都白等一次 LLM 超时
            if (isCompactionCircuitOpen(conversationId)) {
                return true;
            }
            CompactState state = loadState(conversationId);
            if (state.watermark <= 0) {
                return false;
            }
            long charsAfter = conversationService.sumTextLengthAfterId(
                    conversationId, state.watermark);
            return charsAfter < COMPACT_COOLDOWN_CHARS;
        } catch (Exception e) {
            log.debug("检查压缩冷却失败（忽略该保护）: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 读取会话当前的「有效摘要 + 水位线」。
     *
     * <p><b>兼容旧数据</b>：旧实现允许同一会话存在多条 active 记录（区间式），
     * 这里按创建时间把它们<b>拼接</b>成一份、水位线取最大值 —— 升级后旧摘要内容不会丢，
     * 新版产生的单条记录行为不变（拼接只有一条，等价于原样返回）。</p>
     *
     * @param conversationId 会话 ID
     * @return 合并后的状态；无记录时 summary=null、watermark=0
     */
    private CompactState loadState(Long conversationId) {
        List<CompactionRecord> actives = conversationService.getActiveCompactions(conversationId);
        if (actives == null || actives.isEmpty()) {
            return new CompactState(null, 0L);
        }
        actives.sort(Comparator.comparing(CompactionRecord::getCreatedAt,
                Comparator.nullsLast(Comparator.naturalOrder())));

        StringBuilder sb = new StringBuilder();
        long maxWatermark = 0L;
        for (CompactionRecord r : actives) {
            if (r.getSummary() != null && !r.getSummary().isBlank()) {
                if (sb.length() > 0) {
                    sb.append("\n\n");
                }
                sb.append(r.getSummary());
            }
            if (r.getEndMessageId() != null && r.getEndMessageId() > maxWatermark) {
                maxWatermark = r.getEndMessageId();
            }
        }
        return new CompactState(sb.length() == 0 ? null : sb.toString(), maxWatermark);
    }

    /** 压缩状态：一份摘要 + 一个水位线 */
    public static final class CompactState {
        private final String summary;
        private final long watermark;

        private CompactState(String summary, long watermark) {
            this.summary = summary;
            this.watermark = watermark;
        }

        /** 摘要正文（没压过时为 null） */
        public String summary() {
            return summary;
        }

        /** 水位线（{@code end_message_id}），0 表示没有任何压缩记录 */
        public long watermark() {
            return watermark;
        }
    }

    /**
     * 读取会话当前的压缩快照（水位线 + 摘要），供 {@code ContextBuilder} 增量重建上下文。
     *
     * @param conversationId 会话 ID
     * @return 快照（无记录时 summary=null、watermark=0）
     */
    public CompactState loadSnapshot(Long conversationId) {
        return loadState(conversationId);
    }

    /**
     * 在「按水位线增量查询」得到的消息列表里插入摘要消息。
     *
     * <p>位置：第一条<b>非 SYSTEM</b> 消息之前（这些消息的 id 都大于水位线）；
     * 若列表里只有 SYSTEM，则追加到末尾。最终形态与全量路径一致：{@code system + 摘要 + 水位线之后的对话}。</p>
     */
    public void insertSummaryBefore(Long conversationId, List<ConversationMessage> messages,
                                    String summary, long watermark) {
        if (messages == null || summary == null || summary.isBlank()) {
            return;
        }
        ConversationMessage summaryMsg = buildSummaryMessage(conversationId, summary, watermark);
        int insertAt = messages.size();
        for (int i = 0; i < messages.size(); i++) {
            ConversationMessage m = messages.get(i);
            boolean legacyDynamicBlock = m.getContent() != null && m.getContent().contains("[动态运行时注入]");
            boolean realSystem = m.getRole() == MessageRole.SYSTEM
                    && !legacyDynamicBlock
                    && (m.getMessageType() == null || "base_system".equals(m.getMessageType()));
            if (!realSystem) {
                insertAt = i;
                break;
            }
        }
        messages.add(insertAt, summaryMsg);
    }

    // ==================== 对外接口：重建 ====================

    /**
     * 在构建历史消息时，把「已被摘要覆盖」的原始消息换成一条历史背景文本。
     *
     * <p><b>规则非常简单</b>：{@code id <= 水位线} 且不是真实 SYSTEM 的消息全部丢弃，
     * 在原位置插入一条摘要（role=user）。没有区间匹配、没有负 id 叠加、没有从后往前遍历，
     * 因此不可能出现旧实现那种「索引错位写错区间」。</p>
     *
     * @param conversationId 会话 ID
     * @param dbMessages     从 DB 读出的原始消息列表（会被原地修改）
     */
    public void applyCompactionRecords(Long conversationId, List<ConversationMessage> dbMessages) {
        if (dbMessages == null || dbMessages.isEmpty()) {
            return;
        }
        CompactState state = loadState(conversationId);
        if (state.watermark <= 0 || state.summary == null || state.summary.isBlank()) {
            return;
        }
        long watermark = state.watermark;

        ConversationMessage summaryMsg = buildSummaryMessage(conversationId, state.summary, watermark);

        List<ConversationMessage> result = new ArrayList<>(dbMessages.size() + 1);
        boolean placed = false;
        for (ConversationMessage m : dbMessages) {
            Long id = m.getId();
            boolean legacyDynamicBlock = m.getContent() != null && m.getContent().contains("[动态运行时注入]");
            boolean realSystem = m.getRole() == MessageRole.SYSTEM && id != null && id > 0
                    && !legacyDynamicBlock
                    && (m.getMessageType() == null || "base_system".equals(m.getMessageType()));
            boolean covered = id != null && id > 0 && id <= watermark;
            if (covered && !realSystem) {
                if (!placed) {
                    result.add(summaryMsg);
                    placed = true;
                }
                continue;
            }
            result.add(m);
        }
        if (!placed) {
            // 覆盖范围内一条消息都没有（例如消息被删除过）→ 摘要仍放最前，保证背景不丢
            result.add(0, summaryMsg);
        }

        dbMessages.clear();
        dbMessages.addAll(result);
    }

    // ==================== 核心实现 ====================

    /**
     * 压缩一次（一次性 · 复用主对话请求前缀）：只调用一次 LLM（失败按 {@link #COMPACT_RETRIES} 重试）。
     *
     * <p><b>为什么必须「成功才落库」</b>：每次落库都会改变下一次请求的前缀，
     * 导致一次全量未命中。整个压缩过程对模型不可见，只在最后变一次。</p>
     *
     * @param ignoreCooldown  {@code true} = 忽略冷却（同步/紧急/手动路径）；
     *                        {@code false} = 遵守冷却（异步预压缩）
     * @param requestTemplate 主对话请求体模板（含 system / tools / 全部历史 messages）
     * @return 新落库的记录；未压缩或失败返回 {@code null}（此时数据库零变更）
     */
    private CompactionRecord doCompact(Long conversationId, String providerCode,
                                       Map<String, Object> requestTemplate, boolean ignoreCooldown) {
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();

        if (requestTemplate == null) {
            log.warn("压缩跳过：没有可复用的主对话请求体模板（无法命中前缀缓存）: conversationId={}", conversationId);
            return null;
        }

        // 1. 当前状态：水位线 + 已有摘要
        CompactState state = loadState(conversationId);
        long watermark = state.watermark;

        // 2. 冷却：水位线之后至少再积累 COMPACT_COOLDOWN_CHARS 字符，避免「刚压完又压」
        //    ⚠️ 紧急路径（上下文已越过压缩阈值）必须绕过：否则冷却期内涨到上限就是直接 400。
        if (!ignoreCooldown) {
            long charsAfter = conversationService.sumTextLengthAfterId(conversationId, watermark);
            if (charsAfter < COMPACT_COOLDOWN_CHARS) {
                log.debug("压缩跳过：冷却期内（水位线之后新增 {} 字符 < {}）, conversationId={}",
                        charsAfter, COMPACT_COOLDOWN_CHARS, conversationId);
                return null;
            }
        }

        // 3. 压缩上界：倒数第 protectRounds 条 user 消息的 id
        //    ★ 用 id < 上界 取区间，最后一条 user 及其之后天然不在压缩范围内 → 本轮永不被压
        //    ⚠️ offset 必须是 protectRounds-1（selectNthUserMessageIdFromTail 的 OFFSET 0 = 最新一条 user）
        int boundaryOffset = Math.max(0, cfg.getProtectRounds() - 1);
        Long boundaryExclusive = conversationService.getNthUserMessageIdFromTail(
                conversationId, null, boundaryOffset);
        if (boundaryExclusive == null || boundaryExclusive <= watermark) {
            log.debug("压缩跳过：可压缩区间为空（保护带覆盖全部历史或历史轮数不足）, boundary={}, 水位线={}",
                    boundaryExclusive, watermark);
            return null;
        }

        // 4. 取待压缩区间（id > 水位线 && id < 上界）
        //    ★ 排除 SYSTEM：系统提示词是身份/工具规范/工作目录，绝不能进摘要。
        //      区间内最后一条消息的 id（含 SYSTEM）才是「水位线应该推进到哪」的答案。
        long startInclusive = watermark + 1;
        List<ConversationMessage> pending = new ArrayList<>();
        long lastIdInRange = watermark;
        for (ConversationMessage m : conversationService.getMessageRange(
                conversationId, startInclusive, boundaryExclusive)) {
            if (m.getId() != null && m.getId() > lastIdInRange) {
                lastIdInRange = m.getId();
            }
            if (m.getRole() == MessageRole.SYSTEM) {
                continue;
            }
            pending.add(m);
        }

        // 4.5 最小收益判断：可压区间太小就不值得改一次前缀
        long pendingChars = 0L;
        for (ConversationMessage m : pending) {
            pendingChars += textLen(m.getContent()) + textLen(m.getReasoning());
        }
        int guardMaxTokens = deepSeekConfig.resolveMaxContextTokens(providerCode);
        long minPendingChars = Math.max(MIN_PENDING_CHARS_FLOOR,
                (long) (guardMaxTokens * 0.05 / 0.425));
        if (pending.size() < 2 || pendingChars < minPendingChars) {
            log.debug("压缩跳过：可压区间过小（{} 条 / {} 字符 < {}）, conversationId={}",
                    pending.size(), pendingChars, minPendingChars, conversationId);
            return null;
        }

        // 5. 一次性压缩：同一份请求体最多尝试 COMPACT_ATTEMPTS 次（1 次 + 重试 3 次）
        //
        //    ⚠️ 压缩输入只取「到压缩上界之前」的那一段：保护带（最近 protectRounds 轮）与本轮
        //       刚发的消息<b>不在压缩区间</b>里（水位线也不会推过它们），也从未被 API 请求过（没有缓存可言）
        //       —— 把它们塞进来只会多花输入 token、把不该压的内容也写进摘要、还可能造出连续两条 user。
        //       截断后剩下的仍是主对话 prompt 的<b>前缀</b>（token 序列一模一样），缓存照样命中。
        Map<String, Object> compactionInput = trimTemplateToBoundary(requestTemplate, cfg.getProtectRounds());
        String instruction = buildCompactionInstruction(cfg.getSummaryMaxTokens());
        String summary = null;
        String lastFailureReason = null;
        for (int attempt = 1; attempt <= COMPACT_ATTEMPTS; attempt++) {
            CompactionAttemptResult result = sendCompactionOnce(providerCode, compactionInput, instruction, attempt);
            if (result.success()) {
                summary = result.content();
                break;
            }
            lastFailureReason = result.failureReason();
            if (!result.retryable() || attempt >= COMPACT_ATTEMPTS) {
                log.warn("压缩失败（第 {}/{} 次尝试，不再重试）：conversationId={}, 原因={}",
                        attempt, COMPACT_ATTEMPTS, conversationId, lastFailureReason);
                break;
            }
            long backoff = COMPACT_RETRY_BACKOFF_MILLIS[Math.min(attempt - 1, COMPACT_RETRY_BACKOFF_MILLIS.length - 1)];
            log.warn("压缩第 {}/{} 次尝试失败（{}），{} ms 后重试：conversationId={}",
                    attempt, COMPACT_ATTEMPTS, lastFailureReason, backoff, conversationId);
            sleepQuietly(backoff);
        }
        if (summary == null || summary.isBlank()) {
            recordCompactionFailure(conversationId, lastFailureReason);
            return null;
        }
        // 每批变一次：整个过程只产出一份摘要，过一遍硬上限兜底
        summary = enforceSummaryLimit(summary, conversationId);

        // 6. 落库（一次性）
        //    水位线补齐区间尾部的 SYSTEM 注入块：pending 排除了 SYSTEM，但水位线要覆盖到区间真实末尾，
        //    否则重建侧按 id 判定会保留它、内存侧按位置丢弃，两态不一致（前缀整段失效）。
        long newWatermark = Math.max(lastIdInRange, watermark);
        int beforeChars = textLen(state.summary);
        for (ConversationMessage m : pending) {
            beforeChars += textLen(m.getContent()) + textLen(m.getReasoning());
        }
        int beforeTokens = TokenEstimator.estimate(String.valueOf(beforeChars));
        int afterTokens = TokenEstimator.estimate(summary);
        int savings = Math.max(0, beforeTokens - afterTokens);

        CompactionRecord record = new CompactionRecord(
                conversationId, summary, watermark, newWatermark, savings);
        persistRecordAtomically(record);
        recordCompactionSuccess(conversationId);

        log.info("压缩完成（一次性 · 复用主对话前缀）：conversationId={}, 消息={} 条, 水位线 {} → {}, 摘要 {} 字符, 节省≈{} tokens",
                conversationId, pending.size(), watermark, newWatermark, summary.length(), savings);
        return record;
    }

    /** 一次压缩尝试的结果（成功带摘要正文；失败带可读原因 + 是否可重试） */
    private record CompactionAttemptResult(String content, String failureReason, boolean retryable) {
        static CompactionAttemptResult ok(String content) {
            return new CompactionAttemptResult(content, null, false);
        }

        static CompactionAttemptResult fail(String reason, boolean retryable) {
            return new CompactionAttemptResult(null, reason, retryable);
        }

        boolean success() {
            return content != null && !content.isBlank();
        }
    }

    /**
     * 发送一次压缩请求。
     *
     * @param attemptNo 第几次尝试（1 起，仅用于日志）
     */
    private CompactionAttemptResult sendCompactionOnce(String providerCode,
                                                       Map<String, Object> requestTemplate,
                                                       String instruction,
                                                       int attemptNo) {
        if (providerCode == null || providerCode.isBlank()) {
            log.warn("压缩失败：未提供 providerCode（避免误用默认 Provider 扣错账户）");
            return CompactionAttemptResult.fail("未提供 providerCode", false);
        }
        LLMClient client = llmClientManager.resolveClientByCode(providerCode);
        if (client == null) {
            log.error("压缩失败：无法获取 LLMClient，providerCode={}", providerCode);
            return CompactionAttemptResult.fail("无法获取 Provider 客户端（" + providerCode + "）", false);
        }

        Map<String, Object> body;
        try {
            body = buildCompactionRequestBody(requestTemplate, instruction, client);
        } catch (Exception e) {
            log.error("压缩失败：请求体构造异常: {}", e.getMessage(), e);
            return CompactionAttemptResult.fail("压缩请求体构造失败：" + e.getMessage(), false);
        }

        try {
            String responseBody;
            try {
                responseBody = client.blockingChat(body, compactTimeout());
            } catch (Exception firstError) {
                /*
                  2026-12-22：压缩模板是从主对话请求体复制的，可能带图片块；
                  不吃图的模型会在这里 400。剔掉图片块重试一次（只一次），其余错误原样上报。
                */
                Map<String, Object> stripped = VisionFallbackSupport.isUnsupportedImageError(firstError)
                        ? VisionFallbackSupport.copyWithImagesStripped(body)
                        : null;
                if (stripped == null) {
                    throw firstError;
                }
                log.warn("压缩请求含图片块被上游拒收，已剔图重试一次: provider={}, err={}",
                        providerCode, firstError.getMessage());
                responseBody = client.blockingChat(stripped, compactTimeout());
            }
            String content = client.extractContentFromBlockingResponse(responseBody);
            if (content == null || content.isBlank()) {
                log.warn("压缩第 {} 次尝试：模型返回空摘要", attemptNo);
                return CompactionAttemptResult.fail("模型返回空摘要", true);
            }
            return CompactionAttemptResult.ok(content.trim());
        } catch (Exception e) {
            String kind = classifyFailure(e);
            log.error("压缩第 {} 次尝试失败（{}）: {}", attemptNo, kind, e.getMessage());
            return CompactionAttemptResult.fail("压缩请求失败（" + kind + "）", isRetryableFailure(e));
        }
    }

    /** 一次性压缩请求的超时（秒配置 → Duration，下限 30 秒兜底） */
    private Duration compactTimeout() {
        int seconds = deepSeekConfig.getCompaction().getTimeoutSeconds();
        return Duration.ofSeconds(Math.max(30, seconds));
    }

    /**
     * 用「主对话请求体模板」构造压缩请求体。
     *
     * <p><b>前缀一致性是这里唯一的目标</b>：前 4 步与主对话的出站构造完全同序，
     * 只有最后追加的指令是新增内容 —— 这样公共前缀 = 主对话整个 prompt，缓存命中接近满。</p>
     *
     * @throws IllegalStateException 模板里没有 messages
     */
    private Map<String, Object> buildCompactionRequestBody(Map<String, Object> requestTemplate,
                                                           String instruction,
                                                           LLMClient client) {
        // ① 复制 + 去顶层 `_` 内部字段（与主对话发送出口一致）
        Map<String, Object> body = new HashMap<>(requestTemplate);
        body.keySet().removeIf(k -> k.startsWith("_"));

        // ② 消息形态收敛（reorder：固定字段顺序 + 丢非协议字段）—— 与主对话出站同序
        stripInternalMessageFields(body);

        // ③ 序列净化（工具调用/结果配对修复，幂等）
        ToolCallSequenceSanitizer.sanitizeRequestBody(body);

        // ④ reasoning_content 兜底（assistant 缺该字段会被 thinking 协议强校验拒掉）
        Map<String, Object> normalized = client.ensureReasoningContent(body);
        if (normalized != null) {
            body = normalized;
        }

        // ⑤ 唯一的新增：在消息序列尾部补一句压缩指令
        Object messagesObj = body.get("messages");
        if (!(messagesObj instanceof List<?> raw) || raw.isEmpty()) {
            throw new IllegalStateException("请求模板中没有 messages，无法压缩");
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> messages = (List<Map<String, Object>>) raw;
        boolean strictAlternation = isStrictAlternationProtocol(client);
        body.put("messages", appendCompactionInstruction(messages, instruction, strictAlternation));

        // ⑥ 非 prompt 字段：改流式/输出上限/工具选择，不影响前缀缓存
        body.put("stream", false);
        body.remove("stream_options");
        int maxTokens = deepSeekConfig.getCompaction().getSummaryMaxTokens();
        if (maxTokens > 0) {
            body.put("max_tokens", maxTokens);
        }
        if (!strictAlternation && body.get("tools") != null) {
            // OpenAI 兼容协议：显式禁止调用工具（Anthropic 等不认 "none"，仅靠指令约束）
            body.put("tool_choice", "none");
        }
        return body;
    }

    /**
     * 去掉请求体中消息内部的 {@code _} 前缀字段（与 {@code DeepSeekServiceImpl} 的发送前
     * {@code stripInternalMessageFields} 同逻辑：每条消息统一走
     * {@link OutboundMessageNormalizer#reorder}，固定字段顺序 + 丢弃非协议字段）。
     *
     * <p>这里是「复制式」实现：不修改入参的原始 messages（主对话的请求体还要继续用）。</p>
     */
    @SuppressWarnings("unchecked")
    private static void stripInternalMessageFields(Map<String, Object> requestBody) {
        if (requestBody == null) {
            return;
        }
        Object messagesObj = requestBody.get("messages");
        if (!(messagesObj instanceof List<?> messageList)) {
            return;
        }
        List<Map<String, Object>> cleanedMessages = new ArrayList<>(messageList.size());
        for (Object item : messageList) {
            if (item instanceof Map<?, ?> messageMap) {
                cleanedMessages.add(OutboundMessageNormalizer.reorder(messageMap));
            }
        }
        requestBody.put("messages", cleanedMessages);
    }

    /** 是否强制「user / assistant 必须交替」的协议（Anthropic）：此时不追加新 user，改用尾注 */
    private static boolean isStrictAlternationProtocol(LLMClient client) {
        try {
            return client != null && "anthropic".equalsIgnoreCase(client.getUsageProtocol());
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 把压缩指令挂到消息序列尾部。
     *
     * <p>规则（纯逻辑，供测试直接验证）：</p>
     * <ul>
     *   <li>末条是 {@code user} 或 {@code assistant}（且无 tool_calls）、协议不要求交替 →
     *       <b>追加一条新 user 消息</b>（完全保留原前缀，缓存命中 100%）；</li>
     *   <li>其余情况（末条是 tool / 带 tool_calls 的 assistant / 严格交替协议）→
     *       <b>把指令尾注到最后一条消息的 content 末尾</b>（不改变消息数量与角色序列，协议安全）。
     *       此时命中损失只有最后一条消息那部分。</li>
     * </ul>
     *
     * @param messages          出站形态的消息列表（已被 reorder 过）
     * @param instruction       压缩指令正文
     * @param strictAlternation 协议是否强制交替（Anthropic）
     * @return 新的消息列表（不改入参）
     */
    static List<Map<String, Object>> appendCompactionInstruction(List<Map<String, Object>> messages,
                                                                 String instruction,
                                                                 boolean strictAlternation) {
        List<Map<String, Object>> out = new ArrayList<>(messages == null ? 1 : messages.size() + 1);
        if (messages != null) {
            out.addAll(messages);
        }
        if (out.isEmpty()) {
            Map<String, Object> only = new LinkedHashMap<>();
            only.put("role", "user");
            only.put("content", instruction);
            out.add(only);
            return out;
        }
        Map<String, Object> last = out.get(out.size() - 1);
        String role = String.valueOf(last.get("role"));
        boolean hasToolCalls = last.get("tool_calls") != null;
        boolean canAppendUser = !strictAlternation && !hasToolCalls
                && ("user".equals(role) || "assistant".equals(role));
        if (canAppendUser) {
            Map<String, Object> tail = new LinkedHashMap<>();
            tail.put("role", "user");
            tail.put("content", instruction);
            out.add(tail);
            return out;
        }

        // 尾注：复制最后一条再改 content，保证字段顺序不变
        Map<String, Object> tail = new LinkedHashMap<>(last);
        Object content = tail.get("content");
        if (content == null) {
            tail.put("content", instruction);
        } else if (content instanceof String text) {
            tail.put("content", text.isEmpty() ? instruction : text + "\n\n" + instruction);
        } else if (content instanceof List<?> blocks) {
            List<Object> newBlocks = new ArrayList<>(blocks);
            // 键序必须 type → text（与项目里 OutboundMessageNormalizer / 注入块约定一致）
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("type", "text");
            block.put("text", instruction);
            newBlocks.add(block);
            tail.put("content", newBlocks);
        } else {
            tail.put("content", String.valueOf(content) + "\n\n" + instruction);
        }
        out.set(out.size() - 1, tail);
        return out;
    }

    /**
     * 把压缩用的请求体模板截到「压缩上界」之前（倒数第 protectRounds 条真实 user 之前）。
     *
     * <p><b>为什么必须截（2026-12-28 补）</b>：直接复制主对话请求体会把「保护带（最近 N 轮）」
     * 与「用户刚发、还没请求过 API 的那条新消息」也带进压缩输入 —— 它们不在压缩区间里
     * （水位线不会推过它们）、也没被 API 请求过（谈不上缓存），塞进来只会：多花输入 token、
     * 把不该压的内容也写进摘要（与保留下来原文重复）、还可能造出「两条连续 user」。
     * 截到上界之后，剩下的仍然是主对话 prompt 的一个<b>前缀</b>（token 序列完全相同），
     * 缓存命中不受影响。</p>
     *
     * @return 截断后的模板（不改入参）；定位不到上界 / 截不出来时原样返回
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> trimTemplateToBoundary(Map<String, Object> template, int protectRounds) {
        if (template == null) {
            return null;
        }
        Object messagesObj = template.get("messages");
        if (!(messagesObj instanceof List<?> list) || list.isEmpty()) {
            return template;
        }
        List<Map<String, Object>> messages = (List<Map<String, Object>>) list;

        // 旧摘要也是 role=user（带降权前缀），不参与轮次计数（与 replaceInMemoryCore 同口径）
        boolean[] isOldSummary = new boolean[messages.size()];
        for (int i = 0; i < messages.size(); i++) {
            Map<String, Object> m = messages.get(i);
            if ("user".equals(m.get("role")) && m.get("content") instanceof String text
                    && text.startsWith(HISTORY_SUMMARY_PREFIX.substring(0, 12))) {
                isOldSummary[i] = true;
            }
        }
        int cut = findNthUserFromTailIndex(messages, protectRounds, isOldSummary);
        if (cut <= 0) {
            // 历史轮数不足（或只剩 system）→ 定位不到上界，原样返回（等价于不截）
            return template;
        }
        Map<String, Object> trimmed = new HashMap<>(template);
        trimmed.put("messages", new ArrayList<>(messages.subList(0, cut)));
        return trimmed;
    }

    /**
     * 构建压缩指令（会作为最后一条 user 消息 / 尾注发给模型）。
     *
     * <p>措辞约束沿用原实现：只允许客观事实、过去时、禁止「待办/下一步」这类面向未来的表述
     * （旧实现写成「进行中/待办」时，模型会把摘要当指令执行）。</p>
     */
    private String buildCompactionInstruction(int summaryMaxTokens) {
        int maxTokens = summaryMaxTokens > 0 ? summaryMaxTokens : 8000;
        int maxChars = Math.max(500, maxTokens * 2);
        StringBuilder sb = new StringBuilder(1200);
        sb.append("请把上面的全部对话整理成一份【客观的事实记录】并直接输出。这是一次上下文压缩，不是继续上面的任务。\n\n");
        sb.append("硬性要求：\n");
        sb.append("1. 禁止调用任何工具、禁止继续执行上面的任务 —— 只输出记录正文；\n");
        sb.append("2. 只用过去时陈述「发生过什么」，禁止输出「待办事项」「下一步」「进行中」「计划」这类面向未来的表述；\n");
        sb.append("3. 禁止写任何祈使句、命令、建议 —— 这份记录只作为背景资料，不会被当作任务执行；\n");
        sb.append("4. 保留关键事实：文件路径、IP、端口、命令、配置值、报错信息、已完成的改动、得出的结论；\n");
        sb.append("5. 用简洁要点输出，不要遗漏重要事实；\n");
        sb.append("6. 必须使用中文；\n");
        sb.append("7. 只输出记录本身，不要额外解释，不要复述本提示词；\n");
        sb.append("8. 如果上面的对话里已经带着一段「历史对话摘要」，把它当作既有背景并入本次记录，不要丢弃、也不要重复叙述；\n");
        sb.append("9. 总长度不超过约 ").append(maxChars).append(" 字（约 ").append(maxTokens)
                .append(" tokens）：宁可概括，也不要堆砌细节。\n");
        return sb.toString();
    }

    /** 失败重试前的等待（被中断则恢复中断标志并立即返回） */
    private static void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 原子落库「新摘要插入 + 旧记录标记废弃」两步。
     *
     * <p>两条 SQL 必须在一个事务里：若只成功第一条，库里会同时存在两条 {@code superseded=false}
     * 的摘要；{@link #loadState} 会按创建时间把它们拼起来 → 同一段历史被注入两遍。</p>
     *
     * <p>事务边界只包这两条 SQL：LLM 调用（可能数十秒）绝不能在事务内。</p>
     */
    private CompactionRecord persistRecordAtomically(CompactionRecord record) {
        transactionTemplate.executeWithoutResult(status -> {
            conversationService.insertCompaction(record);
            conversationService.markCompactionSupersededExcept(record.getConversationId(), record.getId());
        });
        return record;
    }

    /**
     * 摘要硬上限保护：超过 {@link #MAX_SUMMARY_CHARS} 时截断、只保留「较晚发生的事实」。
     *
     * <p>截断保留尾部：摘要按时间顺序书写，越靠后的事实越贴近当前任务；
     * 截断点会向后对齐到最近的换行，避免把一句话劈成两半。</p>
     *
     * @param summary        模型产出的摘要
     * @param conversationId 会话 ID（仅用于日志）
     * @return 不超过 {@link #MAX_SUMMARY_CHARS} 的摘要
     */
    private String enforceSummaryLimit(String summary, Long conversationId) {
        if (summary == null || summary.length() <= MAX_SUMMARY_CHARS) {
            return summary;
        }
        int cut = summary.length() - MAX_SUMMARY_CHARS;
        int firstNewline = summary.indexOf('\n', cut);
        if (firstNewline > 0 && firstNewline < cut + 200) {
            cut = firstNewline + 1;
        }
        String truncated = summary.substring(cut);
        log.warn("摘要超上限（{} 字符 > {}），已截断保留最近部分：conversationId={}",
                summary.length(), MAX_SUMMARY_CHARS, conversationId);
        return truncated;
    }

    /**
     * 记录一次压缩失败；连续失败达到阈值后熔断一段时间，避免每次请求都白等 LLM 超时。
     *
     * @param reason 一句话失败原因（展示在前端「上下文」面板），null 表示不更新原因
     */
    private void recordCompactionFailure(Long conversationId, String reason) {
        lastFailureAt.put(conversationId, System.currentTimeMillis());
        if (reason != null && !reason.isBlank()) {
            lastFailureReason.put(conversationId, reason);
        }
        int failures = consecutiveFailures.merge(conversationId, 1, Integer::sum);
        if (failures >= MAX_CONSECUTIVE_FAILURES) {
            failureCircuitUntil.put(conversationId, System.currentTimeMillis() + FAILURE_CIRCUIT_MILLIS);
            consecutiveFailures.remove(conversationId);
            log.error("压缩连续失败 {} 次，熔断 {} 分钟（熔断期内不再尝试压缩）：conversationId={}",
                    failures, FAILURE_CIRCUIT_MILLIS / 60_000, conversationId);
        }
    }

    /** 压缩成功：清除失败计数与熔断 */
    private void recordCompactionSuccess(Long conversationId) {
        consecutiveFailures.remove(conversationId);
        failureCircuitUntil.remove(conversationId);
        lastFailureAt.remove(conversationId);
        lastFailureReason.remove(conversationId);
    }

    /** 是否处于「压缩失败熔断期」 */
    private boolean isCompactionCircuitOpen(Long conversationId) {
        Long until = failureCircuitUntil.get(conversationId);
        if (until == null) {
            return false;
        }
        if (System.currentTimeMillis() < until) {
            return true;
        }
        failureCircuitUntil.remove(conversationId);
        return false;
    }

    // ==================== 压缩运行状态（前端感知异步压缩） ====================

    /**
     * 压缩运行状态快照（面向前端轮询）。
     *
     * @param compacting     是否正在压缩
     * @param elapsedSeconds 已耗时（秒）
     * @param phase          guard = 请求前守卫压缩；async = 请求后异步预压缩；manual = 手动
     * @param batch          当前批次（一次性压缩恒为 0，不展示「第 i/N 批」）
     * @param totalBatches   总批数（一次性压缩恒为 0）
     */
    public record CompactionRuntimeStatus(boolean compacting, long elapsedSeconds, String phase,
                                          int batch, int totalBatches) {
        public static CompactionRuntimeStatus idle() {
            return new CompactionRuntimeStatus(false, 0, null, 0, 0);
        }
    }

    /**
     * 查询会话当前的压缩运行状态。
     *
     * <p>判断依据必须是「真正开始压缩」的标记（compactingStartedAt），不能是会话锁 ——
     * 锁在提交时就已经加上，而「是否达到阈值」要等任务内估算才知道。</p>
     */
    public CompactionRuntimeStatus getRuntimeStatus(Long conversationId) {
        if (conversationId == null || !compactingStartedAt.containsKey(conversationId)) {
            return CompactionRuntimeStatus.idle();
        }
        Long startedAt = compactingStartedAt.get(conversationId);
        long elapsed = startedAt != null
                ? Math.max(0, (System.currentTimeMillis() - startedAt) / 1000)
                : 0;
        // 一次性压缩没有分批进度：batch/totalBatches 恒为 0（前端据此不显示分批）
        return new CompactionRuntimeStatus(true, elapsed, compactingPhase.get(conversationId), 0, 0);
    }

    /**
     * 压缩详情快照（供聊天页「上下文」面板展示）。
     */
    public record CompactionDetail(
            boolean enabled,
            int maxTokens,
            double compactThreshold,
            double warningThreshold,
            boolean compacting,
            String phase,
            long elapsedSeconds,
            int batch,
            int totalBatches,
            boolean circuitOpen,
            long circuitRemainingSeconds,
            int consecutiveFailures,
            Long lastFailureAt,
            String lastFailureReason) {
    }

    /**
     * 查询压缩详情：阈值配置 + 运行状态 + 失败/熔断状态。
     */
    public CompactionDetail getDetail(Long conversationId, String providerCode) {
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();
        int maxTokens = deepSeekConfig.resolveMaxContextTokens(providerCode);
        CompactionRuntimeStatus rt = getRuntimeStatus(conversationId);
        boolean circuitOpen = conversationId != null && isCompactionCircuitOpen(conversationId);
        long circuitRemaining = 0;
        if (circuitOpen) {
            Long until = failureCircuitUntil.get(conversationId);
            if (until != null) {
                circuitRemaining = Math.max(0, (until - System.currentTimeMillis()) / 1000);
            }
        }
        int failures = conversationId != null
                ? consecutiveFailures.getOrDefault(conversationId, 0) : 0;
        return new CompactionDetail(
                cfg.isEnabled(), maxTokens,
                cfg.getCompactThreshold(), cfg.getWarningThreshold(),
                rt.compacting(), rt.phase() != null ? rt.phase() : "", rt.elapsedSeconds(),
                rt.batch(), rt.totalBatches(),
                circuitOpen, circuitRemaining, failures,
                conversationId != null ? lastFailureAt.get(conversationId) : null,
                conversationId != null ? lastFailureReason.get(conversationId) : null);
    }

    /**
     * 手动触发一次压缩（用户点「立即整理上下文」）。
     *
     * <p><b>与自动压缩的区别</b>：忽略阈值与冷却，并清除失败熔断 —— 用户明确要求再试一次。
     * 请求体模板取自「最近一次主对话请求快照」（{@link #rememberRequestTemplate}），
     * 以保证与主对话前缀一致。</p>
     *
     * @return true = 已提交；false = 压缩未启用 / 已在压缩中
     */
    public boolean compactNow(Long conversationId, String providerCode) {
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();
        if (!cfg.isEnabled() || conversationId == null) {
            return false;
        }
        if (!precompressingConversations.add(conversationId)) {
            return false;
        }
        // 用户手动触发 = 明确的「再试一次」：清熔断与失败计数
        failureCircuitUntil.remove(conversationId);
        consecutiveFailures.remove(conversationId);
        markCompacting(conversationId, "manual");
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    Map<String, Object> template = lastRequestTemplates.get(conversationId);
                    if (template == null) {
                        recordCompactionFailure(conversationId,
                                "没有可复用的主对话请求快照（请先发送一条消息后再试）");
                        log.warn("手动压缩跳过：没有主对话请求快照 conversationId={}", conversationId);
                        return;
                    }
                    String effProvider = providerCode != null && !providerCode.isBlank()
                            ? providerCode
                            : ChatRequestFields.resolveProviderCode(template);
                    CompactionRecord record = doCompact(conversationId, effProvider, template, true);
                    log.info("手动压缩结束：conversationId={}, {}", conversationId,
                            record != null
                                    ? "成功，摘要 " + (record.getSummary() != null ? record.getSummary().length() : 0) + " 字符"
                                    : "跳过或失败（详见上方日志）");
                } catch (Exception e) {
                    log.warn("手动压缩异常: conversationId={}, error={}", conversationId, e.getMessage());
                    recordCompactionFailure(conversationId, "手动压缩异常：" + e.getMessage());
                } finally {
                    precompressingConversations.remove(conversationId);
                    clearCompacting(conversationId);
                }
            }, precompressExecutor);
        } catch (RejectedExecutionException ree) {
            precompressingConversations.remove(conversationId);
            clearCompacting(conversationId);
            log.warn("手动压缩提交被拒绝（线程池繁忙），已释放会话锁: conversationId={}", conversationId);
            return false;
        }
        return true;
    }

    /** 会话是否正在压缩（供请求入口做并发兜底校验） */
    public boolean isCompacting(Long conversationId) {
        return conversationId != null && precompressingConversations.contains(conversationId);
    }

    /** 登记压缩开始：只在实际拿到会话锁之后调用 */
    private void markCompacting(Long conversationId, String phase) {
        compactingStartedAt.put(conversationId, System.currentTimeMillis());
        compactingPhase.put(conversationId, phase);
    }

    /** 清理压缩运行状态 */
    private void clearCompacting(Long conversationId) {
        compactingStartedAt.remove(conversationId);
        compactingPhase.remove(conversationId);
    }

    /*
      HTTP 状态码必须按「独立数字」匹配：旧实现用 contains("500")，
      会把 "1500ms" 里的 500 误判成服务端错误（2026-12-05 修）。
     */
    private static final Pattern HTTP_STATUS = Pattern.compile("(?<![0-9])([45][0-9]{2})(?![0-9])");

    /** 把异常分类成用户能看懂的原因（写进「上下文」面板；包内可见，供自检覆盖） */
    static String classifyFailure(Exception e) {
        String msg = (e.getMessage() != null ? e.getMessage() : "").toLowerCase();
        if (msg.contains("timeout") || msg.contains("timed out")) return "超时";
        if (msg.contains("unauthorized") || msg.contains("forbidden")) return "认证失败";
        if (msg.contains("balance") || msg.contains("insufficient") || msg.contains("quota")) return "余额不足";
        if (msg.contains("rate limit") || msg.contains("too many")) return "请求限流";
        Matcher m = HTTP_STATUS.matcher(msg);
        if (m.find()) {
            String code = m.group(1);
            return switch (code) {
                case "401", "403" -> "认证失败";
                case "402" -> "余额不足";
                case "429" -> "请求限流";
                default -> code.startsWith("5") ? "服务端错误" : "请求被拒绝（" + code + "）";
            };
        }
        return "网络或协议异常";
    }

    /** 认证/余额类问题重试也没用，其余（超时/限流/网络/空摘要）都可重试（包内可见，供自检覆盖） */
    static boolean isRetryableFailure(Exception e) {
        String msg = (e.getMessage() != null ? e.getMessage() : "").toLowerCase();
        if (msg.contains("unauthorized") || msg.contains("forbidden")) return false;
        if (msg.contains("balance") || msg.contains("insufficient") || msg.contains("quota")) return false;
        Matcher m = HTTP_STATUS.matcher(msg);
        if (m.find()) {
            return switch (m.group(1)) {
                case "401", "403", "402" -> false;
                default -> true;
            };
        }
        return true;
    }

    /**
     * 构造摘要消息（role=user，带降权前缀）。
     *
     * <p>id 用 {@code -watermark} 合成（真实 ID 均为正数，不会冲突），仅用于列表内识别；
     * createdAt 留空 —— 它总是在排序之后插入，不参与排序。</p>
     */
    private ConversationMessage buildSummaryMessage(Long conversationId, String summary, long watermark) {
        ConversationMessage m = new ConversationMessage();
        m.setId(-Math.max(1L, watermark));
        m.setConversationId(conversationId);
        m.setRole(MessageRole.USER);
        m.setContent(HISTORY_SUMMARY_PREFIX + summary + HISTORY_SUMMARY_SUFFIX);
        return m;
    }

    /**
     * 内存侧同步压缩结果：把「倒数第 protectRounds 条 user 之前」的非 system 消息换成摘要。
     *
     * <p>与 DB 侧用<b>同一套规则</b>（倒数第 N 条 user），因此不需要 message id。</p>
     *
     * @param messages      本次请求的 API 格式消息列表（原地修改）
     * @param protectRounds 保护带轮数
     * @param summary       新摘要正文
     */
    private void replaceInMemory(List<Map<String, Object>> messages, int protectRounds, String summary) {
        replaceInMemoryCore(messages, protectRounds, summary);
    }

    /**
     * {@link #replaceInMemory} 的纯逻辑实现（包级可见，供自检程序直接调用）。
     */
    static void replaceInMemoryCore(List<Map<String, Object>> messages, int protectRounds, String summary) {
        if (messages == null || messages.isEmpty()) {
            return;
        }

        /*
          1. 先「标记」旧摘要，而不是先删除（2026-12-06 修复）：
             一旦 cut <= 0（真实历史不足保护轮次）就直接 return，不删旧摘要、不插新摘要。
         */
        boolean[] isOldSummary = new boolean[messages.size()];
        for (int i = 0; i < messages.size(); i++) {
            Map<String, Object> m = messages.get(i);
            if ("user".equals(m.get("role")) && m.get("content") instanceof String text
                    && text.startsWith(HISTORY_SUMMARY_PREFIX.substring(0, 12))) {
                isOldSummary[i] = true;
            }
        }

        // 2. 按 user 轮次定位压缩上界（旧摘要不参与计数，等价于「删掉后再数」）
        int cut = findNthUserFromTailIndex(messages, protectRounds, isOldSummary);
        if (cut <= 0) {
            // 真实历史不足以撑起保护带：保持原样（含旧摘要），绝不半途删除
            return;
        }

        Map<String, Object> summaryMsg = new HashMap<>();
        summaryMsg.put("role", "user");
        summaryMsg.put("content", HISTORY_SUMMARY_PREFIX + summary + HISTORY_SUMMARY_SUFFIX);

        List<Map<String, Object>> kept = new ArrayList<>(messages.size());
        boolean placed = false;
        for (int i = 0; i < messages.size(); i++) {
            Map<String, Object> m = messages.get(i);
            if (isOldSummary[i]) {
                continue;
            }
            boolean isSystem = "system".equals(m.get("role"));
            /*
              压缩区间内只保留「真实系统提示词」；inject_* 注入块与旧动态块随水位线一起被覆盖。
             */
            boolean isInjectedSystem = isSystem && isInjectedContextBlock(m);
            if (i < cut && (!isSystem || isInjectedSystem)) {
                if (!placed) {
                    kept.add(summaryMsg);
                    placed = true;
                }
                continue;
            }
            kept.add(m);
        }
        if (!placed) {
            // 压缩区间只有真实系统提示词时，摘要必须插在它之后，不能顶到最前面
            int insertAt = 0;
            for (int i = 0; i < kept.size(); i++) {
                Map<String, Object> m = kept.get(i);
                if (!"system".equals(m.get("role")) || isInjectedContextBlock(m)) {
                    insertAt = i;
                    break;
                }
                insertAt = i + 1;
            }
            kept.add(insertAt, summaryMsg);
        }
        messages.clear();
        messages.addAll(kept);
    }

    /**
     * 判断一条 SYSTEM 消息是否是「上下文注入块」（inject_* 或旧动态块）。
     */
    private static boolean isInjectedContextBlock(Map<String, Object> message) {
        Object messageType = message.get("_messageType");
        if (messageType instanceof String type && type.startsWith("inject_")) {
            return true;
        }
        Object content = message.get("content");
        return content instanceof String text && text.contains("[动态运行时注入]");
    }

    /**
     * 是否为「系统注入的 user 消息」（不是用户真实提问）。
     */
    private static boolean isInjectedUserMessage(Map<String, Object> message) {
        Object typeObj = message.get("_messageType");
        if (!(typeObj instanceof String type) || type.isBlank()) {
            return false;
        }
        return "desktop_inject".equals(type)
                || "supplement_inject".equals(type)
                || type.startsWith("inject_");
    }

    /**
     * 返回「倒数第 protectRounds 条 user 消息」的下标；不足则返回 -1。
     *
     * <p>与 DB 侧 boundary 口径严格一致：压缩区间是 {@code [0, 返回值)}，
     * 因此倒数第 protectRounds 条及之后（共 protectRounds 轮）全部受保护。
     * protectRounds=0 时返回最后一条 user 的下标 —— 保住本轮提问。</p>
     */
    private static int findNthUserFromTailIndex(List<Map<String, Object>> messages, int protectRounds,
                                                boolean[] skip) {
        int target = Math.max(1, protectRounds);
        int found = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (skip != null && i < skip.length && skip[i]) {
                continue;
            }
            if ("user".equals(messages.get(i).get("role")) && !isInjectedUserMessage(messages.get(i))) {
                found++;
                if (found == target) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int textLen(String s) {
        return s == null ? 0 : s.length();
    }

    // ==================== 消息格式转换 ====================

    /**
     * 将 ConversationMessage 列表转为「与真实请求口径一致」的 API 格式消息列表（上下文固定全量）。
     *
     * <p>口径与 {@code ContextBuilder#buildMessagesFromHistory} 一致：历史 reasoning 完整保留，
     * 历史工具结果原样保留。TOOL 消息的工具结果存在 {@code reasoning} 字段
     * （content 通常为 NULL）。</p>
     *
     * @param messages DB 消息（已排序、已应用水位线与摘要）
     * @return API 格式消息列表，与入参逐条对应
     */
    static List<Map<String, Object>> toApiMessages(List<ConversationMessage> messages) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (messages == null) {
            return result;
        }

        for (ConversationMessage msg : messages) {
            Map<String, Object> map = new HashMap<>();
            MessageRole role = msg.getRole();

            // 角色缺失时保底占位，绝不能让条数变少
            if (role == null) {
                map.put("role", "system");
                result.add(map);
                continue;
            }

            map.put("role", role.getValue());

            if (role == MessageRole.TOOL) {
                String content = msg.getReasoning() != null ? msg.getReasoning()
                        : (msg.getContent() != null ? msg.getContent() : "");
                map.put("content", content);
            } else {
                if (msg.getContent() != null) {
                    map.put("content", msg.getContent());
                }
                if (role == MessageRole.ASSISTANT) {
                    if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
                        map.put("tool_calls", msg.getToolCalls());
                    }
                    if (msg.getReasoning() != null) {
                        map.put("reasoning_content", msg.getReasoning());
                    }
                }
            }
            result.add(map);
        }
        return result;
    }

    // ==================== 其他保留的纯工具（供自检/测试调用） ====================

    /** 仅供测试：暴露 COMPACT_ATTEMPTS 常量（= 1 次首次 + 3 次重试） */
    static int compactAttempts() {
        return COMPACT_ATTEMPTS;
    }
}
