package com.example.agentdeepseek.mapper;

import com.example.agentdeepseek.model.entity.P2pAgentConversation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * P2P Agent 会话映射 Mapper（{@code p2p_agent_conversation}）。
 *
 * <p>SQL 全部外置在 {@code resources/mapper/p2p/P2pAgentConversationMapper.xml}（批次 13）。</p>
 */
@Mapper
@Repository
public interface P2pAgentConversationMapper {

    /** 动态建表 */
    void createTableIfNotExists();

    /** 建索引 */
    void createIndexPeerAgent();

    void createIndexConv();

    void createUniqueIndex();

    /** 插入新映射（回填自增主键） */
    int insert(P2pAgentConversation mapping);

    /** 根据 peerId + agentConfigId 查找映射 */
    P2pAgentConversation findByPeerAndAgent(@Param("peerId") String peerId,
                                             @Param("agentConfigId") Long agentConfigId);

    /** 更新会话映射的 updatedAt */
    int updateTime(@Param("id") Long id);

    /** 根据 peerId + agentConfigId 删除映射（用于 conversation 被删除后重建） */
    int deleteByPeerAndAgent(@Param("peerId") String peerId, @Param("agentConfigId") Long agentConfigId);

    /** 根据 peerId 查询所有映射 */
    List<P2pAgentConversation> findByPeerId(@Param("peerId") String peerId);
}
