package com.example.agentdeepseek.p2p.mapper;

import com.example.agentdeepseek.p2p.model.entity.P2pChatMessage;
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

    int insert(P2pChatMessage message);

    List<P2pChatMessage> findByPeerId(@Param("peerId") String peerId, @Param("offset") int offset, @Param("limit") int limit);

    int deleteByPeerId(@Param("peerId") String peerId);

    /** 按 transferId 查找消息（用于获取文件本地路径） */
    P2pChatMessage findByTransferId(@Param("transferId") String transferId);
}
