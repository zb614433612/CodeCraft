package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.model.vo.PetPendingApprovalListVO;
import com.example.agentdeepseek.chat.model.vo.PetWatchScopeVO;

import java.util.List;

/**
 * 待处理授权查询 + 值守范围候选（只读，**按 userId 归属过滤**）。
 */
public interface PetApprovalQueryService {

    /**
     * 当前用户所有待处理授权（全局，不依赖 SSE / 不依赖会话页）。
     *
     * <p>「全局」仅指对**单个用户**全局：服务层逐条用
     * {@code ConversationService.getOwnedConversation(cid, userId)} 归属过滤，不属于本人的条目**直接丢弃**。
     * {@code userId == null} → 返回空列表（fail-closed）。</p>
     *
     * @param userId 当前登录用户 id
     * @return 待处理列表（按 createdAt 升序）；不抛异常
     */
    PetPendingApprovalListVO pending(Long userId);

    /**
     * 值守范围候选（运行中的会话）。天然用户隔离；同时是 {@code pet:watchStart.scope} 的归属白名单。
     *
     * @param userId 当前登录用户 id（null → 空列表）
     * @return 运行中会话（按 updatedAt 降序，第 1 个 = 最近活跃）
     */
    List<PetWatchScopeVO> watchScopes(Long userId);
}
