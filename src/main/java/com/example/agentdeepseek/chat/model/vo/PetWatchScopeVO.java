package com.example.agentdeepseek.chat.model.vo;

import lombok.Data;

/**
 * 值守范围候选（{@code GET /api/pet/watch-scopes} 的元素）。
 *
 * <p>它同时是 {@code pet:watchStart.scope} 的**归属白名单**：scope 里出现不在本列表的 conversationId
 * → 主进程返回 {@code SCOPE_INVALID} 并拒绝启动（BLK-1 的第 4 道闸）。</p>
 */
@Data
public class PetWatchScopeVO {

    private Long conversationId;
    private String title;
    private Long elapsedSec;

    public PetWatchScopeVO() {
    }

    public PetWatchScopeVO(Long conversationId, String title, Long elapsedSec) {
        this.conversationId = conversationId;
        this.title = title;
        this.elapsedSec = elapsedSec;
    }
}
