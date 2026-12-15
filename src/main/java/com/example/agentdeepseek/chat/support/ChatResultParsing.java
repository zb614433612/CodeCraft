package com.example.agentdeepseek.chat.support;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 对话结果的解析与判定（批次 12d-2 从 DeepSeekServiceImpl 抽出）。
 *
 * <p>这一组方法都在处理「模型/工具吐出来的字符串与消息列表」：拆 ask_user 返回、
 * 归一化工具名、解析扩容次数、评委降级时的进展启发式、取最后一条 assistant 正文。
 * 它们只吃参数、不碰状态，因此集中在这里、全部 static。</p>
 *
 * <p>从 6421 行的中枢搬出来后，行为由 {@code ChatResultParsingTest} 锁住 ——
 * 移动的是代码位置，不是行为。</p>
 */
@Slf4j
public final class ChatResultParsing {

    private ChatResultParsing() {
        // 工具类，禁止实例化
    }

    /**
     * 拆 ask_user 工具返回：{@code __ASK_CLARIFICATION__:<36位uuid>:<问题>}（兼容旧的
     * {@code __ASK_EXECUTION__} 前缀）。
     *
     * @return {@code [uuid, question]}；无前缀、格式残缺或入参 null 时返回 {@code null}
     */
    public static String[] parseAskResult(String content) {
        if (content == null) {
            return null;
        }
        String prefix;
        if (content.startsWith("__ASK_CLARIFICATION__:")) {
            prefix = "__ASK_CLARIFICATION__:";
        } else if (content.startsWith("__ASK_EXECUTION__:")) {
            // 兼容旧版本 ask_execution 结果
            prefix = "__ASK_EXECUTION__:";
        } else {
            return null;
        }
        int uuidStart = prefix.length();
        int uuidEnd = uuidStart + 36;
        if (content.length() < uuidEnd + 1) {
            log.warn("ask 工具返回格式不完整: {}", content);
            return null;
        }
        String uuid = content.substring(uuidStart, uuidEnd);
        String question = content.substring(uuidEnd + 1);
        return new String[] { uuid, question };
    }

    /**
     * 工具名归一化：把历史上独立的工具名映射为合并后的统一工具。
     *
     * <p>背景：AgentConfig.toolNames 是落库保存的，早期版本存的是 git_query / git_submit / ...
     * 六个独立名字。合并为 {@code git} 单工具后，如果不做映射，这些旧配置将彻底看不到 Git 能力。
     * 同理桌面双工具合并为 {@code desktop}。</p>
     *
     * <p>去重并保持首次出现顺序，避免工具定义顺序抖动（顺序影响缓存前缀）。</p>
     */
    public static List<String> normalizeToolNames(List<String> toolNames) {
        if (toolNames == null || toolNames.isEmpty()) {
            return toolNames;
        }
        List<String> result = new ArrayList<>();
        for (String name : toolNames) {
            if (name == null || name.isEmpty()) {
                continue;
            }
            String normalized = switch (name) {
                case "git_query", "git_submit", "git_branch", "git_stash", "git_tag", "git_remote" -> "git";
                case "screen_capture", "desktop_control" -> "desktop";
                default -> name;
            };
            if (!result.contains(normalized)) {
                result.add(normalized);
            }
        }
        return result;
    }

    /**
     * 解析用户选择的扩容次数；非法/缺省时给默认值 20（前端按钮传 10/20/50）。
     */
    public static int parseIterationExtendCount(String payload) {
        try {
            if (payload != null && !payload.isBlank()) {
                return Integer.parseInt(payload.trim());
            }
        } catch (Exception e) {
            log.debug("扩容次数解析失败，使用默认值 20: {}", payload);
        }
        return 20;
    }

    /**
     * 评委降级判定：检查最近是否有实质进展（成功的工具调用）。
     *
     * <p>评委 API 调用失败（DNS/网络/HTTP 异常等）时使用本地启发式逻辑，
     * 避免一次网络抖动直接终止整个任务。与 AgentForkManager 的子 Agent 评委降级逻辑一致。</p>
     */
    public static boolean judgeFallbackHasProgress(List<Map<String, Object>> messages) {
        for (int i = messages.size() - 1; i >= Math.max(0, messages.size() - 6); i--) {
            Map<String, Object> msg = messages.get(i);
            if ("tool".equals(msg.get("role"))) {
                String content = (String) msg.get("content");
                if (content != null && !content.contains("错误") && !content.contains("失败")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 提取最后一条 assistant 消息的 content（供【方案取舍】块解析）。
     */
    public static String extractFinalAssistantContent(List<Map<String, Object>> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> msg = messages.get(i);
            if ("assistant".equals(msg.get("role"))) {
                Object content = msg.get("content");
                if (content != null && !String.valueOf(content).isBlank()) {
                    return String.valueOf(content);
                }
            }
        }
        return null;
    }
}
