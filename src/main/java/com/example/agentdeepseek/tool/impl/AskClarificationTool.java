package com.example.agentdeepseek.tool.impl;

import com.example.agentdeepseek.tool.Tool;
import com.example.agentdeepseek.util.ToolContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.UUID;

import com.example.agentdeepseek.tool.permission.OperationCategory;
import com.example.agentdeepseek.tool.permission.ToolPermission;

/**
 * 询问用户工具 —— 用于澄清需求
 * 当需求模糊、需要用户做决策时调用此工具询问用户。
 * 不受自动/手动开关控制，任何时候都加载。
 */
@Slf4j
@Component
@ToolPermission(category = OperationCategory.COMMUNICATION, description = "向用户提问")
public class AskClarificationTool implements Tool {

    /** 返回格式前缀 */
    static final String RESULT_PREFIX = "__ASK_CLARIFICATION__:";
    /** question 最大长度，防止 LLM 传入异常超长内容 */
    private static final int MAX_QUESTION_LENGTH = 2000;

    private final ObjectMapper objectMapper;

    public AskClarificationTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String getName() {
        return "ask_clarification";
    }

    @Override
    public String getDescription() {
        return "向用户提问以澄清需求或征求意见。\n"
                + "【适用场景】需求模糊（如「帮我改一下那个页面」）、信息不足（如缺少文件路径或配置项）、多个可选方案需要用户决策时\n"
                + "【使用方式】将问题写入 question 参数，调用后等待用户回复再继续；一次只问一个核心问题，避免一次抛出多个问题\n"
                + "【选项格式】当存在多个可选方向时（通常 2~5 个），**必须**用 `1.` `2.` `3.` 逐行列出每个方向，"
                + "每项写成「一句话方案 + 关键差异/代价」；最后再补一句「请选择一个继续」。"
                + "客户端会把编号项自动渲染成可点击按钮，用户点一下即可回复；"
                + "不写编号时用户只能手打，交互成本明显更高。\n"
                + "【注意】本工具不执行实际操作，仅用于获取用户补充说明或确认决策";
    }

    @Override
    public JsonNode getParameters() {
        ObjectNode parameters = objectMapper.createObjectNode();
        parameters.put("type", "object");

        ObjectNode properties = objectMapper.createObjectNode();

        ObjectNode question = objectMapper.createObjectNode();
        question.put("type", "string");
        question.put("description", "【必填】向用户提出的问题，支持 markdown 格式（可使用换行、列表、**粗体**、`代码` 等）。"
                + " 有多个可选方向时，必须用 `1.` `2.` `3.` 编号逐行列出（每项「方案 + 一句话差异/代价」），"
                + " 客户端会把这些编号项渲染成可点击按钮，用户点一下就能回复。"
                + " 示例：\"当前有3个API方案：\\n1. RESTful - 简单通用\\n2. GraphQL - 灵活查询\\n3. WebSocket - 实时通信\\n\\n请选择一个继续实现\"。");
        properties.set("question", question);

        parameters.set("properties", properties);
        parameters.putArray("required").add("question");
        return parameters;
    }

    @Override
    public String execute(JsonNode arguments) {
        // 防御：上游可能传入 null
        if (arguments == null) {
            log.warn("ask_clarification: arguments 为 null");
            return RESULT_PREFIX + "error:【参数错误】arguments 为 null，请传入包含 question 字段的 JSON 对象，示例：{\"question\": \"请选择方案A还是方案B？\"}";
        }

        String question = arguments.path("question").asText();
        if (question.isEmpty()) {
            log.warn("ask_clarification: question 缺失或为空");
            return RESULT_PREFIX + "error:【缺少参数】question 字段缺失或为空。请提供具体问题，示例：{\"question\": \"需要修改哪个文件？\"}";
        }

        // 长度限制：截断过长内容，防止 SSE 传输和存储问题
        if (question.length() > MAX_QUESTION_LENGTH) {
            log.warn("ask_clarification: question 超长({}), 已截断至 {}", question.length(), MAX_QUESTION_LENGTH);
            question = question.substring(0, MAX_QUESTION_LENGTH) + "...";
        }

        /*
          无人值守（定时任务，2026-12-08）：没有用户可以回答。

          返回普通文本而不是提问标记——抛出标记会让上层挂起等待一个永远不会来的回答，
          任务从此刻起停摆（用户第二天回来只看到一条过期确认框）。
          改为把问题原样回给模型，要求它基于现有信息自行决策。
         */
        if (ToolContext.isUnattended()) {
            log.info("ask_clarification 在无人值守任务中被调用，改为要求模型自行决策");
            return "【无人值守】当前为定时任务自动执行，没有用户在线回答问题。"
                    + "请基于已有信息自行做出合理决策并继续执行；"
                    + "若确实缺少关键信息且无法继续，请说明原因并结束任务。\n本次未能提出的问题：\n" + question;
        }

        String uuid = UUID.randomUUID().toString();
        log.info("ask_clarification: uuid={}, question={}", uuid, question);

        return RESULT_PREFIX + uuid + ":" + question;
    }
}
