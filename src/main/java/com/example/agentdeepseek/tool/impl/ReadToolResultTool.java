package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.conversation.model.entity.ToolResultRaw;
import com.example.agentdeepseek.conversation.service.ToolResultRawService;
import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 分页读取被截断工具结果的原文（统一截断的配套工具，只读）。
 *
 * <p>工具结果超长时由 {@link com.example.agentdeepseek.util.ToolResultBudget}
 * 统一「去尾保留头部」，并在截断标记里写明 <b>原始字符数 / 已显示字符数 / 后面还有多少字符</b>
 * 以及引用号 {@code result_id}；原文整份存档在 tool_result_raw 表里（不进上下文）。
 * 模型需要后续内容时调用本工具，按 {@code result_id + offset + limit} 分页读回来，
 * 而不是重复调用原工具（那会把整个大结果再跑一遍）。</p>
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.READ, affectsData = false, description = "分页读取被截断的工具结果原文")
public class ReadToolResultTool implements Tool {

    /** 每页默认返回字符数 */
    private static final int DEFAULT_LIMIT = 8000;

    /** 每页最多返回字符数（与 tool.result-budget 里本工具的预算相配套） */
    private static final int MAX_LIMIT = 20000;

    private final ObjectMapper objectMapper;
    private final ToolResultRawService toolResultRawService;

    public ReadToolResultTool(ObjectMapper objectMapper, ToolResultRawService toolResultRawService) {
        this.objectMapper = objectMapper;
        this.toolResultRawService = toolResultRawService;
    }

    @Override
    public String getName() {
        return "read_tool_result";
    }

    @Override
    public String getDescription() {
        return "分页读取被截断的工具结果原文（配合统一截断使用）。\n"
                + "【适用场景】某次工具结果过长被截断（内容末尾带 …[CC-TRUNC] 标记，并写明「后面还有多少字符」）时，"
                + "用本工具按偏移量读取后续内容；不要重复调用原工具。\n"
                + "【使用方式】result_id 必填（取截断标记里的 result_id=\"...\"）；offset 是起始字符位置"
                + "（0 起，一般填截断标记里给出的已显示字符数）；limit 是本次最多返回的字符数"
                + "（默认 " + DEFAULT_LIMIT + "，上限 " + MAX_LIMIT + "）。\n"
                + "【注意】只在确实需要后续内容时才调用；输出会写明本次显示范围与后面还剩多少字符。"
                + "未被截断的结果上下文里就是全文，不需要调用本工具。";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();

        ObjectNode resultId = objectMapper.createObjectNode();
        resultId.put("type", "string");
        resultId.put("description", "【必填】引用号：截断标记里的 result_id=\"...\"（即被截断工具调用的 tool_call_id）。");
        properties.set("result_id", resultId);

        ObjectNode offset = objectMapper.createObjectNode();
        offset.put("type", "integer");
        offset.put("description", "【可选】起始字符偏移（0 起）。不传=0；一般填截断标记里给出的已显示字符数，"
                + "接着上次显示到的位置继续读。");
        properties.set("offset", offset);

        ObjectNode limit = objectMapper.createObjectNode();
        limit.put("type", "integer");
        limit.put("description", "【可选】本次最多返回的字符数，默认 " + DEFAULT_LIMIT + "，上限 " + MAX_LIMIT + "。");
        properties.set("limit", limit);

        parameters.set("properties", properties);
        ArrayNode required = objectMapper.createArrayNode();
        required.add("result_id");
        parameters.set("required", required);

        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        String resultId = arguments.path("result_id").asText("").trim();
        if (resultId.isEmpty()) {
            return "【缺少参数】result_id 必填：请从截断标记里的 result_id=\"...\" 取值。";
        }

        Long conversationId = ToolContext.getConversationId();
        if (conversationId == null || conversationId <= 0) {
            return "【缺少会话上下文】无法定位工具结果原文（当前没有会话上下文）。";
        }

        ToolResultRaw raw;
        try {
            raw = toolResultRawService.findByToolCallId(conversationId, resultId);
        } catch (Exception e) {
            log.error("查询工具结果原文失败: conversationId={}, resultId={}", conversationId, resultId, e);
            return "【查询失败】读取工具结果原文时出错，请稍后重试或缩小原工具调用范围。";
        }
        if (raw == null) {
            return "【未找到】result_id=" + resultId + " 在本会话里没有原文存档："
                    + "可能该结果未被截断（上下文里就是全文），或 result_id 写错。";
        }

        String content = raw.getContent() == null ? "" : raw.getContent();
        int total = content.length();

        int offset = arguments.path("offset").asInt(0);
        if (offset < 0) offset = 0;
        if (offset >= total) {
            return "【已到末尾】result_id=" + resultId + " 原文共 " + total + " 字符，offset=" + offset
                    + " 已超出范围（没有更多内容了）。";
        }

        int limit = arguments.path("limit").asInt(DEFAULT_LIMIT);
        if (limit <= 0) limit = DEFAULT_LIMIT;
        if (limit > MAX_LIMIT) limit = MAX_LIMIT;

        int end = Math.min(total, offset + limit);

        StringBuilder sb = new StringBuilder();
        sb.append("【工具结果原文】result_id=").append(resultId)
                .append("（工具 ").append(raw.getToolName() == null ? "unknown" : raw.getToolName())
                .append("，原文共 ").append(total).append(" 字符）\n");
        sb.append("本次显示：第 ").append(offset).append(" - ").append(end - 1)
                .append(" 字符（共 ").append(end - offset).append(" 字符）\n");
        if (end < total) {
            sb.append("后面还有 ").append(total - end)
                    .append(" 字符未显示，可继续调用：read_tool_result(result_id=\"")
                    .append(resultId).append("\", offset=").append(end)
                    .append(", limit=").append(limit).append(")\n");
        } else {
            sb.append("已显示到原文末尾。\n");
        }
        sb.append("────────\n").append(content, offset, end);
        return sb.toString();
    }
}
