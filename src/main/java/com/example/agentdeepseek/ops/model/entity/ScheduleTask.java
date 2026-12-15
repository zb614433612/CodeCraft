package com.example.agentdeepseek.ops.model.entity;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import java.time.LocalDateTime;

@Data
public class ScheduleTask {
    private Long id;
    private String name;
    private String agentType;
    private Long agentConfigId;
    private String instruction;
    private String cronExpression;
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime executeTime;
    private String status;
    private LocalDateTime lastExecuteTime;
    private Long lastConversationId;
    /**
     * 周期任务是否复用上次会话（默认 false = 每次新建）。
     *
     * <p>为 true 时，下次执行会接着上次那个会话继续跑，模型能看到之前的执行记录；
     * 用于「每天看看进度有什么变化」这类需要上下文连续的任务。
     * 一次性任务忽略此字段（执行完就停用，没有「下次」）。</p>
     */
    private Boolean reuseConversation;
    /**
     * 权限档位（2026-12-08）：read=只读 / workspace=工作区可写（默认）/ full=允许高危。
     *
     * <p>空值按 workspace 处理，与历史行为一致（普通工具放行、高危工具拒绝）。
     * read 档只放行只读工具；full 档跳过三层权限检查——无人值守场景下
     * 只有用户显式选择该档位才会放行高危操作。</p>
     */
    private String permissionLevel;
    /**
     * 工具轮次预算（2026-12-08）：空值按默认 100 处理，服务端硬上限 200。
     *
     * <p>到达上限后不向用户弹确认框（无人值守没人回答），改为：
     * 有进展自动续轮，无进展明确结束并写明原因。</p>
     */
    private Integer maxIterations;
    private Integer executeCount;
    private Integer maxExecuteCount;
    private Long userId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
