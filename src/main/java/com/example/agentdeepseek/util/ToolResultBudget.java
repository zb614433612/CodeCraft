package com.example.agentdeepseek.util;

import com.example.agentdeepseek.config.ToolResultBudgetConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 工具结果体积预算：单条工具结果的<b>统一、幂等</b>截断器（<b>去尾保留头部</b>）
 *
 * <h3>为什么必须有这个类（而不是各处各写一套阈值）</h3>
 * <p>
 * 历史实现散落三套互不相干的阈值：{@code ToolExecutor.MAX_TOOL_RESULT_CHARS=30000}、
 * {@code ContextBuilder.MAX_TOOL_CONTENT_CHARS=30000}、以及各工具内部的私有上限。
 * 同一份内容在不同链路上被不同规则裁剪，一旦规则不一致就会出现
 * 「落库是 A 形态、发给 LLM 是 B 形态」的错位；而只要某条历史消息的文本每轮都变，
 * 它之后的<b>全部前缀缓存都会失效</b>（DeepSeek 命中/未命中输入单价相差约 50 倍）。
 * </p>
 *
 * <h3>三条硬约束</h3>
 * <ol>
 *   <li><b>只在这里定义截断规则</b>：所有调用方都必须走 {@link #apply(String, String, String)}，
 *       禁止再新增私有阈值常量（工具内部的「整条结果体积」截断已全部移除）。</li>
 *   <li><b>必须幂等</b>：截断后的文本再截一次，返回值必须<b>完全相同</b>
 *       （靠 {@link #MARK} 标记检测实现）。否则重建历史时内容会持续漂移。</li>
 *   <li><b>必须在 append 时执行</b>：由 {@code ToolExecutor#buildToolMessages} 在写入
 *       DB / 发送 LLM 前调用一次，历史组装阶段只做幂等兜底（处理存量超预算数据）。</li>
 * </ol>
 *
 * <h3>截断形态（2026-12-17 改造：去尾，不再保尾）</h3>
 * <pre>
 * {头部 head 字符}            ← 保留开头，去尾
 * …[CC-TRUNC][工具 xxx 结果过长] 原文共 N 字符，已显示前 M 字符，后面还有 K 字符未显示。
 * 续读指引：原文已存档（不占上下文），用 read_tool_result 分页读取后续内容：
 *           result_id="&lt;tool_call_id&gt;"，offset=M，limit=8000。
 * </pre>
 *
 * <p>为什么一定要带「剩余字符数 + 续读指引」：被静默砍掉一半的结果会让模型以为拿到了全部，
 * 于是基于残缺信息下结论或反复重试。给出明确剩余量与取回方式后，模型能一次拿到需要的那段，
 * 而不是把整个工具再调一遍（那才是真正的 token 黑洞）。</p>
 *
 * <p>为什么不再保留尾部：原文已完整存档、可用 read_tool_result 按偏移量精确定位，
 * 保尾会让「已显示多少 / 还剩多少」的账算不清（头尾两段不连续），提示信息反而更容易误导模型。</p>
 */
@Slf4j
@Component
public class ToolResultBudget {

    /**
     * 截断标记前缀（幂等判据）。
     * <p>选用不可能出现在正常工具输出里的独特串，避免「内容碰巧含标记导致跳过截断」。</p>
     */
    public static final String MARK = "…[CC-TRUNC]";

    /** 分页读取工具名（截断指引里写它的真实名字，不能凭空编造） */
    public static final String PAGE_TOOL = "read_tool_result";

    /** 内容与截断标记之间的分隔（计入预算） */
    private static final String SEP = "\n";

    /** 标记预留字符数下限（首轮估算用，二轮会按实际长度重算） */
    private static final int MARK_RESERVE_HINT = 600;

    private final ToolResultBudgetConfig config;

    public ToolResultBudget(ToolResultBudgetConfig config) {
        this.config = config;
    }

    /**
     * 按工具名裁剪单条工具结果（幂等）——不带分页引用号（仅历史兜底路径使用）
     *
     * @param toolName 工具名（决定预算；可为 null）
     * @param content  原始工具结果
     * @return 裁剪后的内容；未超预算、已截断过、或预算为负时原样返回
     */
    public String apply(String toolName, String content) {
        return apply(config, toolName, content, null);
    }

    /**
     * 按工具名裁剪单条工具结果（幂等），并把分页引用号写进截断提示
     *
     * @param toolName 工具名（决定预算；可为 null）
     * @param content  原始工具结果
     * @param resultId 分页引用号（= tool_call_id，read_tool_result 的 result_id 参数）
     * @return 裁剪后的内容；未超预算、已截断过、或预算为负时原样返回
     */
    public String apply(String toolName, String content, String resultId) {
        return apply(config, toolName, content, resultId);
    }

    /**
     * 静态实现（不带引用号，便于单测与无 Spring 环境复用）
     */
    public static String apply(ToolResultBudgetConfig cfg, String toolName, String content) {
        return apply(cfg, toolName, content, null);
    }

    /**
     * 静态实现（便于单测与无 Spring 环境复用）：去尾保留头部 + 剩余字符数提示 + 分页引用号
     */
    public static String apply(ToolResultBudgetConfig cfg, String toolName, String content, String resultId) {
        if (content == null || content.isEmpty()) return content;
        if (cfg == null || !cfg.isEnabled()) return content;

        int budget = cfg.resolveBudget(toolName);
        // budget <= 0：该工具不限（例如需要完整输出的专用工具）
        if (budget <= 0) return content;
        if (content.length() <= budget) return content;
        // ★ 幂等核心：已带截断标记的内容不再二次裁剪
        if (content.contains(MARK)) return content;

        boolean includeGuide = cfg.isIncludeGuide();
        int original = content.length();

        // 保留字数（head）与标记长度互相依赖（标记里要写「已显示多少、还剩多少」）→ 迭代收敛
        int head = Math.max(1, budget - MARK_RESERVE_HINT - SEP.length());
        String marker = null;
        for (int pass = 0; pass < 4; pass++) {
            marker = buildMarker(toolName, original, head, resultId, includeGuide);
            int allowed = budget - marker.length() - SEP.length();
            if (allowed == head) break;
            if (allowed <= 0) {
                head = 0;
                break;
            }
            head = allowed;
        }

        if (head <= 0) {
            // 预算小到放不下完整标记：只返回标记（保证不超预算且仍幂等）
            return MARK;
        }

        /*
          收敛后再对齐一次（2026-12-17）：循环里的 marker 用的是上一轮的 head，
          而数字位数变化（如 999 ↔ 1000）会让 marker 长度变一个字符，导致
          「提示里的已显示数」与实际保留长度差几位——offset 指引会跳字/重叠。
          这里按最终 head 重建标记，保证两者一致。
         */
        marker = buildMarker(toolName, original, head, resultId, includeGuide);
        int finalAllowed = budget - marker.length() - SEP.length();
        if (finalAllowed > 0 && finalAllowed != head) {
            head = finalAllowed;
            marker = buildMarker(toolName, original, head, resultId, includeGuide);
        }

        String result = content.substring(0, Math.min(head, original)) + SEP + marker;

        // 极端情况下（标记异常膨胀）再兜一层：按预算硬切，尾巴仍带 MARK 保证幂等
        // ⚠️ 尾巴必须保留 MARK，否则二次调用会因幂等判据（content.contains(MARK)）失效
        //    而重新截断 → 内容持续漂移 → 前缀缓存每轮失效。
        if (result.length() > budget) {
            int cut = Math.max(0, budget - MARK.length());
            result = result.substring(0, Math.min(cut, result.length())) + MARK;
        }
        // INFO 级：截断是「上下文成本」的关键事件，需在日志里可盘点（每轮通常只有几条）
        log.info("工具结果超预算已裁剪: tool={}, {} → {} 字符（预算 {}，保留头部 {}，剩余 {} 未显示）",
                toolName, original, result.length(), budget,
                Math.min(head, original), Math.max(0, original - head));
        return result;
    }

    /** 截断标记正文（含原文/已显示/剩余字符数 + 续读指引，均取自原文长度，故同一份原文多次调用结果一致） */
    private static String buildMarker(String toolName, int original, int shown, String resultId, boolean includeGuide) {
        String name = (toolName == null || toolName.isEmpty()) ? "unknown" : toolName;
        StringBuilder sb = new StringBuilder(MARK);
        sb.append("[工具 ").append(name).append(" 结果过长] 原文共 ").append(original)
                .append(" 字符，已显示前 ").append(Math.max(0, shown))
                .append(" 字符，后面还有 ").append(Math.max(0, original - shown)).append(" 字符未显示。");
        if (includeGuide) {
            sb.append("\n").append(buildGuide(name, shown, resultId));
        }
        return sb.toString();
    }

    /**
     * 统一续读指引：指向分页读取工具（真正的工具名 + 真实存在的参数）。
     */
    private static String buildGuide(String toolName, int shown, String resultId) {
        if (resultId == null || resultId.isEmpty() || "null".equals(resultId)) {
            return "续读指引：该结果未关联原文存档，请缩小查询范围或分页获取；不要用相同参数重复调用同一工具。";
        }
        return "续读指引：原文已存档（不占上下文），用 " + PAGE_TOOL + " 分页读取后续内容：result_id=\""
                + resultId + "\"，offset=" + Math.max(0, shown) + "，limit=8000；"
                + "不要用相同参数重复调用 " + toolName + "。";
    }

    /**
     * 判断某段内容是否已被本组件裁剪过（供调用方判断「是否需要再处理」）
     */
    public static boolean isTruncated(String content) {
        return content != null && content.contains(MARK);
    }
}
