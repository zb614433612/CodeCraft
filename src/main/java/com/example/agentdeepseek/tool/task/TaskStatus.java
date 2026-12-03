package com.example.agentdeepseek.tool.task;

/**
 * 任务状态（三态）。
 *
 * <p><b>为什么要有「进行中」</b>：两态（待办 / 完成）下，「开始做第 2 项」这个动作无处可记，
 * 模型只能等全部做完再一次性交账——这正是「攒批」的成因之一。加入进行中后，
 * 「开始」成为可记录的动作，进度自然逐步推进。</p>
 *
 * <p>与台账文件的对应关系：{@code - [ ]} 待办、{@code - [-]} 进行中、{@code - [x]} 完成。</p>
 */
public enum TaskStatus {

    /** 待办：还没开始 */
    PENDING,

    /** 进行中：正在做（规范上同一时间只允许一项） */
    IN_PROGRESS,

    /** 已完成 */
    COMPLETED;

    /** 台账文件里的标记（不含方括号外的连字符），如 {@code [ ]} */
    public String mark() {
        return switch (this) {
            case PENDING -> "[ ]";
            case IN_PROGRESS -> "[-]";
            case COMPLETED -> "[x]";
        };
    }

    /** 是否已完成（读语义用的快捷键） */
    public boolean isDone() {
        return this == COMPLETED;
    }
}
