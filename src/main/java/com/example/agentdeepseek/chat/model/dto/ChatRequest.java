package com.example.agentdeepseek.chat.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 聊天请求DTO
 * 用于接收用户聊天消息
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "聊天请求参数")
public class ChatRequest {

    @Schema(description = "用户消息内容", required = true, example = "你好，请介绍一下你自己")
    private String message;

    @Schema(description = "会话ID（可选），如果提供则继续该会话，否则创建新会话", example = "1")
    private Long sessionId;

    @Schema(description = "用户ID（服务器自动填充，无需客户端传递）", example = "1")
    private Long userId;

    @Schema(description = "提示词文件名称（可选），如果为空则使用默认的system_prompt.txt", example = "system_prompt.txt")
    private String promptFileName;

    @Schema(description = "执行模式：auto（自动执行，无需询问）/ manual（手动模式，执行前需询问用户）", example = "auto")
    private String executionMode;

    @Schema(description = "项目根目录（可选），编码助手的工作根目录，默认为启动目录", example = "E:/zbcode/agent-deepseek")
    private String projectRoot;

    @Schema(description = "模型名称（可选）：deepseek-v4-pro / deepseek-v4-flash，为空则使用服务端默认配置", example = "deepseek-v4-flash")
    private String model;

    @Schema(description = "思考模式（可选）：non-thinking（关闭）/ thinking（思考_high）/ thinking_max（思考_max），为空则使用服务端默认配置", example = "non-thinking")
    private String thinkingMode;

    @Schema(description = "工具循环迭代上限（可选）：为空用服务端默认（50）；agent_invoke 续跑时由调用方 A 指定，硬上限 200", example = "80")
    private Integer maxIterations;

    @Schema(description = "采样温度（可选）：0-2之间，控制输出随机性，为空则使用Agent配置或默认值0.3", example = "0.3")
    private Double temperature;

    @Schema(description = "是否重连到正在执行的后台任务（为true时忽略message等字段）", example = "false")
    private boolean reconnect;

    @Schema(description = "无人值守执行（定时任务）：到达轮次上限时不弹确认框，改为有进展自动续轮、无进展明确结束", example = "false")
    private Boolean unattended;

    @Schema(description = "权限档位（定时任务）：read=只读 / workspace=工作区可写 / full=允许高危；为空按普通会话处理", example = "workspace")
    private String permissionLevel;

    @Schema(description = "前端生成的 turnId，用于匹配快照（每次用户消息生成唯一ID）", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
    private String turnId;

    @Schema(description = "Agent配置ID（可选），指定使用的自定义Agent配置", example = "1")
    private Long agentConfigId;

    @Schema(description = "LLM Provider 编码（可选），如 deepseek/openai/anthropic/ollama。前端动态切换时传入，优先级高于 agentConfig.providerId", example = "deepseek")
    private String providerCode;

    @Schema(description = "上下文模式（可选）：full（全量注入）/ compact（精简历史工具调用和思考过程），为空则使用服务端默认配置", example = "compact")
    private String contextMode;

    @Schema(description = "附件ID列表（旧临时通道，Legacy：临时暂存30分钟过期），LLM可通过 chat_attachment 工具读取", example = "[\"a1b2c3\", \"d4e5f6\"]")
    private List<String> attachmentIds;

    @Schema(description = "文件资产ID列表（图片→云端 Files API，注入 vision file 内容块；文档→本地存储，注入提示供 chat_attachment(read_by_file_asset) 读取）；发送时建立 file_reference 引用", example = "[1, 2]")
    private List<Long> fileAssetIds;

    @Schema(description = "App端 IANA 时区（可选），用于 DeepSeek latest_reminder 定位；为空回退系统时区（不查代理 IP）", example = "Asia/Shanghai")
    private String userTimeZone;

    @Schema(description = "App端 BCP-47 locale（可选），时区无法映射国家时用于语言兜底", example = "zh-CN")
    private String userLocale;
}