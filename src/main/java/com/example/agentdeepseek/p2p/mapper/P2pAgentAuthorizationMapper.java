package com.example.agentdeepseek.p2p.mapper;

import com.example.agentdeepseek.p2p.model.entity.P2pAgentAuthorization;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * P2P Agent 授权记录 Mapper（{@code p2p_agent_authorization}）。
 *
 * <p>SQL 全部外置在 {@code resources/mapper/p2p/P2pAgentAuthorizationMapper.xml}（批次 13）。</p>
 */
@Mapper
@Repository
public interface P2pAgentAuthorizationMapper {

    /** 插入或激活授权（MERGE 语义：存在则更新为 active，否则插入） */
    int upsert(P2pAgentAuthorization auth);

    /** 取消授权（更新状态为 cancelled） */
    int cancel(@Param("peerId") String peerId, @Param("agentConfigId") Long agentConfigId,
               @Param("direction") String direction);

    /** 查询指定方向的授权列表（仅 active） */
    List<P2pAgentAuthorization> findActiveByPeerAndDirection(@Param("peerId") String peerId,
                                                              @Param("direction") String direction);

    /** 查询所有 active 授权 */
    List<P2pAgentAuthorization> findAllActive();

    /** 检查特定授权是否 active */
    P2pAgentAuthorization findActive(@Param("peerId") String peerId, @Param("agentConfigId") Long agentConfigId,
                                      @Param("direction") String direction);
}
