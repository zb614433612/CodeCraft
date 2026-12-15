package com.example.agentdeepseek.mapper;

import com.example.agentdeepseek.model.entity.P2pAgentAuthorization;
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

    /**
     * 动态建表。
     * <p>
     * ⚠️ agent_avatar 必须是 VARCHAR(255)：Agent 头像既可能是 emoji（几个字符），
     * 也可能是一张图片的 URL（如 /api/avatar/file/xxx.jpg，实测 53 字符）。
     * 历史上这里是 VARCHAR(20)，导致「头像用图片」的 Agent 授权时
     * MERGE 写入报 Value too long → 接口 500。对齐 agent_config.avatar / sys_user.avatar 的 255。
     * </p>
     */
    void createTableIfNotExists();

    /**
     * 老库列宽扩容：agent_avatar VARCHAR(20) → VARCHAR(255)。
     * <p>
     * CREATE TABLE IF NOT EXISTS 对已存在的表不生效，所以老用户升级后仍是窄列，
     * 授权接口会继续 500。这里用幂等 ALTER 兜底：H2/MySQL 下重复执行
     * 「改成同样的宽度」不会报错，可安全地在每次启动时调用。
     * </p>
     */
    void widenAgentAvatar();

    /** 建索引 */
    void createIndexPeerDir();

    void createIndexPeerAgent();

    void createUniqueIndex();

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
