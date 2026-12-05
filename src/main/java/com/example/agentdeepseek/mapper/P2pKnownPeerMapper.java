package com.example.agentdeepseek.mapper;

import com.example.agentdeepseek.model.entity.P2pKnownPeer;
import org.apache.ibatis.annotations.*;
import org.springframework.stereotype.Repository;

import java.util.List;

@Mapper
@Repository
public interface P2pKnownPeerMapper {

    /** 动态建表（含连接认证字段） */
    @Update("CREATE TABLE IF NOT EXISTS p2p_known_peer (" +
            "peer_id VARCHAR(64) PRIMARY KEY, " +
            "name VARCHAR(100) DEFAULT '', " +
            "remark VARCHAR(100) DEFAULT '', " +
            "address VARCHAR(200) DEFAULT '', " +
            "cert_fingerprint VARCHAR(255) DEFAULT '', " +
            "public_key TEXT, " +
            "trusted INT DEFAULT 0, " +
            "permissions VARCHAR(100) DEFAULT 'chat,file,agent', " +
            "first_connected_at DATETIME, " +
            "last_connected_at DATETIME, " +
            "connect_count INT DEFAULT 0)")
    void createTableIfNotExists();

    /** 兼容旧表：补充认证字段（列已存在时 H2 会忽略；调用方仍需 catch 旧版 H2 的异常） */
    @Update("ALTER TABLE p2p_known_peer ADD COLUMN IF NOT EXISTS public_key TEXT")
    void addPublicKeyColumn();

    @Update("ALTER TABLE p2p_known_peer ADD COLUMN IF NOT EXISTS trusted INT DEFAULT 0")
    void addTrustedColumn();

    @Update("ALTER TABLE p2p_known_peer ADD COLUMN IF NOT EXISTS permissions VARCHAR(100) DEFAULT 'chat,file,agent'")
    void addPermissionsColumn();

    /** 插入或更新（握手时调用） */
    @Insert("MERGE INTO p2p_known_peer (peer_id, name, address, cert_fingerprint, first_connected_at, last_connected_at, connect_count) " +
            "KEY(peer_id) VALUES (#{peerId}, #{name}, #{address}, #{certFingerprint}, NOW(), NOW(), 1)")
    int upsertOnHandshake(P2pKnownPeer peer);

    /** 仅更新最后连接时间和次数（重复连接时） */
    @Update("UPDATE p2p_known_peer SET last_connected_at = NOW(), connect_count = connect_count + 1 WHERE peer_id = #{peerId}")
    int updateConnectTime(@Param("peerId") String peerId);

    /** 更新名称（握手带过来的AI配置名称） */
    @Update("UPDATE p2p_known_peer SET name = #{name} WHERE peer_id = #{peerId}")
    int updateName(@Param("peerId") String peerId, @Param("name") String name);

    /** 设置/更新备注 */
    @Update("UPDATE p2p_known_peer SET remark = #{remark} WHERE peer_id = #{peerId}")
    int updateRemark(@Param("peerId") String peerId, @Param("remark") String remark);

    /** 查询单个节点 */
    @Select("SELECT * FROM p2p_known_peer WHERE peer_id = #{peerId}")
    @Results(id = "knownPeerResult", value = {
        @Result(property = "peerId", column = "peer_id"),
        @Result(property = "name", column = "name"),
        @Result(property = "remark", column = "remark"),
        @Result(property = "address", column = "address"),
        @Result(property = "certFingerprint", column = "cert_fingerprint"),
        @Result(property = "publicKey", column = "public_key"),
        @Result(property = "trusted", column = "trusted"),
        @Result(property = "permissions", column = "permissions"),
        @Result(property = "firstConnectedAt", column = "first_connected_at"),
        @Result(property = "lastConnectedAt", column = "last_connected_at"),
        @Result(property = "connectCount", column = "connect_count")
    })
    P2pKnownPeer findByPeerId(@Param("peerId") String peerId);

    /** 查询所有已知节点 */
    @Select("SELECT * FROM p2p_known_peer ORDER BY last_connected_at DESC")
    @ResultMap("knownPeerResult")
    List<P2pKnownPeer> findAll();

    /** 彻底删除节点（同时需要手动删除聊天记录） */
    @Delete("DELETE FROM p2p_known_peer WHERE peer_id = #{peerId}")
    int deleteByPeerId(@Param("peerId") String peerId);

    // ==================== 连接认证（人工确认 + 公钥签名） ====================

    /**
     * 按公钥查已信任设备。
     *
     * <p>用公钥而不是证书指纹做匹配：指纹是整个证书的哈希，无法从公钥推导；
     * 而验签只需要公钥，所以信任表以公钥为凭据，指纹仅用于展示与短码计算。</p>
     */
    @Select("SELECT * FROM p2p_known_peer WHERE public_key = #{publicKey} AND trusted = 1")
    @ResultMap("knownPeerResult")
    P2pKnownPeer findTrustedByPublicKey(@Param("publicKey") String publicKey);

    /** 查询所有已信任设备 */
    @Select("SELECT * FROM p2p_known_peer WHERE trusted = 1 ORDER BY last_connected_at DESC")
    @ResultMap("knownPeerResult")
    List<P2pKnownPeer> findAllTrusted();

    /** 用户确认后写入信任（不存在则插入，存在则更新凭据） */
    @Insert("MERGE INTO p2p_known_peer (peer_id, name, address, cert_fingerprint, public_key, trusted, permissions, first_connected_at, last_connected_at, connect_count) " +
            "KEY(peer_id) VALUES (#{peerId}, #{name}, '', #{certFingerprint}, #{publicKey}, 1, 'chat,file,agent', NOW(), NOW(), 1)")
    int markTrusted(@Param("peerId") String peerId,
                    @Param("name") String name,
                    @Param("certFingerprint") String certFingerprint,
                    @Param("publicKey") String publicKey);

    /** 吊销信任：清除公钥但不删记录（聊天记录保留） */
    @Update("UPDATE p2p_known_peer SET trusted = 0, public_key = NULL WHERE peer_id = #{peerId}")
    int revokeTrust(@Param("peerId") String peerId);
}
