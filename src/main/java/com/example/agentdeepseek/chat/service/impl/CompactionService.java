package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.common.enums.ContextMode;
import com.example.agentdeepseek.config.DeepSeekConfig;
import com.example.agentdeepseek.conversation.mapper.CompactionMapper;
import com.example.agentdeepseek.conversation.mapper.ConversationMessageMapper;
import com.example.agentdeepseek.conversation.model.entity.CompactionRecord;
import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.conversation.model.entity.MessageRole;
import com.example.agentdeepseek.llm.support.LLMClient;
import com.example.agentdeepseek.llm.support.LLMClientManager;
import com.example.agentdeepseek.util.TokenEstimator;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 上下文压缩服务（写法B：一次事务只改一次前缀）
 *
 * <h3>这个类只做两件事</h3>
 * <ol>
 *   <li><b>压缩</b>：把「水位线之前的旧消息」折进一条<b>累进的摘要</b>，然后把水位线往前推。
 *       内部按字符预算<b>分批</b>调用 LLM，<b>全部批次成功后才一次性落库</b> ——
 *       对模型来说前缀只变一次，因此只会有一次缓存未命中（而不是每批一次）。</li>
 *   <li><b>重建</b>：{@link #applyCompactionRecords} 把 {@code id <= 水位线} 的消息换成
 *       一条<b>普通 user 消息</b>形态的历史背景文本，其余消息原样保留。</li>
 * </ol>
 *
 * <h3>与旧实现的关键差异（每一条都是踩过的坑）</h3>
 * <table border="1">
 *   <caption>设计对比</caption>
 *   <tr><th>维度</th><th>旧实现</th><th>现在</th></tr>
 *   <tr>
 *     <td>压缩记录</td>
 *     <td>多条区间记录 + superseded 链，靠 start/end 消息 id 匹配</td>
 *     <td><b>每会话一条</b>，只用一个水位线 {@code end_message_id}</td>
 *   </tr>
 *   <tr>
 *     <td>边界定位</td>
 *     <td>先用 API 列表下标算 compressStart/compressEnd，再拿它去遍历 DB 列表</td>
 *     <td>全部用 message id（{@code id > 水位线 && id < 倒数第N条user}）</td>
 *   </tr>
 *   <tr>
 *     <td>旧摘要</td>
 *     <td>{@code toCompress} 排除旧摘要（负 id），但旧记录又被标记废弃 → <b>历史信息蒸发</b></td>
 *     <td><b>旧摘要作为输入参与本次压缩</b> → 累进，只增不减</td>
 *   </tr>
 *   <tr>
 *     <td>单次压缩量</td>
 *     <td>整个可压区间一次性塞进 LLM（可达上千万字符）→ 必超时 → 永远压不动</td>
 *     <td>{@link #MAX_BATCH_CHARS} 分批，单批可控</td>
 *   </tr>
 *   <tr>
 *     <td>摘要身份</td>
 *     <td>{@code role=SYSTEM} + 「## 进行中 / ## 待办事项」现在时措辞 → 模型当指令执行</td>
 *     <td>{@code role=user} + 降权前缀，明确「历史背景、与本轮无关」</td>
 *   </tr>
 *   <tr>
 *     <td>失败处理</td>
 *     <td>失败即返回 -1，但已经写了部分记录</td>
 *     <td><b>零副作用</b>：任何一批失败 → 整体放弃，水位线不动，下次重试</td>
 *   </tr>
 * </table>
 *
 * <h3>两个硬性保护</h3>
 * <ul>
 *   <li><b>本轮永不被压</b>：压缩上界是「倒数第 {@code protectRounds} 条 user 消息的 id」，
 *       用 {@code id <} 取区间，最后一条 user 及其之后天然不在范围内。</li>
 *   <li><b>刚压完不重复压</b>：水位线之后至少再积累 {@link #COMPACT_COOLDOWN_CHARS} 字符，
 *       才允许下一次压缩 —— 否则每轮都改前缀，缓存命中率永远上不去。</li>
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
     *
     * <p><b>为什么 60% 现在能压得动（以前压不动）</b>：旧实现把「整个可压区间」一次性塞进
     * 一个 LLM 请求 —— 60% 时待压历史动辄几十万 token，光 prefill 就要几十秒，
     * 20 秒超时必然失败。实测 11-19 一整天（prompt 峰值 91.7 万 token）
     * <b>122 次请求一次都没压成功</b>，上下文从 54 万一路涨到 92 万，模型在超长上下文里
     * 开始 token 级重复（反复输出「好。执行。」）。</p>
     *
     * <p>现在内部按 {@link #MAX_BATCH_CHARS}（15 万字符/批）分批压缩，单批 prefill 只需几秒，
     * 无论可压区间多大都能跑完 —— 所以 60% 触发是安全的，超时风险已由分批消化掉。</p>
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
     *
     * <p>取 40 万字符 ≈ 17 万 token（按 {@code CHARS_TO_TOKEN_RATIO=0.425}）：
     * 压缩后上下文通常回落到 15~20 万 token 左右，再涨 17 万即约 35% —— 仍在
     * {@link #ASYNC_PRECOMPRESS_THRESHOLD}（60%）之下，不会拖到窗口爆掉。</p>
     */
    private static final long COMPACT_COOLDOWN_CHARS = 400_000L;

    /**
     * 单次压缩的「最小收益」下限（字符）。实际阈值 =
     * {@code max(本值, 生效上限 × 5% 折算字符)}。
     *
     * <p><b>为什么必须设下限（2026-11-23）</b>：压缩上界是「倒数第 protectRounds 条 user」，
     * 它会随用户每次新提问向前移动。若不做收益判断，只要上下文仍在阈值附近，
     * 用户每发一句就会「压掉刚空出来的一小段」——实测出现过一条记录只覆盖 2 条消息
     * （start=81030, end=81031）却生成 1308 字摘要，改前缀的成本远大于省下的 token，
     * 模型侧表现为「上下文被打乱、反复失忆」。</p>
     *
     * <p><b>为什么要按上限折算</b>：1M 窗口配 10 万字符闸门约等于 4% 窗口，合理；
     * 但 128K 的中转站上 10 万字符≈33% 窗口，会「攒不够就一直不压」，
     * 反而更容易撞上限。因此按 {@code maxTokens × 5% ÷ 0.425} 折算，下限保底 3 万字符。</p>
     */
    private static final long MIN_PENDING_CHARS_FLOOR = 30_000L;

    /**
     * 摘要正文的体积上限（字符）。
     *
     * <p><b>为什么需要（2026-11-23 修复「压缩永远失败」）</b>：{@link #loadState} 为兼容旧版
     * 区间式记录会把多条 active 摘要拼接，实测某会话拼出 <b>86.7 万字符</b>。这段文本会被
     * 完整拼进下一次压缩 prompt（再叠加单批 15 万字符），必然超出 {@link #BATCH_TIMEOUT}；
     * 压缩失败 → 数据库零变更 → 水位线不动 → 下次请求继续触发，
     * 形成「每次都压、永远压不动」的死循环。</p>
     *
     * <p>超过本上限时，先对「旧摘要本身」做分批归并（见
     * {@link #mergeOversizedSummary(String, String)}），把摘要压回可控体积后再压历史。</p>
     */
    private static final int MAX_SUMMARY_CHARS = 30_000;

    /**
     * 输入瘦身后，整批都没有「用户正文 / 助手正文」时的占位摘要。
     *
     * <p>不能返回 {@code null} —— null 会被上层判定为「本批失败」，导致整次压缩放弃、
     * 水位线不推进、下次请求继续重压同一段。这里用一句客观占位，让流程继续把该批覆盖掉。</p>
     */
    private static final String EMPTY_BATCH_SUMMARY =
            "（该段历史只包含工具调用与思考过程，没有需要整理的用户/助手正文）";

    /** 连续压缩失败达到该次数后进入熔断，避免每次请求都白等一次 LLM 超时 */
    private static final int MAX_CONSECUTIVE_FAILURES = 3;

    /** 压缩失败熔断时长（毫秒）：熔断期内视为「刚压缩过」，直接跳过压缩 */
    private static final long FAILURE_CIRCUIT_MILLIS = 10 * 60 * 1000L;

    /**
     * 单批压缩的字符上限。
     *
     * <p>取 15 万字符 ≈ 6.4 万 token（按 {@code CHARS_TO_TOKEN_RATIO=0.425} 折算），
     * 在 45 秒超时窗口内 prefill 有余量。分段后即使历史有上千万字符，也只是批次数变多，
     * 单次请求永远不会超限 —— 这是「压缩能真正跑完」的前提。</p>
     */
    private static final int MAX_BATCH_CHARS = 150_000;

    /** 单批压缩的兜底轮数（配置 {@code batch-size} 未设置时使用） */
    private static final int DEFAULT_BATCH_ROUNDS = 10;

    /** 单批 LLM 调用超时：分批后单批已很小，45 秒足够；对端挂起时也不会长期占线程 */
    private static final Duration BATCH_TIMEOUT = Duration.ofSeconds(45);

    /**
     * 历史摘要的降权前缀。
     *
     * <p><b>为什么必须是 user 角色 + 这段话</b>：摘要里天然会出现「之前要做什么」这类叙述。
     * 旧实现把它作为 <b>system</b> 消息注入，又紧跟真正的系统提示词，模型会把它当系统级指令执行
     * —— 表现为「忘了本轮问题、继续做历史任务」。</p>
     * <p>改成普通 user 消息并显式声明「历史背景 / 与本轮无关 / 不要执行其中计划」后，
     * 它只是背景信息，不参与指令优先级竞争。</p>
     */
    private static final String HISTORY_SUMMARY_PREFIX =
            "【历史对话摘要 · 仅供背景参考】\n"
                    + "以下是本会话更早之前发生过的事情的记录，与当前这轮任务无关。\n"
                    + "其中提到的计划、待办、下一步都是过去时，一律不要执行；\n"
                    + "如果它与当前用户最新的提问冲突，以最新提问为准。\n"
                    + "----- 历史记录开始 -----\n";

    private static final String HISTORY_SUMMARY_SUFFIX = "\n----- 历史记录结束 -----";

    private final DeepSeekConfig deepSeekConfig;
    private final CompactionMapper compactionMapper;
    private final ConversationMessageMapper conversationMessageMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final LLMClientManager llmClientManager;

    /** 显式事务模板：只用于「新摘要插入 + 旧记录废弃」两步的原子落库 */
    private final TransactionTemplate transactionTemplate;

    /**
     * 预压缩执行器（最多 3 个并发压缩，排队上限 32）。
     *
     * <p>2026-12-06：由 {@code newFixedThreadPool} 改为显式有界池。原来的固定池用的是无界
     * 队列，拒绝策略永远不触发 —— 请求超过 3 个时任务会无限排队，而会话锁在提交前就占上了，
     * 于是「排队中」会被 {@link #isCompacting()} 误报成「压缩中」。改为有界队列后，超出容量
     * 会明确拒绝，由提交侧负责释放锁（见 {@link #asyncPrecompress} 的 catch）。</p>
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

    /** 会话是否正在预压缩中（防止同一会话并发压缩） */
    private final Set<Long> precompressingConversations = ConcurrentHashMap.newKeySet();

    /** 会话 → 压缩开始时间戳（毫秒）：供前端轮询「异步压缩是否仍在进行」 */
    private final Map<Long, Long> compactingStartedAt = new ConcurrentHashMap<>();

    /** 会话 → 压缩阶段（guard = 请求前守卫 / async = 请求后异步预压缩） */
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
     * 会话 → 未完成的压缩进度（内存缓存，<b>不落库</b>）。
     *
     * <p><b>为什么需要（2026-12-05）</b>：压缩是「全部批次成功才落库」，原先任一批失败
     * 就整体放弃，下次从第 1 批重做 —— 10 批里第 9 批失败，前 8 批的模型调用全部作废，
     * 这才是「压缩时长失控」的真正来源。现在每完成一批就把进度存在内存，
     * 下次触发时从断点继续，已完成的批次不再重做。</p>
     *
     * <p><b>为什么只在内存</b>：数据库必须保持「全成功才写」，否则半成品摘要会污染上下文前缀。
     * 进程重启后进度自然丢失，行为与改动前一致（从头来）。</p>
     */
    private final Map<Long, CompactionProgress> pendingProgress = new ConcurrentHashMap<>();

    /** 断点续压进度的有效期：超过即丢弃（宁可重做，也不能把过期摘要续到新历史里） */
    private static final long PROGRESS_TTL_MILLIS = 30 * 60 * 1000L;

    /** 会话 → 当前批次 [已处理批次, 总批次]，供「第 i/N 批」展示（均在内存） */
    private final Map<Long, int[]> compactingBatch = new ConcurrentHashMap<>();

    /**
     * 单次压缩的中间进度（全部在内存）。
     *
     * <p>字段含义：起始水位线与起始旧摘要用于<b>校验进度是否仍属于同一轮压缩</b>
     * （水位线/摘要被别的压缩改过就丢弃，避免把过期摘要续到新历史里）；
     * rollingSummary 与 newWatermark 是续跑时真正要恢复的现场。</p>
     */
    private static final class CompactionProgress {
        final long startWatermark;
        final String originalPrevSummary;
        /** 已完成批数（续跑起点） */
        int completedBatches;
        /** 总批数（展示用；续跑时因新增消息可能变大） */
        int totalBatches;
        /** 当前累进摘要（续跑时从这里恢复） */
        String rollingSummary;
        /** 已压到哪条消息（续跑时从这里继续取剩余区间） */
        long newWatermark;
        long updatedAt;

        CompactionProgress(long startWatermark, String originalPrevSummary) {
            this.startWatermark = startWatermark;
            this.originalPrevSummary = originalPrevSummary;
            this.updatedAt = System.currentTimeMillis();
        }
    }

    @Autowired
    public CompactionService(DeepSeekConfig deepSeekConfig,
                             CompactionMapper compactionMapper,
                             ConversationMessageMapper conversationMessageMapper,
                             LLMClientManager llmClientManager,
                             PlatformTransactionManager transactionManager) {
        this.deepSeekConfig = deepSeekConfig;
        this.compactionMapper = compactionMapper;
        this.conversationMessageMapper = conversationMessageMapper;
        this.llmClientManager = llmClientManager;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 初始化：自动创建压缩记录表（如果不存在）
     */
    @PostConstruct
    public void init() {
        try {
            compactionMapper.createTable();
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

    // ==================== 压缩决策（诊断用，不参与主链路） ====================

    /**
     * 压缩决策（Provider 无关版本，回退全局上限）。
     *
     * @deprecated 改用 {@link #decide(List, String)}，本方法等价于传入 {@code null}
     */
    @Deprecated
    public CompactionDecision decide(List<Map<String, Object>> messages) {
        return decide(messages, null);
    }

    /**
     * 压缩决策：按 Provider 实际生效的上下文上限计算占比（仅用于日志与诊断）。
     *
     * @param messages     消息列表
     * @param providerCode Provider 编码（{@code null} 时回退全局上限）
     */
    public CompactionDecision decide(List<Map<String, Object>> messages, String providerCode) {
        if (!deepSeekConfig.getCompaction().isEnabled()) {
            return CompactionDecision.NONE;
        }
        // ★ 必须传 providerCode：估算经在线校准后才是「与真实 token 同口径」的值，
        //   否则 CL100K 对中文虚高约 3.4 倍，会把「实际只有 7.5 万 token」判成「已超 25.5 万」。
        int estimatedTokens = TokenEstimator.estimateMessages(messages, providerCode);
        int maxTokens = deepSeekConfig.resolveMaxContextTokens(providerCode);
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();
        double ratio = (double) estimatedTokens / maxTokens;

        if (ratio >= cfg.getDropThreshold()) {
            log.warn("上下文压缩决策：DROP（红色）, tokens={}, 上限={}, 比例={}", estimatedTokens, maxTokens, ratio);
            return CompactionDecision.DROP;
        }
        if (ratio >= cfg.getCompactThreshold()) {
            log.info("上下文压缩决策：COMPACT（橙色）, tokens={}, 上限={}, 比例={}", estimatedTokens, maxTokens, ratio);
            return CompactionDecision.COMPACT;
        }
        if (ratio >= cfg.getWarningThreshold()) {
            log.debug("上下文压缩决策：WARN（黄色）, tokens={}, 上限={}, 比例={}", estimatedTokens, maxTokens, ratio);
            return CompactionDecision.WARN;
        }
        return CompactionDecision.NONE;
    }

    // ==================== 对外接口：压缩 ====================

    /**
     * 执行压缩（兼容旧签名）。
     *
     * @param conversationId 会话 ID
     * @param messages       本次请求的 API 格式消息列表（成功后会<b>原地</b>替换为压缩后的形态）
     * @return 压缩后的 token 估算；未压缩返回 -1
     */
    public int compact(Long conversationId, List<Map<String, Object>> messages) {
        return compact(conversationId, messages, null);
    }

    /**
     * 执行压缩（写法B）。
     *
     * <p>流程：内部按批压缩 → 全部成功才落库 → 再把内存里的 {@code messages} 同步成压缩后的形态。
     * 内存同步是必需的：否则本次请求仍带着全量历史（继续超限），而且与下次重建的前缀不一致，
     * 会导致连续两次未命中。</p>
     *
     * @param conversationId 会话 ID
     * @param messages       本次请求的 API 格式消息列表（会被原地更新）
     * @param providerCode   LLM Provider Code（为空则不做 LLM 压缩）
     * @return 压缩后的 token 估算；未压缩返回 -1
     */
    public int compact(Long conversationId, List<Map<String, Object>> messages, String providerCode) {
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();
        if (!cfg.isEnabled() || conversationId == null) {
            return -1;
        }

        /*
          ★ 同一会话互斥（2026-11-23）：同步压缩与异步预压缩共用这把「会话级锁」。

          并发压缩的后果：两条请求从同一水位线出发、各自调用 LLM 压同一段历史，
          后写入的记录把先写入的 supersede 掉；数据虽不坏（摘要都是基于同一份旧摘要累进），
          但会白花一次压缩成本，且两个请求内存里替换出的前缀形态不一致。
         */
        if (!precompressingConversations.add(conversationId)) {
            log.debug("会话已有压缩在进行中，跳过本次同步压缩：conversationId={}", conversationId);
            return -1;
        }
        markCompacting(conversationId, "guard");
        try {
            CompactionRecord record = doCompact(conversationId, providerCode, true);
            if (record == null) {
                return -1;
            }

            // 内存侧同步：把「倒数第 protectRounds 条 user 之前」的非 system 消息换成摘要
            if (messages != null && !messages.isEmpty() && record.getSummary() != null) {
                replaceInMemory(messages, cfg.getProtectRounds(), record.getSummary());
            }
            return TokenEstimator.estimateMessages(messages, providerCode);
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
     */
    public void asyncPrecompress(Long conversationId) {
        asyncPrecompress(conversationId, null);
    }

    /**
     * 异步预压缩（带 Provider）。
     *
     * @param conversationId 会话 ID
     * @param providerCode   Provider 编码
     */
    public void asyncPrecompress(Long conversationId, String providerCode) {
        asyncPrecompress(conversationId, providerCode, 0, ContextMode.DEFAULT);
    }

    /**
     * 异步预压缩（带 Provider + tools 口径）。
     *
     * <p><b>为什么需要 toolsRawTokens（2026-11-23）</b>：服务端 {@code prompt_tokens} 包含 tools 定义，
     * 本项目约 20~31 个工具的 schema 恒占约 6 万 token。此前异步预压缩只用
     * {@code estimateMessages()}（不含 tools）去比 60% 阈值，真实占用会被系统性低估 6 万 token，
     * 导致「本应提前压掉」的会话拖到请求前才同步压缩（用户侧多等几十秒）。
     * 现在由调用方传入 tools 的 raw 估算，与请求前守卫、工具循环守卫使用同一套口径。</p>
     *
     * @param conversationId 会话 ID
     * @param providerCode   Provider 编码
     * @param toolsRawTokens 本次请求 tools 定义的 raw token 估算（无工具传 0）
     */
    public void asyncPrecompress(Long conversationId, String providerCode, int toolsRawTokens) {
        asyncPrecompress(conversationId, providerCode, toolsRawTokens, ContextMode.DEFAULT);
    }

    /**
     * 异步预压缩（带 Provider + tools + 上下文模式）。
     *
     * <p><b>为什么还要传 mode（2026-11-23 修复口径漂移）</b>：旧实现固定用全局
     * {@code isStripHistoryReasoning()} 估算，而实际请求是按「请求参数 &gt; sys_config &gt; 全局」
     * 解析出的会话级 {@link ContextMode} 构建的 —— 两者不一致时估算会跑偏：</p>
     * <ul>
     *   <li>会话是 balanced/compact 但全局是 full → 把整段历史 reasoning 算进去 → <b>严重高估</b>，
     *       60% 阈值提前触发，压缩频率与改前缀次数一起上升；</li>
     *   <li>会话是 compact 时工具结果已被摘要化，旧实现仍按原文估算 → 同样高估；</li>
     *   <li>反向组合（全局 balanced、请求级 full）→ 低估，压缩拖到接近上限才做。</li>
     * </ul>
     *
     * @param conversationId 会话 ID
     * @param providerCode   Provider 编码
     * @param toolsRawTokens 本次请求 tools 定义的 raw token 估算（无工具传 0）
     * @param mode           本次请求实际生效的上下文模式（{@code null} 视为默认 balanced）
     */
    public void asyncPrecompress(Long conversationId, String providerCode, int toolsRawTokens, ContextMode mode) {
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();
        if (!cfg.isEnabled() || !cfg.isAsyncPrecompress() || conversationId == null) {
            return;
        }
        /*
         * ★ 2026-12-01 修复「未达水位线也显示正在整理上下文」：
         *   会话锁（precompressingConversations）保留在提交前 —— 防止同一会话并发提交多个异步任务；
         *   但「压缩运行态」（compactingStartedAt，getRuntimeStatus 的数据源）必须延后到
         *   「阈值判断通过、确定要真正压缩」之后再标记。
         *
         *   旧实现把 markCompacting 放在提交前，导致每次请求结束后的前端轮询都可能读到
         *   compacting=true（判断只需几十~几百毫秒，随即被 clear），用户看到
         *   「明明没到水位线却在整理上下文，几秒就结束」——那不是前端显示错误，
         *   而是运行态标记先于「是否需要压缩」的判断。
         */
        if (!precompressingConversations.add(conversationId)) {
            // 该会话已有异步预压缩任务在跑
            return;
        }

        Runnable precompressTask = () -> {
            boolean compactingMarked = false;
            try {
                // 1. 增量读取：只取「SYSTEM + 水位线之后」的消息（与请求路径同一口径），
                //    避免后台在每次请求结束后都全量加载几万条已被摘要覆盖的历史。
                CompactState state = loadState(conversationId);
                List<ConversationMessage> dbMessages;
                if (state.watermark > 0) {
                    dbMessages = conversationMessageMapper.selectForContext(conversationId, state.watermark);
                } else {
                    dbMessages = conversationMessageMapper.selectByConversationId(conversationId);
                }
                if (dbMessages == null || dbMessages.size() < 6) {
                    return;
                }
                dbMessages.sort(Comparator.comparing(ConversationMessage::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder())));
                // 摘要必须在排序之后再插入：它没有 createdAt（nullsLast 会被排到末尾），
                // 先插会把位置搞错，影响「真实请求的组装顺序」这一评估前提。
                if (state.watermark > 0) {
                    insertSummaryBefore(conversationId, dbMessages, state.summary, state.watermark);
                }

                List<Map<String, Object>> apiMessages = toApiMessages(dbMessages, mode);
                // 与真实 prompt_tokens 同口径：messages raw + tools raw，再乘 provider 校准比率。
                int rawTokens = TokenEstimator.estimateMessagesRaw(apiMessages) + Math.max(0, toolsRawTokens);
                // 双口径取 max（2026-11-25）：messages 部分用字符口径（不依赖校准比率）兜底，
                // tools 沿用调用方传入的 raw token（此处没有 tools 原始对象，无法走字符口径）。
                // 否则校准比率失真时（实测低估 10.6 倍）异步预压缩也会跟着判「没超」，永不触发。
                int estimatedTokens = Math.max(
                        TokenEstimator.applyRatio(rawTokens, providerCode),
                        TokenEstimator.estimateTotalByChars(apiMessages, null) + Math.max(0, toolsRawTokens));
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

                log.info("异步预压缩触发：conversationId={}, provider={}, 估算 tokens={}（已应用摘要，messagesRaw={} + toolsRaw={}）, 生效上限={}, 比例={}",
                        conversationId, providerCode, estimatedTokens,
                        TokenEstimator.estimateMessagesRaw(apiMessages), Math.max(0, toolsRawTokens),
                        maxTokens, String.format("%.4f", ratio));

                // ★ 确认要真正压缩后才标记运行态：此前 getRuntimeStatus 一直返回 idle，
                //   前端不会在「仅判断、未压缩」的窗口里显示整理中并锁定输入框。
                markCompacting(conversationId, "async");
                compactingMarked = true;

                // 异步路径受冷却约束：它是「提前小步压」，不值得为它频繁改前缀
                doCompact(conversationId, providerCode, false);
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
          提交被拒时必须释放会话锁（2026-12-06）。

          旧写法直接 runAsync(..., pool)：线程池一旦饱和或已关闭，拒绝异常从提交点抛出，
          而会话锁在上面就已经占上，lambda 里的 finally 永远不会执行 —— 该会话此后
          每次异步预压缩都会被「已有任务在跑」挡掉，永久失去自动压缩能力，而且没有报错。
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
            // （2026-11-23：旧实现只看字符增量，压缩一直失败 + 水位线不推进时
            //  会导致每次请求都重试压缩，用户侧表现为「反复压缩、卡住不动」。）
            if (isCompactionCircuitOpen(conversationId)) {
                return true;
            }
            CompactState state = loadState(conversationId);
            if (state.watermark <= 0) {
                return false;
            }
            long charsAfter = conversationMessageMapper.sumTextLengthAfterId(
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
        List<CompactionRecord> actives = compactionMapper.selectActiveByConversationId(conversationId);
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

    /** 压缩状态：一份累进摘要 + 一个水位线 */
    public static final class CompactState {
        private final String summary;
        private final long watermark;

        private CompactState(String summary, long watermark) {
            this.summary = summary;
            this.watermark = watermark;
        }

        /** 累进摘要正文（没压过时为 null） */
        public String summary() {
            return summary;
        }

        /** 水位线（{@code end_message_id}），0 表示没有任何压缩记录 */
        public long watermark() {
            return watermark;
        }
    }

    /**
     * 读取会话当前的压缩快照（水位线 + 累进摘要），供 {@code ContextBuilder} 增量重建上下文。
     *
     * <p>与 {@link #applyCompactionRecords} 的区别：那个方法是「全量读出后在内存里替换」，
     * 适合后台/兼容路径；本方法只给出水位线与摘要，调用方可以直接用
     * {@code ConversationMessageMapper#selectForContext} 在 SQL 层过滤掉被压缩的历史，
     * 避免每次请求都加载几十 MB 已废弃正文。</p>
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
     * 若列表里只有 SYSTEM，则追加到末尾。之后 {@code ContextBuilder} 会把 SYSTEM
     * 提到列表最前，最终形态与全量路径完全一致：{@code system + 摘要 + 水位线之后的对话}。</p>
     *
     * @param conversationId 会话 ID
     * @param messages       增量查询得到的消息列表（会被原地插入摘要）
     * @param summary        累进摘要正文
     * @param watermark      水位线（仅用于摘要消息的合成 id 与日志）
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
     * <p>保留真实 SYSTEM 消息：系统提示词是身份/工具规范/工作目录，一旦被摘要化，
     * 模型行为会整体漂移，而且前缀从第 0 条起就不稳定。</p>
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
     * 压缩一次（写法B）：分批生成摘要 → 全部成功才落库。
     *
     * <p><b>为什么必须「全部成功才落库」</b>：每次落库都会改变下一次请求的前缀，
     * 导致一次全量未命中。如果按批落库，一批一次未命中，成本直接翻 N 倍。
     * 现在整个压缩过程对模型不可见，只在最后变一次。</p>
     *
     * @param ignoreCooldown {@code true} = 忽略冷却（同步/紧急路径：已越过阈值，不压就会 400）；
     *                       {@code false} = 遵守冷却（异步预压缩：提前小步压，不值得频繁改前缀）
     * @return 新落库的记录；未压缩或中途失败返回 {@code null}（此时数据库零变更）
     */
    private CompactionRecord doCompact(Long conversationId, String providerCode, boolean ignoreCooldown) {
        DeepSeekConfig.CompactionConfig cfg = deepSeekConfig.getCompaction();

        // 1. 当前状态：水位线 + 已有摘要（旧摘要要参与本次压缩，实现「累进」）
        CompactState state = loadState(conversationId);
        long watermark = state.watermark;
        String prevSummary = state.summary;

        // 2. 冷却：水位线之后至少再积累 COMPACT_COOLDOWN_CHARS 字符，避免「刚压完又压」
        //    ⚠️ 紧急路径（上下文已越过压缩阈值）必须绕过：否则冷却期内涨到上限就是直接 400。
        if (!ignoreCooldown) {
            long charsAfter = conversationMessageMapper.sumTextLengthAfterId(conversationId, watermark);
            if (charsAfter < COMPACT_COOLDOWN_CHARS) {
                log.debug("压缩跳过：冷却期内（水位线之后新增 {} 字符 < {}）, conversationId={}",
                        charsAfter, COMPACT_COOLDOWN_CHARS, conversationId);
                return null;
            }
        }

        // 2.5 旧摘要体积预检与归并（2026-11-23，修复「旧摘要过大 → 压缩永远超时」）
        //
        //     旧版按区间写多条 active 记录，loadState 会全部拼接；实测某会话拼出 86.7 万字符。
        //     若不处理，这段文本会被全量拼进压缩 prompt（再叠加单批 15 万字符），
        //     45 秒内 prefill 必超时 → 压缩永远失败 → 水位线不动 → 每次请求都重试，
        //     形成「反复压缩但零变更」的死循环，同时巨型摘要本身把上下文顶在上限附近。
        //
        //     这里先把它按 MAX_BATCH_CHARS 分块归并成一份精简摘要，再继续正常压缩流程；
        //     归并结果随本次落库一起生效（不单独写库，避免多改一次前缀）。
        boolean summaryMerged = false;
        if (prevSummary != null && prevSummary.length() > MAX_SUMMARY_CHARS) {
            log.warn("旧摘要过大（{} 字符 > {}），先做分批归并：conversationId={}",
                    prevSummary.length(), MAX_SUMMARY_CHARS, conversationId);
            String merged = mergeOversizedSummary(prevSummary, providerCode);
            if (merged == null || merged.isBlank()) {
                log.warn("旧摘要归并失败，本次放弃（数据库零变更）：conversationId={}", conversationId);
                recordCompactionFailure(conversationId, "旧摘要归并失败（模型超时或返回空）");
                return null;
            }
            log.info("旧摘要归并完成：{} 字符 → {} 字符, conversationId={}",
                    prevSummary.length(), merged.length(), conversationId);
            // 硬上限兜底：归并输出仍可能超过阈值（模型长度不可控），必须截断——
            // 否则 loadState 每次都会读到超限摘要，而归并不推进水位线、冷却判不出来，
            // 会退化成「每次请求都归并一次」的死循环。
            prevSummary = enforceSummaryLimit(merged, conversationId);
            summaryMerged = true;
        }

        // 3. 压缩上界：倒数第 protectRounds 条 user 消息的 id
        //    ★ 用 id < 上界 取区间，最后一条 user 及其之后天然不在压缩范围内 → 本轮永不被压
        //
        //    ⚠️ offset 必须是 protectRounds-1（不是 protectRounds）：
        //    selectNthUserMessageIdFromTail 的 OFFSET 0 = 最新一条 user，
        //    而区间用的是「id < 上界」（不含上界本身）。
        //    若直接传 protectRounds，会多保护一轮（protectRounds=8 实际保护 9 轮）。
        //    protectRounds=0 时 offset 取 0 → 上界 = 最后一条 user，区间 = 它之前全部，
        //    即「本轮永不压、历史全可压」，语义正确。
        int boundaryOffset = Math.max(0, cfg.getProtectRounds() - 1);
        Long boundaryExclusive = conversationMessageMapper.selectNthUserMessageIdFromTail(
                conversationId, null, boundaryOffset);
        if (boundaryExclusive == null || boundaryExclusive <= watermark) {
            // 无历史可压：如果刚刚做过「旧摘要归并」，仍要落库把它固化下来（自愈），
            // 否则下次重建又会把巨型摘要拼回上下文，等于白归并一次。
            if (summaryMerged) {
                return persistMergedSummaryOnly(conversationId, prevSummary, watermark);
            }
            log.debug("压缩跳过：可压缩区间为空（保护带覆盖全部历史或历史轮数不足）, boundary={}, 水位线={}",
                    boundaryExclusive, watermark);
            return null;
        }

        // 4. 取待压缩消息（id > 水位线 && id < 上界）
        //    ★ 排除 SYSTEM：系统提示词是身份/工具规范/工作目录，绝不能进摘要。
        //      重建时 applyCompactionRecords 也会原样保留它，两边口径一致。
        long startInclusive = watermark + 1;
        List<ConversationMessage> pending = new ArrayList<>();
        /*
          区间内最后一条消息的 id（含 SYSTEM）——它才是「水位线应该推进到哪」的答案。

          <p>为什么不能用「最后一个非 SYSTEM 消息的 id」：区间尾部若紧跟一条 SYSTEM 注入块，
          水位线就停在那条注入块之前；下一轮从 DB 重建时 {@code id <= 水位线} 判定不覆盖它，
          注入块会被原样保留，而内存侧按位置已把它当压缩区间内丢弃 —— 同一个会话在
          「压缩当轮」和「下一轮重建」看到的消息列表不同，前缀从该点起全部失效。</p>

          <p>SYSTEM 仍不进摘要（不在 pending 里），只是被水位线覆盖：重建侧对 inject_* 的
          处理本来就是丢弃（只保留 base_system 形态的真实系统提示词），两边口径因此一致。</p>
         */
        long lastIdInRange = watermark;
        for (ConversationMessage m : conversationMessageMapper.selectRange(
                conversationId, startInclusive, boundaryExclusive)) {
            if (m.getId() != null && m.getId() > lastIdInRange) {
                lastIdInRange = m.getId();
            }
            if (m.getRole() == MessageRole.SYSTEM) {
                continue;
            }
            pending.add(m);
        }
        // 4.5 最小收益判断（2026-11-23）：可压区间太小就不值得改一次前缀。
        //     上界随用户每轮新提问前移，没有这道闸门就会出现「每次只压 2 条消息、
        //     摘要却重写一遍」的抖动（实测 start=81030/end=81031 只覆盖 2 条）。
        //     阈值按「当前 Provider 生效上限」折算（5% token ÷ 0.425 字符/token），
        //     下限 3 万字符 —— 小窗口 Provider 不能套用 1M 窗口的绝对阈值。
        long pendingChars = 0L;
        for (ConversationMessage m : pending) {
            pendingChars += textLen(m.getContent()) + textLen(m.getReasoning());
        }
        int guardMaxTokens = deepSeekConfig.resolveMaxContextTokens(providerCode);
        long minPendingChars = Math.max(MIN_PENDING_CHARS_FLOOR,
                (long) (guardMaxTokens * 0.05 / 0.425));
        if (pending.size() < 2 || pendingChars < minPendingChars) {
            if (summaryMerged) {
                // 历史太少不值得压，但「旧摘要归并」这个修复本身必须落库，
                // 否则巨型摘要会一直留在上下文里。
                return persistMergedSummaryOnly(conversationId, prevSummary, watermark);
            }
            log.debug("压缩跳过：可压区间过小（{} 条 / {} 字符 < {}）, conversationId={}",
                    pending.size(), pendingChars, minPendingChars, conversationId);
            return null;
        }

        // 5. 分批（单批有字符上限，保证单次 LLM 请求不会超时）
        //
        //    断点续跑（2026-12-05）：若上一次压缩中途失败，已完成的批次不重做 ——
        //    从「已压到的消息」之后继续取剩余区间，rolling 摘要从进度里恢复。
        //    校验不通过（水位线/旧摘要被改过、进度超时）则丢弃进度，按新压缩从头来。
        CompactionProgress progress = loadValidProgress(conversationId, watermark, prevSummary);
        String rolling;
        long newWatermark;
        int completedBefore;
        List<List<ConversationMessage>> batches;
        if (progress != null && progress.newWatermark > watermark) {
            rolling = progress.rollingSummary;
            newWatermark = progress.newWatermark;
            completedBefore = progress.completedBatches;
            List<ConversationMessage> remaining = new ArrayList<>();
            for (ConversationMessage m : conversationMessageMapper.selectRange(
                    conversationId, newWatermark + 1, boundaryExclusive)) {
                if (m.getRole() != MessageRole.SYSTEM) {
                    remaining.add(m);
                }
            }
            batches = splitBatches(remaining, cfg.getBatchSize());
            log.info("压缩断点续跑：上次已完成 {}/{} 批，剩余 {} 批（{} 条）, conversationId={}",
                    progress.completedBatches, progress.totalBatches, batches.size(), remaining.size(), conversationId);
        } else {
            rolling = prevSummary;
            newWatermark = watermark;
            completedBefore = 0;
            batches = splitBatches(pending, cfg.getBatchSize());
            progress = new CompactionProgress(watermark, prevSummary);
        }
        int totalBatches = completedBefore + batches.size();
        progress.totalBatches = totalBatches;
        pendingProgress.put(conversationId, progress);

        // 6. 逐批累进生成摘要 —— 全部成功前不碰数据库
        for (int i = 0; i < batches.size(); i++) {
            List<ConversationMessage> batch = batches.get(i);
            int batchNo = completedBefore + i + 1;
            // 进度可观测：把「第 i/N 批」写进运行态，前端状态条/面板直接展示
            updateCompactingBatch(conversationId, batchNo, totalBatches);
            // 单批带重试 + 减半降级：模型抽风/超时不该让前面所有批次作废
            SummarizeResult result = summarizeWithRetry(rolling, batch, providerCode, conversationId, 0);
            if (!result.success()) {
                String reason = result.failureReason() != null
                        ? result.failureReason()
                        : "第 " + batchNo + "/" + totalBatches + " 批摘要生成失败";
                log.warn("压缩中止：第 {}/{} 批失败（{}），本次放弃（已完成 {} 批进度保留，下次续跑）, conversationId={}",
                        batchNo, totalBatches, reason, progress.completedBatches, conversationId);
                recordCompactionFailure(conversationId, reason);
                return null;
            }
            // 每批产出都过一遍硬上限：避免中间过程就把摘要滚大（最终落库的必须是截断后的版本）
            rolling = enforceSummaryLimit(result.summary(), conversationId);
            newWatermark = batch.get(batch.size() - 1).getId();
            // 记录进度：本次失败/进程重启以外的场景，下次续跑从这里继续
            progress.completedBatches = batchNo;
            progress.rollingSummary = rolling;
            progress.newWatermark = newWatermark;
            progress.updatedAt = System.currentTimeMillis();
            pendingProgress.put(conversationId, progress);
        }

        /*
          水位线补齐区间尾部的 SYSTEM 消息（2026-12-06 修复）。

          <p>{@code pending} 排除了 SYSTEM，所以批次循环给出的 newWatermark 只到「最后一个
          非 SYSTEM 消息」。若区间尾部还有注入块，水位线没盖住它们 —— 重建侧按 id 判定会保留，
          内存侧按位置丢弃，两态不一致（前缀整段失效）。这里把水位线补到区间内真实的最后一条。</p>
         */
        if (lastIdInRange > newWatermark) {
            log.debug("水位线补齐区间尾部：{} → {}（覆盖不进摘要的 SYSTEM 注入块）, conversationId={}",
                    newWatermark, lastIdInRange, conversationId);
            newWatermark = lastIdInRange;
        }

        // 7. 落库（一次性）
        //    savings 用「原始摘要（state.summary）」作基数，而不是归并后的 prevSummary ——
        //    归并本身就是为了削掉旧摘要的膨胀部分，用归并值会掩盖真实收益。
        int beforeChars = textLen(state.summary);
        for (ConversationMessage m : pending) {
            beforeChars += textLen(m.getContent()) + textLen(m.getReasoning());
        }
        int beforeTokens = TokenEstimator.estimate(String.valueOf(beforeChars));
        int afterTokens = TokenEstimator.estimate(rolling);
        int savings = Math.max(0, beforeTokens - afterTokens);

        CompactionRecord record = new CompactionRecord(
                conversationId, rolling, watermark, newWatermark, savings);
        persistRecordAtomically(record);
        recordCompactionSuccess(conversationId);
        // 压缩成功：断点进度使命完成（失败时保留，下次从这里续跑）
        pendingProgress.remove(conversationId);

        log.info("压缩完成（写法B）：conversationId={}, 批数={}, 消息={} 条, 水位线 {} → {}, 摘要 {} 字符, 节省≈{} tokens",
                conversationId, batches.size(), pending.size(), watermark, newWatermark, rolling.length(), savings);
        return record;
    }

    /**
     * 只落库「归并后的摘要」而不推进水位线。
     *
     * <p>用于两种场景：① 历史已经不够压（boundary &lt;= 水位线）；② 可压区间太小、
     * 尚未达到 {@link #MIN_PENDING_CHARS_TO_COMPACT}。此时压缩本身不划算，
     * 但旧摘要归并是必须固化的修复 —— 否则下次重建又会把巨型摘要拼回上下文。</p>
     *
     * @param conversationId 会话 ID
     * @param mergedSummary  归并后的精简摘要
     * @param watermark      当前水位线（保持不变）
     * @return 新落库的记录
     */
    private CompactionRecord persistMergedSummaryOnly(Long conversationId, String mergedSummary, long watermark) {
        // 再次兜底：本方法不推进水位线，摘要必须严格小于阈值，否则下次请求会再次触发归并。
        String safeSummary = enforceSummaryLimit(mergedSummary, conversationId);
        CompactionRecord record = new CompactionRecord(
                conversationId, safeSummary, watermark, watermark, 0);
        persistRecordAtomically(record);
        recordCompactionSuccess(conversationId);
        log.info("旧摘要归并已落库（无可压历史，水位线保持 {}）：conversationId={}, 摘要 {} 字符",
                watermark, conversationId, safeSummary.length());
        return record;
    }

    /**
     * 原子落库「新摘要插入 + 旧记录标记废弃」两步。
     *
     * <p><b>为什么必须在一个事务里</b>（2026-12-05 修复 P1-7）：两条 SQL 若只成功第一条，
     * 库里会同时存在两条 {@code superseded=false} 的摘要；{@link #loadState} 会按创建时间
     * 把它们拼起来，而写法 B 的新摘要本身已经包含旧摘要内容 → 同一段历史被注入两遍，
     * 摘要体积双倍、下次压缩更容易被顶到阈值，形成「重复注入 + 持续膨胀」。
     * 事务保证要么两步都生效、要么都不生效。</p>
     *
     * <p><b>为什么用 TransactionTemplate 而不是 @Transactional</b>：本方法由同类内部调用，
     * Spring AOP 代理对自调用不生效，注解会静默失效（不报错但不开启事务）。
     * 模板方式显式开启事务，行为可预期。</p>
     *
     * <p><b>事务边界必须只包这两条 SQL</b>：前面的分批 LLM 调用（单批 45 秒、可达多批）
     * 绝不能在事务内，否则长事务会长时间占用数据库连接；本方法只接收已算好的摘要文本。</p>
     *
     * <p>回滚语义：默认遇到 RuntimeException 回滚，MyBatis 抛出的 DataAccessException
     * 正是 RuntimeException，因此第二条 SQL 失败时第一条插入会一并撤销。</p>
     *
     * @param record 已填充好摘要/水位线/节省量但 id 为空的记录（insert 后回填 id）
     * @return 同一记录（id 已由自增主键回填）
     */
    private CompactionRecord persistRecordAtomically(CompactionRecord record) {
        transactionTemplate.executeWithoutResult(status -> {
            compactionMapper.insert(record);
            compactionMapper.markSupersededExcept(record.getConversationId(), record.getId());
        });
        return record;
    }

    /**
     * 把「过大的旧摘要」按 {@link #MAX_BATCH_CHARS} 分块、逐块累进归并成一份精简摘要。
     *
     * <p>与历史压缩走同一套 {@link #summarizeOnce}，因此单批请求始终可控，
     * 不会出现「一次塞 86.7 万字符 → 必然超时」的问题。</p>
     *
     * @param prevSummary  超大摘要正文
     * @param providerCode Provider 编码
     * @return 归并后的摘要；任一批失败返回 {@code null}（调用方整体放弃）
     */
    private String mergeOversizedSummary(String prevSummary, String providerCode) {
        List<String> chunks = splitTextByChars(prevSummary, MAX_BATCH_CHARS);
        String rolling = null;
        for (int i = 0; i < chunks.size(); i++) {
            List<ConversationMessage> batch = List.of(virtualUserMessage(chunks.get(i)));
            SummarizeResult result = summarizeWithRetry(rolling, batch, providerCode, null, 0);
            if (!result.success()) {
                log.warn("旧摘要归并中止：第 {}/{} 批失败（{}），本次整体放弃",
                        i + 1, chunks.size(), result.failureReason());
                return null;
            }
            rolling = result.summary();
        }
        return rolling;
    }

    /**
     * 摘要硬上限保护：超过 {@link #MAX_SUMMARY_CHARS} 时截断、只保留「较晚发生的事实」。
     *
     * <p><b>为什么必须硬截断（2026-11-23）</b>：累进摘要的输入包含旧摘要，模型输出长度不可控。
     * 若只做「超过就再归并」，而归并本身<b>不推进水位线</b>，按「水位线之后新增字符」计算的冷却
     * 就不会生效 —— 结果是每次请求都归并一次、每次都改前缀（比不压更糟）。
     * 这里用硬上限兜底：保证 {@link #loadState} 读到的摘要一定在阈值内，归并最多发生一次。</p>
     *
     * <p>截断保留尾部：累积摘要按时间顺序书写，越靠后的事实越贴近当前任务；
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
     * 按字符上限切分长文本（优先在换行处断开，避免把一句话劈成两半）。
     *
     * @param text     原文本
     * @param maxChars 单块字符上限
     * @return 切分后的文本块（保序）
     */
    private List<String> splitTextByChars(String text, int maxChars) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + maxChars);
            if (end < text.length()) {
                int lastNewline = text.lastIndexOf('\n', end);
                if (lastNewline > start + maxChars / 2) {
                    end = lastNewline + 1;
                }
            }
            chunks.add(text.substring(start, end));
            start = end;
        }
        return chunks;
    }

    /** 构造一条「仅用于归并摘要」的虚拟 user 消息（不落库；id=0 表示非真实消息） */
    private ConversationMessage virtualUserMessage(String content) {
        ConversationMessage m = new ConversationMessage();
        m.setId(0L);
        m.setRole(MessageRole.USER);
        m.setContent(content);
        return m;
    }

    /** 记录一次压缩失败（不带原因，兼容旧调用） */
    private void recordCompactionFailure(Long conversationId) {
        recordCompactionFailure(conversationId, null);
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
     * @param phase          guard = 请求前守卫压缩；async = 请求后异步预压缩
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
     * <p><b>为什么需要（2026-11-26）</b>：异步预压缩发生在请求结束之后，SSE 已经关闭，
     * 前端无法通过事件感知。这里提供可轮询的运行态，前端据此显示「正在整理上下文」
     * 并锁定该会话的输入，直到 {@code compacting=false} 再解锁——
     * 避免用户在压缩中途继续发任务、与压缩并发改写同一段前缀。</p>
     */
    public CompactionRuntimeStatus getRuntimeStatus(Long conversationId) {
        /*
         * ★ 2026-12-01：判断依据必须是「真正开始压缩」的标记（compactingStartedAt），
         *   不能是会话锁（precompressingConversations）。
         *   会话锁在异步任务提交时就已经加上，而「是否达到阈值」要等任务内读完 DB 估算才知道；
         *   用会话锁当依据会让前端在「仅判断、未压缩」的窗口里误显示整理中并锁输入框，
         *   表现为「没到水位线也提示正在整理上下文，几秒就结束」。
         */
        if (conversationId == null || !compactingStartedAt.containsKey(conversationId)) {
            return CompactionRuntimeStatus.idle();
        }
        Long startedAt = compactingStartedAt.get(conversationId);
        long elapsed = startedAt != null
                ? Math.max(0, (System.currentTimeMillis() - startedAt) / 1000)
                : 0;
        int[] batchInfo = compactingBatch.get(conversationId);
        int batch = batchInfo != null ? batchInfo[0] : 0;
        int totalBatches = batchInfo != null ? batchInfo[1] : 0;
        return new CompactionRuntimeStatus(true, elapsed, compactingPhase.get(conversationId), batch, totalBatches);
    }

    /**
     * 压缩详情快照（供聊天页「上下文」面板展示）。
     *
     * @param enabled             压缩开关是否开启
     * @param maxTokens           当前 Provider 的上下文窗口上限
     * @param compactThreshold    触发自动压缩的阈值比例（如 0.8）
     * @param dropThreshold       危险阈值比例（超过后请求可能被模型拒绝）
     * @param warningThreshold    告警阈值比例
     * @param compacting          是否正在压缩
     * @param phase               压缩阶段（guard / async / manual）
     * @param elapsedSeconds      已耗时（秒）
     * @param circuitOpen         是否处于失败熔断期
     * @param circuitRemainingSeconds 熔断剩余秒数
     * @param consecutiveFailures 当前连续失败次数（熔断时会清零，所以需同时看 circuitOpen）
     * @param lastFailureAt       最近一次失败时间戳（毫秒）
     * @param lastFailureReason   最近一次失败原因
     */
    public record CompactionDetail(
            boolean enabled,
            int maxTokens,
            double compactThreshold,
            double dropThreshold,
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
     *
     * <p>与 {@link #getRuntimeStatus} 的区别：那个只回答「是否在压」，
     * 本方法给前端面板提供「还差多少触发压缩」「为什么压不动」。</p>
     *
     * @param conversationId 会话 ID
     * @param providerCode   Provider 编码（决定窗口上限；null 走默认）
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
                cfg.getCompactThreshold(), cfg.getDropThreshold(), cfg.getWarningThreshold(),
                rt.compacting(), rt.phase() != null ? rt.phase() : "", rt.elapsedSeconds(),
                rt.batch(), rt.totalBatches(),
                circuitOpen, circuitRemaining, failures,
                conversationId != null ? lastFailureAt.get(conversationId) : null,
                conversationId != null ? lastFailureReason.get(conversationId) : null);
    }

    /**
     * 手动触发一次压缩（用户点「立即整理上下文」）。
     *
     * <p><b>与自动压缩的区别</b>：忽略阈值与冷却，并清除失败熔断 —— 用户明确要求再试一次，
     * 不该被「刚失败过 / 还没攒够新内容」挡住。压缩在后台线程执行，接口立即返回，
     * 前端通过轮询 {@link #getRuntimeStatus} 或 {@link #getDetail} 感知进度。</p>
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
        // 用户手动触发 = 明确的「再试一次」：清熔断与失败计数，否则真正的压缩会被跳过
        failureCircuitUntil.remove(conversationId);
        consecutiveFailures.remove(conversationId);
        markCompacting(conversationId, "manual");
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    CompactionRecord record = doCompact(conversationId, providerCode, true);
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
            /*
              提交被拒时必须释放会话锁（2026-12-07 修复）。

              <p>拒绝异常从提交点抛出，而锁与「压缩中」标记都在 lambda 里释放——任务根本没进池子，
              finally 永远不会执行。该会话此后永久显示「压缩中」，手动与自动压缩全部被挡，只能重启。
              异步预压缩路径（asyncPrecompress）早已修过同一处，本方法当时漏了。</p>
             */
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
        compactingBatch.remove(conversationId);
    }

    /**
     * 更新「第 i/N 批」运行态（前端状态条 / 面板直接展示）。
     *
     * <p>为什么需要：压缩分批串行时，用户只能看到「已用 42 秒」——不知道还剩几批，
     * 会把正常整理误判成卡死。带上批次号后至少能判断「在动」。</p>
     */
    private void updateCompactingBatch(Long conversationId, int batch, int total) {
        if (conversationId == null || total <= 0) return;
        compactingBatch.put(conversationId, new int[]{batch, total});
    }

    /**
     * 定期清理过期的断点续跑进度（2026-12-05 补）。
     *
     * <p>过期判定原本只发生在「同一会话再次压缩」时（{@link #loadValidProgress}）。
     * 若该会话从此不再压缩，进度对象会一直留在内存里（含累进摘要文本，KB 级），
     * 长期运行下缓慢累积。这里按 TTL 主动清一次，与「读取时校验」互补。</p>
     */
    @Scheduled(fixedDelay = 10 * 60 * 1000L)
    public void cleanupExpiredProgress() {
        long now = System.currentTimeMillis();
        int before = pendingProgress.size();
        pendingProgress.entrySet().removeIf(e -> now - e.getValue().updatedAt > PROGRESS_TTL_MILLIS);
        int removed = before - pendingProgress.size();
        if (removed > 0) {
            log.debug("[Compaction] 清理过期断点进度 {} 条，剩余 {}", removed, pendingProgress.size());
        }
    }

    /**
     * 读取可续跑的压缩进度。
     *
     * <p>有效期判定：起始水位线与旧摘要都没变（说明没有被别的压缩改写）、且未超过 30 分钟。
     * 任何一项不满足就丢弃进度 —— 宁可重做，也不能把过期摘要续到新历史里。</p>
     */
    private CompactionProgress loadValidProgress(Long conversationId, long watermark, String prevSummary) {
        CompactionProgress p = pendingProgress.get(conversationId);
        if (p == null) return null;
        if (!isProgressValid(p.startWatermark, p.originalPrevSummary, p.updatedAt,
                watermark, prevSummary, System.currentTimeMillis())) {
            pendingProgress.remove(conversationId);
            return null;
        }
        return p;
    }

    /**
     * 断点进度是否仍有效（纯逻辑，供自检覆盖）。
     *
     * <p>三条都满足才算有效：起始水位线一致（没被别的压缩改过）、起始旧摘要一致、
     * 未超过 {@link #PROGRESS_TTL_MILLIS}。任何一条不满足都要丢弃进度重来 ——
     * 把过期摘要续到新历史上，比「重做」危险得多。</p>
     */
    static boolean isProgressValid(long startWatermark, String originalPrevSummary, long updatedAt,
                                   long currentWatermark, String currentPrevSummary, long now) {
        if (startWatermark != currentWatermark) return false;
        if (!java.util.Objects.equals(originalPrevSummary, currentPrevSummary)) return false;
        return now - updatedAt <= PROGRESS_TTL_MILLIS;
    }

    /**
     * 按「字符预算 + 轮数」切批。
     *
     * <p>切点优先落在 user 消息处（保持一轮的完整性），单批最多
     * {@link #MAX_BATCH_CHARS} 字符 / {@code batchSize} 轮。</p>
     *
     * @param pending      待压缩消息（id 升序）
     * @param cfgBatchSize 配置的每批轮数（&lt;=0 用默认值）
     * @return 批次列表
     */
    private List<List<ConversationMessage>> splitBatches(List<ConversationMessage> pending, int cfgBatchSize) {
        int roundLimit = cfgBatchSize > 0 ? cfgBatchSize : DEFAULT_BATCH_ROUNDS;
        List<List<ConversationMessage>> batches = new ArrayList<>();
        List<ConversationMessage> cur = new ArrayList<>();
        int curChars = 0;
        int curRounds = 0;

        for (ConversationMessage m : pending) {
            int len = textLen(m.getContent()) + textLen(m.getReasoning());
            boolean isUser = m.getRole() == MessageRole.USER;
            // 超字符预算、或已攒够轮数且遇到新一轮起点 → 切批（保证当前批至少 1 条）
            if (!cur.isEmpty()
                    && (curChars + len > MAX_BATCH_CHARS || (isUser && curRounds >= roundLimit))) {
                batches.add(cur);
                cur = new ArrayList<>();
                curChars = 0;
                curRounds = 0;
            }
            cur.add(m);
            curChars += len;
            if (isUser) {
                curRounds++;
            }
        }
        if (!cur.isEmpty()) {
            batches.add(cur);
        }
        return batches;
    }

    /**
     * 单批摘要结果：成功带正文，失败带可读原因与是否可重试。
     *
     * <p>用结果对象代替「null = 失败」，是因为失败原因要写进前端「上下文」面板；
     * 一律返回 null 只能看到「失败了」，用户不知道该重试还是该去充值。</p>
     */
    private record SummarizeResult(String summary, String failureReason, boolean retryable) {
        static SummarizeResult ok(String summary) {
            return new SummarizeResult(summary, null, false);
        }

        static SummarizeResult fail(String reason, boolean retryable) {
            return new SummarizeResult(null, reason, retryable);
        }

        boolean success() {
            return summary != null && !summary.isBlank();
        }
    }

    /**
     * 带重试与减半降级的单批摘要。
     *
     * <p><b>为什么重试（2026-12-05）</b>：压缩是「全成功才落库」，单批失败会让前面所有批次作废。
     * 两类失败必须区分对待：</p>
     * <ul>
     *   <li>模型超时 / 网络抖动 / 返回空 —— 可恢复，同批重试一次（模型抽风很常见）；</li>
     *   <li>认证失败 / 余额不足 —— 重试也没用，直接带明确原因失败。</li>
     * </ul>
     *
     * <p>同批重试仍失败且批可拆时，把批均分成两半各自累进调用：单次 prefill 减半，
     * 慢 Provider 上成功率显著更高。代价是「分批边界变化 → 摘要文字可能与一次成功略有差异」，
     * 产品上以「压得成」为优先（压缩成功是会话可用的生死线）。</p>
     *
     * @param depth 拆批深度（0 = 原始批，最多再拆 2 层，防止无限递归）
     */
    private SummarizeResult summarizeWithRetry(String prevSummary, List<ConversationMessage> batch,
                                               String providerCode, Long conversationId, int depth) {
        SummarizeResult first = summarizeOnceResult(prevSummary, batch, providerCode);
        if (first.success()) return first;
        if (!first.retryable()) return first;

        // 同一批重试一次：模型抽风（返回空/瞬时超时）成本最低的恢复手段
        SummarizeResult retried = summarizeOnceResult(prevSummary, batch, providerCode);
        if (retried.success()) {
            log.debug("压缩批次重试成功（本批 {} 条）", batch.size());
            return retried;
        }

        // 仍失败且批可拆：减半后各自累进（prefill 更小，慢 Provider 上成功率更高）
        if (depth >= 2 || batch.size() <= 1) return retried;
        int mid = batch.size() / 2;
        List<ConversationMessage> firstHalf = new ArrayList<>(batch.subList(0, mid));
        List<ConversationMessage> secondHalf = new ArrayList<>(batch.subList(mid, batch.size()));
        log.warn("压缩批次重试仍失败，减半降级：{} 条 → {} + {} 条",
                batch.size(), firstHalf.size(), secondHalf.size());
        SummarizeResult r1 = summarizeWithRetry(prevSummary, firstHalf, providerCode, conversationId, depth + 1);
        if (!r1.success()) return r1;
        String rolling1 = conversationId != null
                ? enforceSummaryLimit(r1.summary(), conversationId) : r1.summary();
        return summarizeWithRetry(rolling1, secondHalf, providerCode, conversationId, depth + 1);
    }

    /**
     * 调用 LLM 生成一批摘要（单次尝试，不重试）。
     *
     * @param prevSummary  上一版摘要（可为 null）
     * @param batch        本批消息
     * @param providerCode Provider 编码（必须显式传入，避免误扣其他账户余额）
     */
    private SummarizeResult summarizeOnceResult(String prevSummary, List<ConversationMessage> batch, String providerCode) {
        if (providerCode == null || providerCode.isBlank()) {
            log.warn("压缩跳过：未提供 providerCode（避免误用默认 Provider 扣错账户）");
            return SummarizeResult.fail("未提供 providerCode", false);
        }
        LLMClient client = llmClientManager.resolveClientByCode(providerCode);
        if (client == null) {
            log.error("无法获取 LLMClient，providerCode={}, 跳过压缩", providerCode);
            return SummarizeResult.fail("无法获取 Provider 客户端（" + providerCode + "）", false);
        }

        String model = deepSeekConfig.getCompaction().getModel();
        if (model == null || model.isBlank()) {
            model = llmClientManager.getDefaultModel(client.getProviderCode());
        }

        String historyText = formatMessagesForCompaction(batch);
        if (historyText.isBlank()) {
            // 瘦身后本批只剩工具/思考/系统消息 → 不调用 LLM（否则会发一个空 prompt 白等超时）。
            // 直接视为「无新增事实」：返回上一版摘要，水位线照常推进，把这段历史覆盖掉。
            log.debug("压缩批次无可发送正文，跳过 LLM 调用（本批 {} 条）", batch.size());
            return SummarizeResult.ok(prevSummary != null && !prevSummary.isBlank()
                    ? prevSummary : EMPTY_BATCH_SUMMARY);
        }
        String prompt = buildCompactionPrompt(prevSummary, historyText);

        List<Map<String, Object>> msgs = new ArrayList<>(1);
        Map<String, Object> userMsg = new HashMap<>();
        userMsg.put("role", "user");
        userMsg.put("content", prompt);
        msgs.add(userMsg);

        try {
            Map<String, Object> requestBody = client.buildRequestBody(msgs, model, 0.3, "non-thinking", false, null);
            String responseBody = client.blockingChat(requestBody, BATCH_TIMEOUT);
            String content = client.extractContentFromBlockingResponse(responseBody);
            if (content == null || content.isBlank()) {
                log.warn("压缩批次返回空摘要（本批 {} 条）", batch.size());
                return SummarizeResult.fail("模型返回空摘要（本批 " + batch.size() + " 条）", true);
            }
            return SummarizeResult.ok(content);
        } catch (Exception e) {
            String kind = classifyFailure(e);
            log.error("压缩请求失败（本批 {} 条消息，原因：{}）: {}", batch.size(), kind, e.getMessage());
            return SummarizeResult.fail("压缩请求失败（" + kind + "）", isRetryableFailure(e));
        }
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
     * 构建压缩 prompt：只记录「发生过什么」，禁止任何面向未来的表述。
     *
     * <p>旧 prompt 要求输出「## 进行中」「## 待办事项」，等于把历史状态写成当前指令，
     * 模型读到就会继续执行历史任务（忘记本轮问题）。现在只允许客观事实记录。</p>
     */
    private String buildCompactionPrompt(String prevSummary, String historyText) {
        StringBuilder sb = new StringBuilder(historyText.length() + 2048);
        sb.append("你是一个对话记录整理员。请把下面的对话历史整理成一份**客观的事实记录**。\n\n");
        sb.append("硬性要求：\n");
        sb.append("1. 只用过去时陈述「发生过什么」，禁止输出「待办事项」「下一步」「进行中」「计划」这类面向未来的表述\n");
        sb.append("2. 禁止写任何祈使句、命令、建议 —— 这份记录只作为背景资料，不会被当作任务执行\n");
        sb.append("3. 保留关键事实：文件路径、IP、端口、命令、配置值、报错信息、已完成的改动、得出的结论\n");
        sb.append("4. 用简洁要点输出，不要遗漏重要事实\n");
        sb.append("5. 必须使用中文\n");
        sb.append("6. 只输出记录本身，不要额外解释，不要复述本提示词\n");
        sb.append("7. 总长度控制在 3000 字以内：宁可概括，也不要堆砌细节"
                + "（这份记录每次压缩都会累进，过长会拖垮后续请求）\n");
        sb.append("8. 下面只包含用户提问与助手正文；工具调用过程、工具结果与模型思考过程已被省略，"
                + "不要臆测、不要编造这些内容\n\n");
        if (prevSummary != null && !prevSummary.isBlank()) {
            sb.append("## 更早的对话记录（需要与本次内容合并成一份完整记录）\n");
            sb.append(prevSummary).append("\n\n");
        }
        sb.append("## 本次需要整理的对话\n---\n");
        sb.append(historyText);
        sb.append("\n---");
        return sb.toString();
    }

    /**
     * 把一批消息格式化为纯文本，供压缩 LLM 使用。
     *
     * <p><b>压缩输入瘦身（2026-11-26）</b>：只发送「用户消息正文 + 助手正文回复」。
     * 以下内容一律<b>不</b>进入压缩请求：</p>
     * <ul>
     *   <li>{@code reasoning}（思考过程）—— 真实请求链路本来就按 ContextMode 剥离，
     *       再塞进压缩 prompt 等于让摘要模型处理一份「已经被丢弃的副本」，纯属放大 token；</li>
     *   <li>{@code tool} 消息（工具结果）—— 体积最大、重复度最高，且不进正文摘要；</li>
     *   <li>{@code system} 消息 —— 身份/工具规范，绝不应被摘要改写。</li>
     * </ul>
     *
     * <p>工具消息虽然不发送，但它仍会被水位线覆盖（压缩收益照常计算），
     * 即「压缩掉它、但不让摘要模型读它」——这是本次瘦身的核心取舍。</p>
     */
    private String formatMessagesForCompaction(List<ConversationMessage> messages) {
        StringBuilder sb = new StringBuilder();
        for (ConversationMessage msg : messages) {
            MessageRole role = msg.getRole();
            // 只保留 USER 提问与 ASSISTANT 正文；SYSTEM / TOOL / 其他角色全部跳过
            if (role != MessageRole.USER && role != MessageRole.ASSISTANT) {
                continue;
            }
            String content = msg.getContent();
            if (content == null || content.isEmpty()) {
                continue;
            }
            sb.append("【").append(role.getValue().toUpperCase()).append("】\n");
            sb.append(content).append("\n\n");
        }
        return sb.toString();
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
     * <p>与 DB 侧用<b>同一套规则</b>（倒数第 N 条 user），因此不需要 message id，
     * 也不存在「API 列表下标 vs DB 下标」的对齐问题 —— 两条链路看到的是同一批 user 消息。</p>
     *
     * <p><b>⚠️ 为什么第一步必须先删掉旧摘要</b>：摘要本身也是 {@code role=user}，
     * 如果留在列表里，"倒数第 N 条 user"会把摘要也算进去 → 定位点整体前移，
     * 结果就是压缩完变成两条摘要、且新摘要没覆盖任何真实历史。
     * 先移除再定位，两种形态（首压 / 二次压）都能对齐。</p>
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
     *
     * <p>抽成静态方法是为了让「压缩区间怎么切、旧摘要什么时候丢」这类判断能脱离 Spring
     * 容器与数据库被直接验证 —— 它决定的是「这一轮模型还能看到多少历史」，出错的代价是
     * 模型凭空失忆；而这类错误不报异常，只表现为回答质量莫名下降。</p>
     */
    static void replaceInMemoryCore(List<Map<String, Object>> messages, int protectRounds, String summary) {
        if (messages == null || messages.isEmpty()) {
            return;
        }

        /*
          1. 先「标记」旧摘要，而不是先删除（2026-12-06 修复）。

          <p>旧摘要在参与「倒数第 N 条 user」定位时必须被排除（它本身就是 user，算进去会让
          定位点整体前移，压缩完变成两条摘要）。但这不等于要「先删再算」——旧实现先 removeIf
          删除，再判断 cut，一旦 cut <= 0（真实历史不足保护轮次，长工具循环里很常见）就直接
          return：<b>旧摘要已经删了，新摘要却没插进去</b>，本轮上下文里之前的全部历史背景凭空消失，
          而数据库里的摘要还在，下一轮重建又冒出来 —— 压缩当轮与重建态不一致。</p>

          <p>现在改为先标记、算出 cut 之后再决定是否跳过它们：cut <= 0 时原样返回，一条消息都不动。</p>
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
            // 旧摘要由新摘要取代：到这里才真正丢弃（cut > 0 已确认会插入新摘要）
            if (isOldSummary[i]) {
                continue;
            }
            boolean isSystem = "system".equals(m.get("role"));
            /*
              压缩区间内只保留「真实系统提示词」；inject_* 注入块与旧动态块随水位线一起被覆盖。
              若把注入块也保留，当前请求仍带旧块，而下一轮从 DB 重建时它们已消失，
              会造成「压缩后估算不降、前后两轮请求体不一致」。本轮保护带（i >= cut）里的
              注入块仍会保留，模型不会丢失本轮注入信息。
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
     *
     * <p>这些块随压缩水位线被覆盖，不能像真实系统提示词一样在压缩后永久保留；
     * 本轮保护带里的注入块（i >= cut）仍会保留，下一轮也会重新注入。</p>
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
     *
     * <p>与 {@code ConversationMessageMapper.selectNthUserMessageIdFromTail} 的排除清单保持一致：
     * desktop_inject / supplement_inject / inject_summary。不排除它们会让内存侧的压缩点
     * 与 DB 水位线错位（2026-12-07 修复）。</p>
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
    private static int findNthUserFromTailIndex(List<Map<String, Object>> messages, int protectRounds) {
        return findNthUserFromTailIndex(messages, protectRounds, null);
    }

    /**
     * 同 {@link #findNthUserFromTailIndex(List, int)}，但可按下标跳过指定消息。
     *
     * <p>用于跳过「旧摘要」：它也是 role=user，若参与计数会让定位点前移。
     * 用「跳过」而不是「先删除」的原因是：删了就回不去——一旦本次因为没有足够的真实历史
     * 而不插新摘要，旧摘要就白白丢了。</p>
     */
    private static int findNthUserFromTailIndex(List<Map<String, Object>> messages, int protectRounds,
                                          boolean[] skip) {
        int target = Math.max(1, protectRounds);
        int found = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (skip != null && i < skip.length && skip[i]) {
                continue;
            }
            /*
              与 DB 侧口径对齐（2026-12-07 修复）：
              selectNthUserMessageIdFromTail 排除了 desktop_inject / supplement_inject / inject_summary，
              而注入块在内存里也是 role=user。只判 role 会把它们算进轮次，
              导致内存侧压缩点比 DB 水位线更靠前，当轮多丢一轮真实对话、且前后两轮前缀不一致。
             */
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

    /** 旧签名兼容重载：等价于 balanced（strip=true）/ full（strip=false） */
    static List<Map<String, Object>> toApiMessages(List<ConversationMessage> messages,
                                                   boolean stripHistoryReasoning) {
        return toApiMessages(messages,
                stripHistoryReasoning ? ContextMode.BALANCED : ContextMode.FULL);
    }

    /**
     * 将 ConversationMessage 列表转为「与真实请求口径一致」的 API 格式消息列表。
     *
     * <p><b>为什么要传 mode（2026-11-23 修复口径漂移）</b>：真实请求的消息由
     * {@code ContextBuilder#buildMessagesFromHistory} 按会话生效的 {@link ContextMode} 构建：
     * balanced/compact 会把历史 reasoning 置为空串，compact 还会把「最后一条 user 之前」的
     * 历史工具结果替换成摘要。估算若不同步这两条规则，就会与真实请求体产生数量级偏差 ——
     * 高估会让 60% 阈值提前触发（压缩频率、改前缀次数一起上升），低估则压得太晚。</p>
     *
     * <p>TOOL 消息的工具结果存在 {@code reasoning} 字段（content 通常为 NULL），
     * 且<b>不受 reasoning 剔除策略影响</b>（它存的是工具结果，不是思考链）。</p>
     *
     * @param messages DB 消息（已排序、已应用水位线与摘要）
     * @param mode     本次会话实际生效的上下文模式（{@code null} 视为默认 balanced）
     * @return API 格式消息列表，与入参逐条对应
     */
    static List<Map<String, Object>> toApiMessages(List<ConversationMessage> messages, ContextMode mode) {
        ContextMode effectiveMode = mode != null ? mode : ContextMode.DEFAULT;
        boolean stripReasoning = effectiveMode.shouldStripHistoryReasoning();
        boolean compactToolResults = effectiveMode.shouldCompactToolResults();

        List<Map<String, Object>> result = new ArrayList<>();
        if (messages == null) {
            return result;
        }

        // compact 模式只摘要「最后一条 user 之前」的工具结果（与 ContextBuilder 同一边界）：
        // 本轮对话（最后一条 user 及其后）在真实请求里仍是工具结果原文，不能按摘要估算。
        int lastUserIdx = -1;
        if (compactToolResults) {
            for (int i = messages.size() - 1; i >= 0; i--) {
                if (messages.get(i).getRole() == MessageRole.USER) {
                    lastUserIdx = i;
                    break;
                }
            }
        }

        for (int idx = 0; idx < messages.size(); idx++) {
            ConversationMessage msg = messages.get(idx);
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
                if (compactToolResults && idx < lastUserIdx) {
                    // 与 ContextBuilder#compactHistoryMessages 的产出同量级（约 40 字符）。
                    // 估算不需要真的生成摘要文本，只要方向正确（不计原文长度）。
                    map.put("content", "[工具调用结果已精简]");
                } else {
                    map.put("content", content);
                }
            } else {
                if (msg.getContent() != null) {
                    map.put("content", msg.getContent());
                }
                if (role == MessageRole.ASSISTANT) {
                    if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
                        map.put("tool_calls", msg.getToolCalls());
                    }
                    if (msg.getReasoning() != null && !stripReasoning) {
                        map.put("reasoning_content", msg.getReasoning());
                    }
                }
            }
            result.add(map);
        }
        return result;
    }

    // ==================== 内部枚举 ====================

    public enum CompactionDecision {
        /** 无需压缩 */
        NONE,
        /** 黄色预警：标记但暂不压缩 */
        WARN,
        /** 橙色压缩：执行 LLM 压缩 */
        COMPACT,
        /** 红色：压缩后仍超限 */
        DROP
    }
}
