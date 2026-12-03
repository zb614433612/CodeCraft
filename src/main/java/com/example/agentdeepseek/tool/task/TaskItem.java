package com.example.agentdeepseek.tool.task;

import java.util.ArrayList;
import java.util.List;

/**
 * 任务项。从任务工具内部抽出为公共类型——因为「搭车式进度更新」在统一执行管道里
 * 也要读写同一份清单，类型必须共享，否则两边各拿一套等于白做。
 */
public class TaskItem {

    /** 任务编号（T1、T2…），创建后不变 */
    public final String id;

    /** 任务描述（用户/模型可读的一句话），也是「搭车更新」里做匹配的键 */
    public final String description;

    /** 优先级 */
    public final TaskPriority priority;

    /** 前置依赖的任务编号 */
    public final List<String> dependsOn;

    /** 所属分组（同组可并行） */
    public final String group;

    /** 当前状态（可变：这是唯一会被更新的字段） */
    public TaskStatus status;

    public TaskItem(String id, String description, TaskPriority priority,
                    List<String> dependsOn, String group) {
        this(id, description, priority, dependsOn, group, TaskStatus.PENDING);
    }

    public TaskItem(String id, String description, TaskPriority priority,
                    List<String> dependsOn, String group, TaskStatus status) {
        this.id = id;
        this.description = description;
        this.priority = priority != null ? priority : TaskPriority.MEDIUM;
        this.dependsOn = dependsOn != null ? dependsOn : new ArrayList<>();
        // 保持与原实现一致：分组缺省为空串（下游有 group 相等判断，null 会炸）
        this.group = group != null ? group : "";
        this.status = status != null ? status : TaskStatus.PENDING;
    }

    /** 用新状态复制一份（保持其它字段不变），避免共享对象被并发改乱 */
    public TaskItem withStatus(TaskStatus newStatus) {
        return new TaskItem(id, description, priority, dependsOn, group, newStatus);
    }
}
