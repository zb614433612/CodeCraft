package com.example.agentdeepseek.mapper;

import com.example.agentdeepseek.model.entity.P2pKnownPeer;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * P2P 已知节点 Mapper（{@code p2p_known_peer}）。
 *
 * <p>SQL 全部外置在 {@code resources/mapper/p2p/P2pKnownPeerMapper.xml}（批次 13）。</p>
 */
@Mapper
@Repository
public interface P2pKnownPeerMapper {

    /** 动态建表（含连接认证字段） */
    void createTableIfNotExists();

    /** 兼容旧表：补充认证字段（列已存在时 H2 会忽略；调用方仍需 catch 旧版 H2 的异常） */
    void addPublicKeyColumn();

    void addTrustedColumn();

    void addPermissionsColumn();

    /** 插入或更新（握手时调用） */
    int upsertOnHandshake(P2pKnownPeer peer);

    /** 仅更新最后连接时间和次数（重复连接时） */
    int updateConnectTime(@Param("peerId") String peerId);

    /** 更新名称（握手带过来的AI配置名称） */
    int updateName(@Param("peerId") String peerId, @Param("name") String name);

    /** 设置/更新备注 */
    int updateRemark(@Param("peerId") String peerId, @Param("remark") String remark);

    /** 查询单个节点 */
    P2pKnownPeer findByPeerId(@Param("peerId") String peerId);

    /** 查询所有已知节点 */
    List<P2pKnownPeer> findAll();

    /** 彻底删除节点（同时需要手动删除聊天记录） */
    int deleteByPeerId(@Param("peerId") String peerId);

    // ==================== 连接认证（人工确认 + 公钥签名） ====================

    /**
     * 按公钥查已信任设备。
     *
     * <p>用公钥而不是证书指纹做匹配：指纹是整个证书的哈希，无法从公钥推导；
     * 而验签只需要公钥，所以信任表以公钥为凭据，指纹仅用于展示与短码计算。</p>
     */
    P2pKnownPeer findTrustedByPublicKey(@Param("publicKey") String publicKey);

    /** 查询所有已信任设备 */
    List<P2pKnownPeer> findAllTrusted();

    /** 用户确认后写入信任（不存在则插入，存在则更新凭据） */
    int markTrusted(@Param("peerId") String peerId,
                    @Param("name") String name,
                    @Param("certFingerprint") String certFingerprint,
                    @Param("publicKey") String publicKey);

    /** 吊销信任：清除公钥但不删记录（聊天记录保留） */
    int revokeTrust(@Param("peerId") String peerId);
}
