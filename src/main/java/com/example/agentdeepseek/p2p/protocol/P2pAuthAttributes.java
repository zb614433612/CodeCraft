package com.example.agentdeepseek.p2p.protocol;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;

/**
 * P2P 连接认证状态（挂在 Netty Channel 上）。
 *
 * <p><b>为什么放在 Channel 上而不是连接池里</b>：认证发生在「连接池注册之前」——
 * 未认证连接不应该进入连接池，否则业务代码会把它当成合法对端（能发文件、能调智能体）。
 * 因此认证状态与临时参数都随 Channel 生命周期走，认证通过后才注册进 ConnectionPool。</p>
 */
public final class P2pAuthAttributes {

    /** 是否已通过认证（未认证连接只允许 CONNECT_REQUEST 帧） */
    public static final AttributeKey<Boolean> AUTHENTICATED = AttributeKey.valueOf("p2p.authenticated");

    /** 对端自报的设备 ID（已通过格式白名单校验） */
    public static final AttributeKey<String> PEER_ID = AttributeKey.valueOf("p2p.peerId");

    /** 对端设备名称（展示用） */
    public static final AttributeKey<String> PEER_NAME = AttributeKey.valueOf("p2p.peerName");

    /** 对端公钥（Base64 X.509，首次确认后写入信任表） */
    public static final AttributeKey<String> PEER_PUBLIC_KEY = AttributeKey.valueOf("p2p.peerPublicKey");

    /** 对端证书指纹（自报，用于短码计算与展示；身份真伪靠签名保证） */
    public static final AttributeKey<String> PEER_FINGERPRINT = AttributeKey.valueOf("p2p.peerFingerprint");

    /** 客户端随机数（签名内容的第一段） */
    public static final AttributeKey<String> PEER_NONCE = AttributeKey.valueOf("p2p.peerNonce");

    /** 服务端随机数（签名内容的第二段） */
    public static final AttributeKey<String> SERVER_NONCE = AttributeKey.valueOf("p2p.serverNonce");

    /** 待用户确认的连接 ID（仅未信任设备首次连接时存在） */
    public static final AttributeKey<String> PENDING_ID = AttributeKey.valueOf("p2p.pendingId");

    private P2pAuthAttributes() {
    }

    public static boolean isAuthenticated(Channel channel) {
        return channel != null && Boolean.TRUE.equals(channel.attr(AUTHENTICATED).get());
    }

    /** 清理认证参数（断开/失败时调用，避免 Channel 复用时残留） */
    public static void clear(Channel channel) {
        if (channel == null) return;
        channel.attr(AUTHENTICATED).set(null);
        channel.attr(PEER_ID).set(null);
        channel.attr(PEER_NAME).set(null);
        channel.attr(PEER_PUBLIC_KEY).set(null);
        channel.attr(PEER_FINGERPRINT).set(null);
        channel.attr(PEER_NONCE).set(null);
        channel.attr(SERVER_NONCE).set(null);
        channel.attr(PENDING_ID).set(null);
    }
}
