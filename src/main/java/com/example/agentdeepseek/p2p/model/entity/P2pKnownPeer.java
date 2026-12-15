package com.example.agentdeepseek.p2p.model.entity;

import java.time.LocalDateTime;

/**
 * P2P 已知节点实体（机器特征记忆）
 */
public class P2pKnownPeer {

    private String peerId;
    private String name;
    private String remark;
    private String address;
    private String certFingerprint;
    /** 对端公钥（Base64 X.509）——已授权设备的身份校验凭据；未授权时为 null */
    private String publicKey;
    /** 是否已由本机用户手动确认信任（1=信任，0=未信任） */
    private int trusted;
    /** 授权能力范围（逗号分隔：chat,file,agent）；默认全开 */
    private String permissions;
    private LocalDateTime firstConnectedAt;
    private LocalDateTime lastConnectedAt;
    private int connectCount;

    public P2pKnownPeer() {}

    public String getPeerId() { return peerId; }
    public void setPeerId(String peerId) { this.peerId = peerId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
    public String getCertFingerprint() { return certFingerprint; }
    public void setCertFingerprint(String certFingerprint) { this.certFingerprint = certFingerprint; }
    public String getPublicKey() { return publicKey; }
    public void setPublicKey(String publicKey) { this.publicKey = publicKey; }
    public int getTrusted() { return trusted; }
    public void setTrusted(int trusted) { this.trusted = trusted; }
    public String getPermissions() { return permissions; }
    public void setPermissions(String permissions) { this.permissions = permissions; }
    public LocalDateTime getFirstConnectedAt() { return firstConnectedAt; }
    public void setFirstConnectedAt(LocalDateTime firstConnectedAt) { this.firstConnectedAt = firstConnectedAt; }
    public LocalDateTime getLastConnectedAt() { return lastConnectedAt; }
    public void setLastConnectedAt(LocalDateTime lastConnectedAt) { this.lastConnectedAt = lastConnectedAt; }
    public int getConnectCount() { return connectCount; }
    public void setConnectCount(int connectCount) { this.connectCount = connectCount; }
}
