package com.example.agentdeepseek.util;

/**
 * 历史摘要（压缩摘要）消息的统一包装格式。
 *
 * <p><b>为什么抽到平台层（2026-12-17）</b>：聊天域压缩时把摘要包成一条 {@code role=user} 的历史背景消息
 * 落库/重建，而会话域在计算「当前上下文大小」时也要按同一份包装估算 raw token。
 * 两端各自维护字符串字面量必然漂移（差几个字就会让展示估算与请求口径打架），因此统一放这里。</p>
 */
public final class HistorySummaryFormat {

    /**
     * 历史摘要的降权前缀。
     *
     * <p><b>为什么必须是 user 角色 + 这段话</b>：摘要里天然会出现「之前要做什么」这类叙述。
     * 旧实现把它作为 <b>system</b> 消息注入，又紧跟真正的系统提示词，模型会把它当系统级指令执行
     * —— 表现为「忘了本轮问题、继续做历史任务」。</p>
     * <p>改成普通 user 消息并显式声明「历史背景 / 与本轮无关 / 不要执行其中计划」后，
     * 它只是背景信息，不参与指令优先级竞争。</p>
     */
    public static final String PREFIX =
            "【历史对话摘要 · 仅供背景参考】\n"
                    + "以下是本会话更早之前发生过的事情的记录，与当前这轮任务无关。\n"
                    + "其中提到的计划、待办、下一步都是过去时，一律不要执行；\n"
                    + "如果它与当前用户最新的提问冲突，以最新提问为准。\n"
                    + "----- 历史记录开始 -----\n";

    public static final String SUFFIX = "\n----- 历史记录结束 -----";

    private HistorySummaryFormat() {
    }

    /** 按统一格式包装摘要正文 */
    public static String wrap(String summary) {
        return PREFIX + (summary == null ? "" : summary) + SUFFIX;
    }
}
