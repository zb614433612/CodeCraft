package com.example.agentdeepseek.p2p.service;

import com.example.agentdeepseek.p2p.model.entity.P2pKnownPeer;

import java.util.List;

/**
 * 已知节点（对端设备）服务（批次 1 新增）。
 *
 * <p>为什么抽出来：{@code P2pController} 原先直接注入数据访问接口读写 known peer，
 * 违反「controller → service → mapper」的分层约定。这里只做转发，不改任何语义。</p>
 */
public interface P2pPeerService {

    /** 按对端 ID 查已知节点（不存在返回 null） */
    P2pKnownPeer findByPeerId(String peerId);

    /** 全部已知节点（含离线） */
    List<P2pKnownPeer> findAll();

    /** 删除某个对端的已知节点记录 */
    void deleteByPeerId(String peerId);

    /** 更新备注 */
    void updateRemark(String peerId, String remark);
}