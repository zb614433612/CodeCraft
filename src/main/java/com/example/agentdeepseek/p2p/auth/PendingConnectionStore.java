package com.example.agentdeepseek.p2p.auth;

import io.netty.channel.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 待用户确认的连接请求（内存队列 + 超时清理）。
 *
 * <p><b>为什么放内存而不是数据库</b>：待确认请求的生命周期只有几十秒，且必须绑定
 * 「当前这条 TCP 连接」（Channel 持有）——落库既无必要，也无法跨进程恢复 Channel。
 * 进程重启后连接本来就不存在了，内存队列自动清空正是期望行为。</p>
 */
@Slf4j
@Component
public class PendingConnectionStore {

    /** 待确认请求的有效期（毫秒）：超时自动拒绝并断开 */
    public static final long TTL_MS = 60_000L;

    /**
     * 待确认队列上限（2026-12-05 复审补）。
     *
     * <p>未认证连接每发一次 CONNECT_REQUEST 就建一条 pending（含 Channel 引用），
     * 若不设上限，局域网内任意设备可开大量连接把内存与文件句柄耗尽（DoS）——
     * 每条都要 60 秒才过期。32 远高于正常人工确认场景（线下面对面），
     * 又能把资源占用钉在可控范围。</p>
     */
    private static final int MAX_PENDING = 32;

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    /** 一条待确认连接 */
    public static class Pending {
        private final String id;
        private final String peerId;
        private final String peerName;
        private final String fingerprint;
        private final String publicKey;
        private final String remoteAddress;
        private final String shortCode;
        private final Channel channel;
        private final long createdAt;

        /** 用户是否已点「允许」 */
        private volatile boolean approved;
        /** 客户端签名是否已验签通过 */
        private volatile boolean signatureVerified;

        public Pending(String id, String peerId, String peerName, String fingerprint, String publicKey,
                       String remoteAddress, String shortCode, Channel channel) {
            this.id = id;
            this.peerId = peerId;
            this.peerName = peerName;
            this.fingerprint = fingerprint;
            this.publicKey = publicKey;
            this.remoteAddress = remoteAddress;
            this.shortCode = shortCode;
            this.channel = channel;
            this.createdAt = System.currentTimeMillis();
        }

        public String getId() { return id; }
        public String getPeerId() { return peerId; }
        public String getPeerName() { return peerName; }
        public String getFingerprint() { return fingerprint; }
        public String getPublicKey() { return publicKey; }
        public String getRemoteAddress() { return remoteAddress; }
        public String getShortCode() { return shortCode; }
        public Channel getChannel() { return channel; }
        public long getCreatedAt() { return createdAt; }
        public boolean isApproved() { return approved; }
        public void setApproved(boolean approved) { this.approved = approved; }
        public boolean isSignatureVerified() { return signatureVerified; }
        public void setSignatureVerified(boolean signatureVerified) { this.signatureVerified = signatureVerified; }
        public boolean isExpired(long now) { return now - createdAt > TTL_MS; }
    }

    /** 创建待确认记录；队列已满时返回 null（调用方应拒绝该连接） */
    public Pending create(String peerId, String peerName, String fingerprint, String publicKey,
                          String remoteAddress, String shortCode, Channel channel) {
        if (pending.size() >= MAX_PENDING) {
            log.warn("[P2P-Auth] 待确认连接已达上限 {}，拒绝新连接: peer={}", MAX_PENDING, peerId);
            return null;
        }
        String id = UUID.randomUUID().toString().replace("-", "");
        Pending p = new Pending(id, peerId, peerName, fingerprint, publicKey, remoteAddress, shortCode, channel);
        pending.put(id, p);
        return p;
    }

    public Pending get(String id) {
        Pending p = id == null ? null : pending.get(id);
        return (p != null && !p.getChannel().isActive()) ? null : p;
    }

    /** 按 Channel 查（同一 Channel 只应有一条待确认记录） */
    public Pending findByChannel(Channel channel) {
        for (Pending p : pending.values()) {
            if (p.getChannel() == channel) return p;
        }
        return null;
    }

    public Collection<Pending> list() {
        return new ArrayList<>(pending.values());
    }

    public void remove(String id) {
        if (id != null) pending.remove(id);
    }

    /** 清理超时或连接已断开的记录，返回被清理的项（调用方负责发拒绝帧/关连接） */
    public Collection<Pending> cleanupExpired() {
        long now = System.currentTimeMillis();
        Collection<Pending> removed = new ArrayList<>();
        for (Pending p : pending.values()) {
            if (p.isExpired(now) || !p.getChannel().isActive()) {
                pending.remove(p.getId());
                removed.add(p);
            }
        }
        return removed;
    }
}
