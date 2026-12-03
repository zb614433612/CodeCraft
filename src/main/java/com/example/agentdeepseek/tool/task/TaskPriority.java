package com.example.agentdeepseek.tool.task;

/**
 * 任务优先级。原定义在任务工具内部，抽出来供共享状态组件与执行器使用。
 */
public enum TaskPriority {

    HIGH,
    MEDIUM,
    LOW;

    /** 解析字符串（容错：空值/非法值回落到 MEDIUM） */
    public static TaskPriority parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return MEDIUM;
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return MEDIUM;
        }
    }
}
