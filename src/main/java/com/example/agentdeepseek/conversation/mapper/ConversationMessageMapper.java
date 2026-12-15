package com.example.agentdeepseek.conversation.mapper;

import com.example.agentdeepseek.conversation.model.entity.ConversationMessage;
import com.example.agentdeepseek.conversation.model.vo.TurnPromptVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 会话消息数据访问接口。
 *
 * <p><b>批次 8a 起 SQL 全部外置</b>：
 * {@code src/main/resources/mapper/conversation/ConversationMessageMapper.xml}。</p>
 *
 * <p>消息表是整库最大的一张表（实测单会话曾达 3 万条 / 4400 万字符），
 * 因此这里刻意保留了「按水位线增量拉取」「从尾部取最近 N 条」两个窄查询，
 * 不要把调用方改回全量 {@link #selectByConversationId}。</p>
 */
@Mapper
@Repository
public interface ConversationMessageMapper {

    int createTable();

    int insert(ConversationMessage message);

    /** 内存改写后同步落库，限定 role='USER' 防止误改其它角色 */
    int updateUserContent(@Param("id") Long id, @Param("content") String content);

    List<ConversationMessage> selectByConversationId(Long conversationId);

    /** 真实系统提示词数量（排除各类注入块） */
    long countRealSystemMessages(@Param("conversationId") Long conversationId);

    /** 某轮某类型消息数（注入块幂等去重） */
    long countByTurnIdAndMessageType(@Param("conversationId") Long conversationId,
                                     @Param("turnId") String turnId,
                                     @Param("messageType") String messageType);

    ConversationMessage selectLatestByMessageType(@Param("conversationId") Long conversationId,
                                                  @Param("messageType") String messageType);

    List<ConversationMessage> selectByTurnIdAndMessageType(@Param("conversationId") Long conversationId,
                                                           @Param("turnId") String turnId,
                                                           @Param("messageType") String messageType);

    /**
     * 按压缩水位线增量拉取构建上下文所需的消息。
     *
     * @param afterId 压缩水位线；没有压缩记录时不要调用本方法，仍走全量查询
     */
    List<ConversationMessage> selectForContext(@Param("conversationId") Long conversationId,
                                               @Param("afterId") long afterId);

    /**
     * 倒数第 offset+1 个正常用户消息的 id（按轮分页的页起点）。
     *
     * @param offset 倒数偏移量，调用方限定 0~49（XML 用字面量拼接，见 XML 注释）
     */
    Long selectNthUserMessageIdFromTail(@Param("conversationId") Long conversationId,
                                        @Param("beforeId") Long beforeId,
                                        @Param("offset") int offset);

    /** 某条消息之后累计的文本字符量（content + reasoning），用于压缩冷却判断 */
    long sumTextLengthAfterId(@Param("conversationId") Long conversationId,
                              @Param("afterId") Long afterId);

    List<ConversationMessage> selectRange(@Param("conversationId") Long conversationId,
                                          @Param("startId") Long startId,
                                          @Param("beforeId") Long beforeId);

    /** 从尾部倒序取最近 limit 条（返回顺序 id 降序，调用方需反转） */
    List<ConversationMessage> selectLatest(@Param("conversationId") Long conversationId,
                                           @Param("beforeId") Long beforeId,
                                           @Param("limit") int limit);

    long countBefore(@Param("conversationId") Long conversationId, @Param("startId") Long startId);

    ConversationMessage selectById(Long id);

    int deleteByConversationId(Long conversationId);

    /** 某轮最早一条消息 id（「从该轮起删除」的起点），找不到返回 null */
    Long selectFirstIdByTurnId(@Param("conversationId") Long conversationId,
                               @Param("turnId") String turnId);

    /** 丢弃 fromId 及其后所有消息（重新生成） */
    int deleteFromId(@Param("conversationId") Long conversationId, @Param("fromId") Long fromId);

    /** 批量取若干轮次的提问原文（改动回滚面板标注用） */
    List<TurnPromptVO> selectUserPromptsByTurnIds(@Param("conversationId") Long conversationId,
                                                  @Param("turnIds") List<String> turnIds);

    int delete(Long id);

    int updateContent(@Param("id") Long id, @Param("content") String content);

    int updateReasoning(@Param("id") Long id, @Param("reasoning") String reasoning);
}