package com.example.agentdeepseek.chat.support;

import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;

/**
 * 对话提示词片段构造工具（批次 12d-1 从 DeepSeekServiceImpl 抽出）。
 *
 * <p><b>为什么是「片段」而不是「构建器」</b>：这里只放纯逻辑的提示词片段拼装，
 * 不持有任何 Spring 依赖、不读写状态。真正组装整段系统提示词（要读会话历史、工具定义、
 * 技能目录）的逻辑仍在 DeepSeekServiceImpl 里。</p>
 *
 * <p>从 6553 行的中枢里搬出来后，行为由 {@code DeepSeekServiceImplBehaviorTest} 锁住
 * —— 移动的是代码位置，不是行为。</p>
 */
@Slf4j
public final class ChatPromptFragments {

    private ChatPromptFragments() {
        // 工具类，禁止实例化
    }

    /**
     * browser 工具截图注入后的提示（纯文案，无上下文依赖）。
     */
    public static String browserInjectNotice() {
        return "[系统] 网页截图已由 browser 工具自动注入（browser screenshot），请基于此图分析并继续操作。"
                + "\n【说明】这是 AI 浏览器窗口当前的页面画面，未叠加任何网格或刻度，"
                + "因此不要据此估算坐标 —— 需要点击/输入时用 browser 工具的 snapshot 拿元素编号（e1、e2…）再操作。"
                + "\n【适用】布局是否错位、样式是否异常、图表/画布内容、验证码图片等「画出来」的信息。"
                + "\n【局限】截图是静态的：看不到 hover 效果、看不到下一屏内容、也无法据此操作。";
    }

    /**
     * 图片引用占位标记。
     *
     * <p>图片内容由独立图像通道传输，消息正文里只留引用标记：
     * 既让模型知道「这一轮用户发了图」，又不把二进制塞进文本。</p>
     *
     * @param imageAssetIds 图片文件资产 ID 列表
     * @return 引用标记；无图片时返回 {@code null}
     */
    public static String imageRefMark(List<Long> imageAssetIds) {
        if (imageAssetIds == null || imageAssetIds.isEmpty()) {
            return null;
        }
        StringBuilder ids = new StringBuilder();
        for (Long id : imageAssetIds) {
            if (ids.length() > 0) {
                ids.append(",");
            }
            ids.append(id);
        }
        return "\n\n[图片引用] 本轮用户消息包含 " + imageAssetIds.size()
                + " 张图片（file_asset_id=" + ids + "），图片内容由独立图像通道传输，此处仅保留引用标记。";
    }

    /**
     * 把一段文本追加到第一条「真实系统提示词」上。
     *
     * <p><b>三条过滤规则（都要守住）</b>：</p>
     * <ol>
     *   <li>只认 role=system；</li>
     *   <li>只允许追加到真实系统提示词 —— {@code _messageType} 非 {@code base_system} 的
     *       inject_* 注入块是独立历史消息，把内容合并进去会破坏它的语义；</li>
     *   <li>content 已含 {@code [动态运行时注入]} 标记的跳过（避免重复追加）。</li>
     * </ol>
     *
     * @param messages 消息列表（原地修改）
     * @param text     要追加的文本（空/null 时静默返回）
     * @param tag      日志用的标签
     */
    public static void appendToFirstSystem(List<Map<String, Object>> messages, String text, String tag) {
        if (messages == null || messages.isEmpty() || text == null || text.isEmpty()) {
            return;
        }
        for (Map<String, Object> msg : messages) {
            if (!"system".equals(msg.get("role"))) {
                continue;
            }
            // 只允许追加到真实系统提示词：inject_* 注入块是独立历史消息，禁止把内容合并进去
            Object type = msg.get("_messageType");
            if (type != null && !"base_system".equals(type)) {
                continue;
            }
            Object contentObj = msg.get("content");
            if (contentObj instanceof String contentText && contentText.contains("[动态运行时注入]")) {
                continue;
            }
            if (contentObj instanceof String existing) {
                msg.put("content", existing + text);
                log.info("{}注入(system 段): 长度={}", tag, text.length());
            }
            return;
        }
    }

    /**
     * 格式化文件大小（1024 进制，一位小数）。
     */
    public static String formatFileSize(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return String.format("%.1fKB", bytes / 1024.0);
        if (bytes < 1024 * 1024 * 1024) return String.format("%.1fMB", bytes / (1024.0 * 1024));
        return String.format("%.1fGB", bytes / (1024.0 * 1024 * 1024));
    }
}
