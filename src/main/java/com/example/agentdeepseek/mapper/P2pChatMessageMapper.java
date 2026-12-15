package com.example.agentdeepseek.mapper;

import com.example.agentdeepseek.model.entity.P2pChatMessage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * P2P 聊天消息 Mapper（{@code p2p_chat_message}）。
 *
 * <p>SQL 全部外置在 {@code resources/mapper/p2p/P2pChatMessageMapper.xml}（批次 13）。</p>
 */
@Mapper
@Repository
public interface P2pChatMessageMapper {

    /** 动态建表（含新字段：message_type, agent_config_id, agent_name, 文件传输字段） */
    void createTableIfNotExists();

    /** 动态建索引 */
    void createIndexPeer();

    void createIndexTime();

    int insert(P2pChatMessage message);

    List<P2pChatMessage> findByPeerId(@Param("peerId") String peerId, @Param("offset") int offset, @Param("limit") int limit);

    int deleteByPeerId(@Param("peerId") String peerId);

    /** 按 transferId 查找消息（用于获取文件本地路径） */
    P2pChatMessage findByTransferId(@Param("transferId") String transferId);
}
