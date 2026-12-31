package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.asset.model.vo.FileAssetVO;
import com.example.agentdeepseek.asset.service.FileAssetService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 聊天页面注入工具（AI 生成 HTML 小页面 → 落资产目录 → 正文用引用标记插入）。
 *
 * <p>工作方式（工具化，不依赖任何系统提示词，谁勾选谁可用）：</p>
 * <ol>
 *   <li>模型调本工具，传 {@code title} 与 {@code html}；</li>
 *   <li>本工具校验体积后把页面源码写入软件资产目录（{@code data/file-assets/}），
 *       登记为 {@code file_asset}（{@code storage_type=local} / {@code mime_type=text/html}），
 *       并建立一条「资产 → 会话」引用（删会话 / 删轮次时按引用归零级联清理）；</li>
 *   <li>返回「页面编号」（即文件资产 id）与引用写法提示；</li>
 *   <li>模型在正文里写 {@code ![标题](cc-page:编号)}，前端识别协议头后渲染为沙箱 iframe。</li>
 * </ol>
 *
 * <p><b>为什么返回值里不回显 HTML</b>：同一份源码再进一次上下文 = token 翻倍；要改页面让模型
 * 重新调一次本工具（新编号，历史消息里的旧页面保持不变）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ToolPermission(category = OperationCategory.WRITE, affectsData = false,
        description = "在聊天正文中插入 AI 生成的页面（HTML）")
public class RenderPageTool implements Tool {

    /** 正文引用协议头（前端识别它 → 渲染页面宿主） */
    public static final String PAGE_SCHEME = "cc-page:";

    /** 单页体积上限：256KB */
    public static final int MAX_HTML_BYTES = 256 * 1024;

    /** 标题长度上限（与设计文档一致） */
    public static final int MAX_TITLE_LEN = 200;

    /** 文件资产来源标识 */
    public static final String ASSET_SOURCE = "render_page";

    /** 页面 MIME */
    public static final String PAGE_MIME = "text/html";

    private final ObjectMapper objectMapper;
    private final FileAssetService fileAssetService;

    @Override
    public String getName() {
        return "render_page";
    }

    @Override
    public String getDescription() {
        return "【适用场景】需要在聊天回复中用可视化或可交互的内容表达时使用：数据趋势图、对比卡片、流程图 / 时间线、"
                + "步骤图、计算器 / 模拟器等小工具、比 Markdown 表格更丰富的结构化展示。普通回答、简短说明、代码展示不要用。"
                + "【怎么用】① 调用本工具，传 title（标题）与 html（页面代码）；② 拿到返回的页面编号；"
                + "③ 在正文想要显示它的位置写 ![标题](cc-page:页面编号) —— 这一步必须做，不写的话页面会掉到消息末尾。"
                + "【页面怎么写】标准 HTML + CSS + JS，可只写片段（不必写 <!doctype html> / <head>，系统会自动补骨架）；"
                + "优先用主题变量：var(--cc-bg) 背景、var(--cc-text) 主文字、var(--cc-text-2) 次文字、"
                + "var(--cc-border) 描边、var(--cc-accent) 强调色、var(--cc-radius) 圆角，深浅主题会自动跟随。"
                + "【限制】单页不超过 256KB；不要写死固定像素宽度（用 100% + flex/grid 自适应）；"
                + "不要用 alert / confirm / prompt；高度按内容自适应（超过 420px 内部滚动）。"
                + "【联网】允许加载外部资源与发起请求，但页面优先自带数据、离线也能看。"
                + "【可调用的宿主能力】window.cc.copy(text) 复制文本；window.cc.fillInput(text) 把文字填进聊天输入框；"
                + "window.cc.openUrl(url) 在系统浏览器打开链接；window.cc.send(text) 直接发送一条消息（会弹确认框）。"
                + "【改版】想改页面就重新调用本工具：会生成新编号的新页面，历史消息里的旧页面保持不变。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");
        parameters.put("description", "生成一份 HTML 小页面并插入聊天正文（render_page）");

        ObjectNode properties = objectMapper.createObjectNode();

        ObjectNode title = properties.putObject("title");
        title.put("type", "string");
        title.put("description", "【必填】页面标题（≤200 字）；用于正文引用、卡片摘要与页面标题栏");

        ObjectNode html = properties.putObject("html");
        html.put("type", "string");
        html.put("description", "【必填】页面代码（HTML 片段或完整文档均可，可含 CSS / JS）。单页上限 256KB。"
                + "可用的主题变量：--cc-bg / --cc-text / --cc-text-2 / --cc-border / --cc-accent / --cc-radius");

        ObjectNode caption = properties.putObject("caption");
        caption.put("type", "string");
        caption.put("description", "【可选】一句话说明（仅用于工具卡片摘要，不渲染进页面）");

        parameters.set("properties", properties);
        parameters.putArray("required").add("title").add("html");
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        String title = text(arguments, "title");
        String html = text(arguments, "html");
        if (title.isEmpty()) {
            return "【参数缺失】请提供 title（页面标题，仅用于展示与引用）。";
        }
        if (html.isEmpty()) {
            return "【参数缺失】请提供 html（页面代码，HTML 片段或完整文档均可）。";
        }
        if (title.length() > MAX_TITLE_LEN) {
            title = title.substring(0, MAX_TITLE_LEN);
        }

        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_HTML_BYTES) {
            return "【参数错误】页面代码过大（" + (bytes.length / 1024) + "KB），上限 "
                    + (MAX_HTML_BYTES / 1024) + "KB，请精简后重试。";
        }

        Long userId = ToolContext.getUserId();
        if (userId == null) {
            return "【不可用】缺少用户上下文，无法生成页面。";
        }

        Long assetId;
        try {
            FileAssetVO vo = fileAssetService.saveLocalBytes(
                    bytes, safeFilename(title), userId, PAGE_MIME, ASSET_SOURCE);
            assetId = vo == null ? null : vo.getId();
        } catch (Exception e) {
            log.warn("生成页面资产失败: title={}, err={}", title, e.getMessage());
            return "【生成失败】" + e.getMessage();
        }
        if (assetId == null) {
            return "【生成失败】页面资产未登记成功，请重试。";
        }

        // 建立「资产 → 会话」引用：删会话 / 删轮次时按「引用归零」级联清理（失败不影响使用）
        Long conversationId = ToolContext.getConversationId();
        if (conversationId != null) {
            try {
                fileAssetService.linkToMessage(List.of(assetId), userId, conversationId, null);
            } catch (Exception e) {
                log.warn("页面资产引用登记失败（不影响使用）: assetId={}, err={}", assetId, e.getMessage());
            }
        }

        int kb = Math.max(1, bytes.length / 1024);
        log.info("页面已生成: assetId={}, title={}, size={}B, conversationId={}", assetId, title, bytes.length, conversationId);
        return "【页面已生成】编号 " + assetId + "，标题：" + title + "（约 " + kb + "KB）\n"
                + "请在正文需要显示它的位置写：![" + markdownSafeTitle(title) + "](cc-page:" + assetId + ")\n"
                + "（同一编号可多次引用；要改页面请重新调用本工具，会生成新编号，历史消息里的旧页面保持不变。）";
    }

    /**
     * 标题里的方括号/圆括号会打断 markdown 图片语法（`![标题](cc-page:编号)`），
     * 替换成全角再拼进示例，避免模型照抄出一行坏引用。
     */
    static String markdownSafeTitle(String title) {
        if (title == null) {
            return "";
        }
        return title.replace('[', '【').replace(']', '】').replace('(', '（').replace(')', '）');
    }

    /** 标题 → 安全文件名（去非法字符 + 截断 + 补 .html） */
    static String safeFilename(String title) {
        String cleaned = title.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (cleaned.isEmpty()) {
            cleaned = "page";
        }
        if (cleaned.length() > 60) {
            cleaned = cleaned.substring(0, 60);
        }
        return cleaned + ".html";
    }

    private static String text(JsonNode args, String field) {
        if (args == null) {
            return "";
        }
        return args.path(field).asText("").trim();
    }
}
