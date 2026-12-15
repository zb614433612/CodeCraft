package com.example.agentdeepseek.p2p.service.impl;

import com.example.agentdeepseek.p2p.mapper.P2pKnownPeerMapper;
import com.example.agentdeepseek.p2p.model.entity.P2pKnownPeer;
import com.example.agentdeepseek.p2p.service.P2pPeerService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 已知节点服务实现（批次 1 新增，按新规范：接口与实现分包、构造器注入）。
 */
@Service
@RequiredArgsConstructor
public class P2pPeerServiceImpl implements P2pPeerService {

    private final P2pKnownPeerMapper p2pKnownPeerMapper;

    @Override
    public P2pKnownPeer findByPeerId(String peerId) {
        if (peerId == null || peerId.isBlank()) {
            return null;
        }
        return p2pKnownPeerMapper.findByPeerId(peerId);
    }

    @Override
    public List<P2pKnownPeer> findAll() {
        return p2pKnownPeerMapper.findAll();
    }

    @Override
    public void deleteByPeerId(String peerId) {
        p2pKnownPeerMapper.deleteByPeerId(peerId);
    }

    @Override
    public void updateRemark(String peerId, String remark) {
        p2pKnownPeerMapper.updateRemark(peerId, remark);
    }
}