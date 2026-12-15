package com.example.agentdeepseek.agent.service;

import com.example.agentdeepseek.agent.model.vo.SubAgentMessagesVO;
import com.example.agentdeepseek.agent.model.vo.SubAgentVO;

import java.util.List;

/**
 * 子Agent执行记录查询服务（只读 + 级联清理）。
 *
 * <p>从 {@code SubAgentController} 下沉（2026-12-08 架构规整）：控制器原先直接注入
 * {@code SubAgentLogMapper} 并自己做 VO 组装，属于「controller → mapper」的分层违规。
 * 现在查询与转换都在本域内完成，控制器只做参数接收与协议转换。</p>
 */
public interface SubAgentQueryService {

    /**
     * 查询某个会话下创建过的全部子Agent（按创建时间升序）。
     *
     * @param conversationId 主Agent会话 ID（必填）
     * @param turnId         可选：只返回某一轮创建的子Agent
     */
    List<SubAgentVO> listByConversation(Long conversationId, String turnId, Long userId);

    /** 级联删除某一轮创建的子Agent日志（重新生成 / 删除该轮消息时调用） */
    int deleteByParentTurnId(String turnId);

    /** 级联删除某个会话下的全部子Agent日志（删除会话时调用） */
    int deleteByConversationId(Long conversationId);

    /**
     * 子Agent详情（元信息）。
     *
     * @return 不存在返回 null
     */
    SubAgentVO detail(String agentId, Long userId);

    /**
     * 子Agent消息列表。
     *
     * <p>运行中读内存快照（最近 40 条），结束后读库里的完整消息历史。
     * 单次最多返回 200 条（尾部优先），超出用 {@code hasMore} 标记。</p>
     *
     * @return 不存在返回 null
     */
    SubAgentMessagesVO messages(String agentId, Long userId);

    /**
     * 流式订阅的权限闸门（2026-12-08）：该 Agent 是否属于该用户的会话。
     *
     * <p>fail-closed：userId 为空、agentId 不存在、会话归属不匹配一律返回 false。
     * agentId 是模型生成的字符串、可猜，不能只凭它订阅实时流。</p>
     */
    boolean canAccess(String agentId, Long userId);
}
