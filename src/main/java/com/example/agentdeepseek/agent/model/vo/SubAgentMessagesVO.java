package com.example.agentdeepseek.agent.model.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 子Agent消息列表（详情页消息区）。
 *
 * <p>数据源双轨：运行中读内存快照（最近 40 条），结束后读 {@code full_messages}。
 * 单次最多返回 {@code MAX_MESSAGES} 条（尾部优先），超出用 {@code hasMore} 标记。</p>
 */
@Data
@Schema(description = "子Agent消息列表")
public class SubAgentMessagesVO {

    private String agentId;

    /** running / completed / failed / timeout */
    private String status;

    /** 已执行迭代数 */
    private int iteration;

    /** 是否因条数上限被截断（true=更早的消息未返回） */
    private boolean hasMore;

    private List<SubAgentMessageVO> messages;
}
