package com.example.agentdeepseek.conversation.mapper;

import com.example.agentdeepseek.conversation.model.entity.Conversation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 会话数据访问接口。
 *
 * <p><b>批次 8a 起 SQL 全部外置</b>：{@code src/main/resources/mapper/conversation/ConversationMapper.xml}。</p>
 *
 * <p>列表一律按 {@code updated_at DESC} 排序——它代表「最近活跃时间」（每轮对话开始时刷新），
 * 换成 {@code created_at} 会让聊过的老会话永远沉底。</p>
 */
@Mapper
@Repository
public interface ConversationMapper {

    /** 建表探测：表由 schema.sql 创建，这里只用于启动时确认连接可用 */
    int createTable();

    int insert(Conversation conversation);

    Optional<Conversation> selectById(Long id);

    List<Conversation> selectAll();

    List<Conversation> selectByUserId(Long userId);

    List<Conversation> selectByUserIdAndAgentType(@Param("userId") Long userId,
                                                 @Param("agentType") String agentType);

    List<Conversation> selectByUserIdAndAgentConfigId(@Param("userId") Long userId,
                                                      @Param("agentConfigId") Long agentConfigId);

    /** 只更新名称与更新时间，其余绑定字段不允许被重命名链路改掉 */
    int update(Conversation conversation);

    int delete(Long id);
}