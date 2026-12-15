package com.example.agentdeepseek.p2p.auth;

import com.example.agentdeepseek.mapper.P2pKnownPeerMapper;
import com.example.agentdeepseek.model.entity.P2pKnownPeer;
import com.example.agentdeepseek.p2p.connection.P2pConnectionManager;
import com.example.agentdeepseek.p2p.connection.PeerInfo;
import com.example.agentdeepseek.p2p.message.MessageHandler;
import com.example.agentdeepseek.p2p.protocol.MessageFrame;
import com.example.agentdeepseek.p2p.protocol.MessageType;
import com.example.agentdeepseek.p2p.protocol.P2pAuthAttributes;
import com.example.agentdeepseek.p2p.security.P2pAuthProtocol;
import com.example.agentdeepseek.p2p.security.P2pTlsManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.security.PublicKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * P2P 连接认证服务（人工确认 + 公钥签名）。
 *
 * <pre>
 * 首次连接（设备未信任）：
 *   客户端 CONNECT_REQUEST(peerId, 公钥, 随机数) ──▶ 服务端
 *   服务端 AUTH_CHALLENGE(服务端随机数) ──────────▶ 客户端
 *   双方各自算出同一个 6 位核对码，本机用户核对后点「允许」
 *   客户端 CONNECT_REQUEST(签名) ───────────────▶ 服务端验签
 *   服务端 CONNECT_RESULT(accepted) ────────────▶ 客户端（此后才放行业务帧）
 *
 * 后续连接（设备已信任）：
 *   同样的挑战-签名流程，但服务端验签通过直接放行，不再弹窗
 * </pre>
 *
 * <p><b>安全边界</b>：未认证连接只允许 CONNECT_REQUEST 帧（MessageRouter 强制），
 * 因此「连上什么都做不了」；已信任设备每次连接都要用私钥签名，攻击者没有私钥，
 * 无法冒充已授权设备。</p>
 */
@Component
public class P2pConnectionAuthService implements MessageHandler {

    private static final Logger log = LoggerFactory.getLogger(P2pConnectionAuthService.class);

    /** 客户端等待对端确认的超时（秒） */
    public static final long AUTH_TIMEOUT_SECONDS = 30;

    private final P2pKnownPeerMapper knownPeerMapper;
    private final P2pTlsManager tlsHelper;
    private final PendingConnectionStore pendingStore;
    private final ObjectProvider<P2pConnectionManager> connectionManagerProvider;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 客户端侧：peerId → 等待认证结果的 future */
    private final Map<String, CompletableFuture<Boolean>> outgoingFutures = new ConcurrentHashMap<>();
    /** 客户端侧：peerId → 本机正在等待对方确认的核对码（供前端展示） */
    private final Map<String, String> outgoingCodes = new ConcurrentHashMap<>();

    public P2pConnectionAuthService(P2pKnownPeerMapper knownPeerMapper,
                                    P2pTlsManager tlsHelper,
                                    PendingConnectionStore pendingStore,
                                    ObjectProvider<P2pConnectionManager> connectionManagerProvider) {
        this.knownPeerMapper = knownPeerMapper;
        this.tlsHelper = tlsHelper;
        this.pendingStore = pendingStore;
        this.connectionManagerProvider = connectionManagerProvider;
        ensureAuthColumns();
    }

    /** 兼容旧库：补齐认证字段（列已存在时忽略） */
    private void ensureAuthColumns() {
        try {
            knownPeerMapper.createTableIfNotExists();
        } catch (Exception e) {
            log.debug("[P2P-Auth] 建表跳过: {}", e.getMessage());
        }
        try {
            knownPeerMapper.addPublicKeyColumn();
        } catch (Exception ignored) {
        }
        try {
            knownPeerMapper.addTrustedColumn();
        } catch (Exception ignored) {
        }
        try {
            knownPeerMapper.addPermissionsColumn();
        } catch (Exception ignored) {
        }
    }

    // ==================== MessageHandler（服务端：连接请求） ====================

    @Override
    public MessageType getSupportedType() {
        return MessageType.CONNECT_REQUEST;
    }

    @Override
    public void handle(ChannelHandlerContext ctx, String peerId, MessageFrame frame) {
        handleConnectRequest(ctx, frame);
    }

    /** 挑战帧处理器（客户端接收） */
    public MessageHandler challengeHandler() {
        return new SubHandler(MessageType.AUTH_CHALLENGE);
    }

    /** 认证结果处理器（客户端接收） */
    public MessageHandler resultHandler() {
        return new SubHandler(MessageType.CONNECT_RESULT);
    }

    private class SubHandler implements MessageHandler {
        private final MessageType type;

        SubHandler(MessageType type) {
            this.type = type;
        }

        @Override
        public MessageType getSupportedType() {
            return type;
        }

        @Override
        public void handle(ChannelHandlerContext ctx, String peerId, MessageFrame frame) {
            if (type == MessageType.AUTH_CHALLENGE) {
                handleChallenge(ctx, frame);
            } else {
                handleResult(ctx, frame);
            }
        }
    }

    // ==================== 服务端：处理连接请求 ====================

    private void handleConnectRequest(ChannelHandlerContext ctx, MessageFrame frame) {
        Channel channel = ctx.channel();
        JsonNode node;
        try {
            node = objectMapper.readTree(frame.getPayloadAsString());
        } catch (Exception e) {
            rejectAndClose(channel, "认证请求格式错误");
            return;
        }

        String peerId = sanitizePeerId(text(node, "peerId"));
        String publicKeyBase64 = text(node, "publicKey");
        String peerNonce = text(node, "nonce");
        String fingerprint = text(node, "fingerprint");
        String signature = text(node, "signature");
        String peerName = text(node, "name");
        if (peerId == null || isBlank(publicKeyBase64) || isBlank(peerNonce)) {
            rejectAndClose(channel, "认证请求缺少必要字段或设备 ID 非法");
            return;
        }

        // 第一阶段：记录对端参数并下发挑战
        String serverNonce = channel.attr(P2pAuthAttributes.SERVER_NONCE).get();
        if (serverNonce == null) {
            serverNonce = P2pAuthProtocol.generateNonce();
            channel.attr(P2pAuthAttributes.SERVER_NONCE).set(serverNonce);
            channel.attr(P2pAuthAttributes.PEER_ID).set(peerId);
            channel.attr(P2pAuthAttributes.PEER_NAME).set(peerName);
            channel.attr(P2pAuthAttributes.PEER_PUBLIC_KEY).set(publicKeyBase64);
            channel.attr(P2pAuthAttributes.PEER_FINGERPRINT).set(fingerprint);
            channel.attr(P2pAuthAttributes.PEER_NONCE).set(peerNonce);
        }

        ObjectNode challenge = objectMapper.createObjectNode();
        challenge.put("nonce", serverNonce);
        challenge.put("serverFingerprint", tlsHelper.getCertFingerprint());
        channel.writeAndFlush(new MessageFrame(MessageType.AUTH_CHALLENGE, challenge.toString()));

        P2pKnownPeer trusted = knownPeerMapper.findTrustedByPublicKey(publicKeyBase64);
        String shortCode = P2pAuthProtocol.shortCode(
                tlsHelper.getCertFingerprint(), fingerprint, serverNonce, peerNonce);

        if (isBlank(signature)) {
            // 未信任设备：进入待确认队列，等本机用户核对短码后手动确认
            if (trusted == null && channel.attr(P2pAuthAttributes.PENDING_ID).get() == null) {
                PendingConnectionStore.Pending p = pendingStore.create(peerId, peerName, fingerprint,
                        publicKeyBase64, String.valueOf(channel.remoteAddress()), shortCode, channel);
                // 队列已满（防 DoS）：拒绝并断开，不登记任何状态
                if (p == null) {
                    rejectAndClose(channel, "待确认连接过多，请稍后重试");
                    return;
                }
                channel.attr(P2pAuthAttributes.PENDING_ID).set(p.getId());
                log.info("[P2P-Auth] 新设备请求连接，等待本机确认: peerId={}, code={}, from={}",
                        peerId, shortCode, channel.remoteAddress());
            }
            return;
        }

        // 第二阶段：验签
        PublicKey publicKey;
        try {
            publicKey = P2pAuthProtocol.decodePublicKey(publicKeyBase64);
        } catch (Exception e) {
            rejectAndClose(channel, "公钥格式非法");
            return;
        }
        boolean valid = P2pAuthProtocol.verify(
                P2pAuthProtocol.signingPayload(peerNonce, serverNonce), signature, publicKey);
        if (!valid) {
            rejectAndClose(channel, "签名校验失败");
            return;
        }

        if (trusted != null) {
            /*
              信任记录与请求自报的 peerId 必须一致（2026-12-05 补）。
              信任查询用的是公钥，而 succeed() 注册连接池用的是请求里的 peerId。
              已信任设备 A 可以声明 peerId=B（另一台已信任设备）——验签用 A 的公钥照样通过，
              结果连接被注册成 B，A 就以 B 的身份调用接口 / 收文件，绕过「一机一身份」。
             */
            if (!trusted.getPeerId().equals(peerId)) {
                rejectAndClose(channel, "信任记录与设备 ID 不匹配");
                return;
            }
            succeed(channel);
            return;
        }

        String pendingId = channel.attr(P2pAuthAttributes.PENDING_ID).get();
        PendingConnectionStore.Pending pending = pendingStore.get(pendingId);
        if (pending == null) {
            rejectAndClose(channel, "认证请求已过期，请重新连接");
            return;
        }
        pending.setSignatureVerified(true);
        if (pending.isApproved()) {
            succeed(channel);
        } else {
            log.info("[P2P-Auth] 签名已通过，等待用户确认: peerId={}, code={}", peerId, pending.getShortCode());
        }
    }

    // ==================== 客户端：发起认证 ====================

    /**
     * 客户端连接建立后调用：发认证请求并等待对端确认。
     *
     * @return true=对端已确认且本机已完成签名；false=被拒/超时
     */
    public CompletableFuture<Boolean> authenticateOutgoing(Channel channel, String peerId, String peerName) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        outgoingFutures.put(peerId, future);

        String nonce = P2pAuthProtocol.generateNonce();
        channel.attr(P2pAuthAttributes.PEER_ID).set(peerId);
        channel.attr(P2pAuthAttributes.PEER_NAME).set(peerName);
        channel.attr(P2pAuthAttributes.PEER_NONCE).set(nonce);

        ObjectNode request = objectMapper.createObjectNode();
        request.put("peerId", peerId);
        request.put("name", peerName == null ? "" : peerName);
        request.put("publicKey", P2pAuthProtocol.encodePublicKey(tlsHelper.getPublicKey()));
        request.put("nonce", nonce);
        request.put("fingerprint", tlsHelper.getCertFingerprint());
        request.put("version", 1);
        channel.writeAndFlush(new MessageFrame(MessageType.CONNECT_REQUEST, request.toString()));

        return future.orTimeout(AUTH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .exceptionally(e -> {
                    outgoingFutures.remove(peerId);
                    outgoingCodes.remove(peerId);
                    log.warn("[P2P-Auth] 等待对端确认超时: {}", peerId);
                    return false;
                });
    }

    /** 客户端收到挑战：算核对码、签名、回传 */
    private void handleChallenge(ChannelHandlerContext ctx, MessageFrame frame) {
        Channel channel = ctx.channel();
        JsonNode node;
        try {
            node = objectMapper.readTree(frame.getPayloadAsString());
        } catch (Exception e) {
            failOutgoing(channel, "挑战格式错误");
            return;
        }

        String serverNonce = text(node, "nonce");
        String serverFingerprint = text(node, "serverFingerprint");
        String peerId = channel.attr(P2pAuthAttributes.PEER_ID).get();
        String peerNonce = channel.attr(P2pAuthAttributes.PEER_NONCE).get();
        if (isBlank(serverNonce) || peerId == null || peerNonce == null) {
            failOutgoing(channel, "挑战参数缺失");
            return;
        }
        channel.attr(P2pAuthAttributes.SERVER_NONCE).set(serverNonce);

        String code = P2pAuthProtocol.shortCode(
                tlsHelper.getCertFingerprint(), serverFingerprint, peerNonce, serverNonce);
        outgoingCodes.put(peerId, code);
        log.info("[P2P-Auth] 收到对方挑战，核对码: {}（请与对方屏幕核对）", code);

        try {
            String signature = P2pAuthProtocol.sign(
                    P2pAuthProtocol.signingPayload(peerNonce, serverNonce), tlsHelper.getPrivateKey());
            ObjectNode request = objectMapper.createObjectNode();
            request.put("peerId", peerId);
            request.put("name", channel.attr(P2pAuthAttributes.PEER_NAME).get());
            request.put("publicKey", P2pAuthProtocol.encodePublicKey(tlsHelper.getPublicKey()));
            request.put("nonce", peerNonce);
            request.put("fingerprint", tlsHelper.getCertFingerprint());
            request.put("signature", signature);
            channel.writeAndFlush(new MessageFrame(MessageType.CONNECT_REQUEST, request.toString()));
        } catch (Exception e) {
            failOutgoing(channel, "签名失败: " + e.getMessage());
        }
    }

    /** 客户端收到认证结果 */
    private void handleResult(ChannelHandlerContext ctx, MessageFrame frame) {
        Channel channel = ctx.channel();
        /*
         * 只处理「本机发起的出站连接」的认证结果（2026-12-05 补）。
         *
         * <p>服务端是单向 TLS（不要求客户端证书），任何能连到 P2P 端口的设备都能建立连接并
         * 发送 CONNECT_RESULT。若不校验来源，攻击者连上后直接发一条 {"accepted":true}
         * 就能把 AUTHENTICATED 置为 true，MessageRouter 的闸门随之失效
         * （聊天注入 / 调智能体 / 文件传输全部放行）——整个认证设计被绕过。</p>
         *
         * <p>出站连接才有 PEER_ID（在 authenticateOutgoing 里设置）与 outgoingFutures 条目；
         * 入站连接收到本帧一律断开。</p>
         */
        String peerId = channel.attr(P2pAuthAttributes.PEER_ID).get();
        if (peerId == null || !outgoingFutures.containsKey(peerId)) {
            log.warn("[P2P-Auth] 收到未经请求的 CONNECT_RESULT，已断开: {}", channel.remoteAddress());
            P2pAuthAttributes.clear(channel);
            channel.close();
            return;
        }

        boolean accepted = false;
        String reason = "";
        try {
            JsonNode node = objectMapper.readTree(frame.getPayloadAsString());
            accepted = node.path("accepted").asBoolean(false);
            reason = text(node, "reason");
        } catch (Exception ignored) {
        }

        if (accepted) {
            channel.attr(P2pAuthAttributes.AUTHENTICATED).set(true);
            log.info("[P2P-Auth] 连接已被对端确认: {}", peerId);
        } else {
            log.warn("[P2P-Auth] 连接被对端拒绝: {}（{}）", peerId, reason);
            channel.close();
        }
        if (peerId != null) {
            CompletableFuture<Boolean> future = outgoingFutures.remove(peerId);
            if (future != null) future.complete(accepted);
            outgoingCodes.remove(peerId);
        }
    }

    // ==================== 用户确认（Controller 调用） ====================

    /** 本机用户点击「允许」：写入信任表；若客户端签名已通过则立即放行 */
    public synchronized boolean approve(String pendingId) {
        PendingConnectionStore.Pending p = pendingStore.get(pendingId);
        if (p == null || !p.getChannel().isActive()) {
            return false;
        }
        try {
            knownPeerMapper.markTrusted(p.getPeerId(), p.getPeerName(), p.getFingerprint(), p.getPublicKey());
        } catch (Exception e) {
            log.error("[P2P-Auth] 写入信任表失败: {}", e.getMessage(), e);
            return false;
        }
        p.setApproved(true);
        log.info("[P2P-Auth] 用户已确认设备: peerId={}, name={}", p.getPeerId(), p.getPeerName());
        if (p.isSignatureVerified()) {
            succeed(p.getChannel());
        }
        return true;
    }

    /** 本机用户点击「拒绝」 */
    public void reject(String pendingId) {
        PendingConnectionStore.Pending p = pendingStore.get(pendingId);
        if (p == null) return;
        rejectAndClose(p.getChannel(), "用户拒绝了该连接");
    }

    /** 待确认连接列表（供前端展示核对码） */
    public List<Map<String, Object>> listPending() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (PendingConnectionStore.Pending p : pendingStore.list()) {
            if (!p.getChannel().isActive()) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", p.getId());
            item.put("peerId", p.getPeerId());
            item.put("peerName", p.getPeerName());
            item.put("fingerprint", p.getFingerprint());
            item.put("remoteAddress", p.getRemoteAddress());
            item.put("shortCode", p.getShortCode());
            item.put("createdAt", p.getCreatedAt());
            item.put("signatureVerified", p.isSignatureVerified());
            list.add(item);
        }
        return list;
    }

    /** 已信任设备列表 */
    public List<Map<String, Object>> listTrusted() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (P2pKnownPeer peer : knownPeerMapper.findAllTrusted()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("peerId", peer.getPeerId());
            item.put("name", peer.getName());
            item.put("remark", peer.getRemark());
            item.put("certFingerprint", peer.getCertFingerprint());
            item.put("permissions", peer.getPermissions());
            item.put("lastConnectedAt", peer.getLastConnectedAt());
            list.add(item);
        }
        return list;
    }

    /** 吊销设备信任（下次连接需重新确认） */
    public boolean revoke(String peerId) {
        int updated = knownPeerMapper.revokeTrust(peerId);
        P2pConnectionManager manager = connectionManagerProvider.getIfAvailable();
        if (manager != null) {
            manager.disconnect(peerId);
        }
        log.info("[P2P-Auth] 已吊销设备信任: peerId={}, updated={}", peerId, updated);
        return updated > 0;
    }

    /** 本机正在等待对方确认的连接（含核对码，供前端展示） */
    public List<Map<String, Object>> listOutgoing() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map.Entry<String, String> entry : outgoingCodes.entrySet()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("peerId", entry.getKey());
            item.put("shortCode", entry.getValue());
            list.add(item);
        }
        return list;
    }

    // ==================== 内部：放行 / 拒绝 / 清理 ====================

    private void succeed(Channel channel) {
        String peerId = channel.attr(P2pAuthAttributes.PEER_ID).get();
        if (peerId == null) {
            channel.close();
            return;
        }
        String name = channel.attr(P2pAuthAttributes.PEER_NAME).get();
        String fingerprint = channel.attr(P2pAuthAttributes.PEER_FINGERPRINT).get();

        // 先标记认证，再注册连接池：业务代码从连接池拿到的一定是已认证连接
        channel.attr(P2pAuthAttributes.AUTHENTICATED).set(true);
        PeerInfo info = new PeerInfo(peerId, String.valueOf(channel.remoteAddress()), fingerprint, name);
        connectionPool().register(peerId, channel, info);

        ObjectNode result = objectMapper.createObjectNode();
        result.put("accepted", true);
        channel.writeAndFlush(new MessageFrame(MessageType.CONNECT_RESULT, result.toString()));

        String pendingId = channel.attr(P2pAuthAttributes.PENDING_ID).get();
        if (pendingId != null) {
            pendingStore.remove(pendingId);
            channel.attr(P2pAuthAttributes.PENDING_ID).set(null);
        }
        log.info("[P2P-Auth] 连接认证通过: peerId={}, name={}, from={}", peerId, name, channel.remoteAddress());
    }

    private void rejectAndClose(Channel channel, String reason) {
        log.warn("[P2P-Auth] 拒绝连接: {}（{}）", channel.remoteAddress(), reason);
        try {
            ObjectNode result = objectMapper.createObjectNode();
            result.put("accepted", false);
            result.put("reason", reason);
            channel.writeAndFlush(new MessageFrame(MessageType.CONNECT_RESULT, result.toString()));
        } catch (Exception ignored) {
        }
        channel.eventLoop().schedule((Runnable) channel::close, 300, TimeUnit.MILLISECONDS);
        String pendingId = channel.attr(P2pAuthAttributes.PENDING_ID).get();
        if (pendingId != null) pendingStore.remove(pendingId);
        P2pAuthAttributes.clear(channel);
    }

    private void failOutgoing(Channel channel, String reason) {
        String peerId = channel.attr(P2pAuthAttributes.PEER_ID).get();
        log.warn("[P2P-Auth] 客户端认证失败: {}（{}）", peerId, reason);
        if (peerId != null) {
            CompletableFuture<Boolean> future = outgoingFutures.remove(peerId);
            if (future != null) future.complete(false);
            outgoingCodes.remove(peerId);
        }
        channel.close();
    }

    /** 定时清理超时未确认的连接（60 秒） */
    @Scheduled(fixedDelay = 5000)
    public void cleanupExpiredPending() {
        for (PendingConnectionStore.Pending p : pendingStore.cleanupExpired()) {
            Channel channel = p.getChannel();
            if (channel.isActive()) {
                rejectAndClose(channel, "确认超时（" + (PendingConnectionStore.TTL_MS / 1000) + " 秒）");
            }
        }
    }

    // ==================== 工具 ====================

    private com.example.agentdeepseek.p2p.connection.ConnectionPool connectionPool() {
        return connectionManagerProvider.getObject().getConnectionPool();
    }

    /** 设备 ID 白名单：字母数字/下划线/连字符，长度 1~64（本机 ID 是 64 位 hex） */
    static String sanitizePeerId(String value) {
        if (value == null) return null;
        String v = value.trim();
        if (v.isEmpty() || v.length() > 64) return null;
        if (!v.matches("[A-Za-z0-9_-]+")) return null;
        return v;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
