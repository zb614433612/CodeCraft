package com.example.agentdeepseek.model.entity;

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
    private Integer executeCount;
    private Integer maxExecuteCount;
    private Long userId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
