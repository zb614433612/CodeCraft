package com.example.agentdeepseek.p2p.service;

import com.example.agentdeepseek.p2p.mapper.P2pChatMessageMapper;
import com.example.agentdeepseek.p2p.model.entity.P2pChatMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * P2P 聊天记录服务
 */
@Service
public class P2pChatService {

    private static final Logger log = LoggerFactory.getLogger(P2pChatService.class);

    /**
     * 历史消息单次最多返回条数（2026-11-16 新增）。
     *
     * <p>原 Controller 的 {@code limit} 默认 50 且无上限，一次传百万级会把整张表
     * 读进内存再构造 Map 列表返回。这里以 200 为上限：前端一次只展示一屏，
     * 需要更早的历史应通过 offset 分页，而不是一次全取。</p>
     */
    private static final int MAX_PAGE_LIMIT = 200;

    private final P2pChatMessageMapper mapper;

    public P2pChatService(P2pChatMessageMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 保存消息
     */
    public void saveMessage(String peerId, String senderName, String content, String direction) {
        saveMessage(peerId, senderName, content, direction, "chat", null, null);
    }

    /**
     * 保存消息（带消息类型和Agent关联）
     */
    public void saveMessage(String peerId, String senderName, String content, String direction,
                            String messageType, Long agentConfigId, String agentName) {
        P2pChatMessage msg = new P2pChatMessage(peerId, senderName, content, direction,
                messageType, agentConfigId, agentName, LocalDateTime.now());
        mapper.insert(msg);
    }

    /**
     * 保存文件传输消息（带完整文件元信息）
     */
    public void saveFileMessage(String peerId, String senderName, String content, String direction,
                                String messageType, String fileName, Long fileSize, String mimeType,
                                String fileCategory, String transferId, String fileStatus, String localPath) {
        P2pChatMessage msg = new P2pChatMessage(peerId, senderName, content, direction,
                messageType, null, null, LocalDateTime.now());
        msg.setFileName(fileName);
        msg.setFileSize(fileSize);
        msg.setMimeType(mimeType);
        msg.setFileCategory(fileCategory);
        msg.setTransferId(transferId);
        msg.setFileStatus(fileStatus);
        msg.setLocalPath(localPath);
        mapper.insert(msg);
    }

    /**
     * 获取历史消息（分页，默认最新 50 条）。
     *
     * <p><b>⚠️ 必须钳制参数（2026-11-16 修复）</b>：offset / limit 由 Controller
     * 直接取自 {@code @RequestParam}，此前无任何上限。风险两点：</p>
     * <ul>
     *   <li>{@code limit} 传极大值（如 1000000）→ 一次把整张表捞进内存，构造成 Map 列表
     *       再序列化返回，属于可被外部触发的内存/带宽放大（Peer 通道是可连入的入口）；</li>
     *   <li>{@code offset} 传负数或极大值 → SQL 报错或返回不可预期结果。</li>
     * </ul>
     * <p>这里统一收敛：offset 至少 0，limit 夹到 [1, MAX_PAGE_LIMIT]。放在 Service 层
     * 而不是 Controller，是因为其他调用方（如未来新增的回溯接口）也走同一入口。</p>
     */
    public List<P2pChatMessage> getHistory(String peerId, int offset, int limit) {
        int safeOffset = Math.max(offset, 0);
        int safeLimit = Math.max(1, Math.min(limit, MAX_PAGE_LIMIT));
        return mapper.findByPeerId(peerId, safeOffset, safeLimit);
    }

    /**
     * 删除指定节点的聊天记录
     */
    public void deleteByPeerId(String peerId) {
        int count = mapper.deleteByPeerId(peerId);
        log.info("[P2P] Deleted {} chat messages for peer: {}", count, peerId);
    }

    /**
     * 按 transferId 查找文件消息（用于获取本地存储路径）
     */
    public P2pChatMessage findByTransferId(String transferId) {
        return mapper.findByTransferId(transferId);
    }
}
