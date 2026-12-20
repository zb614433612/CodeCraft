package com.example.agentdeepseek.chat.model.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 待处理授权列表（{@code GET /api/pet/approvals/pending} 的 data）。
 *
 * <p>{@code serverTime} 给主进程做单调对账（{@code waitedSeconds} 由服务端算，不依赖客户端时钟）。</p>
 */
@Data
public class PetPendingApprovalListVO {

    private int count;
    private long serverTime;
    /** 按 createdAt 升序（最久的在最前，先到先处理） */
    private List<PetPendingApprovalVO> pending = new ArrayList<>();

    public PetPendingApprovalListVO() {
    }

    public PetPendingApprovalListVO(int count, long serverTime, List<PetPendingApprovalVO> pending) {
        this.count = count;
        this.serverTime = serverTime;
        this.pending = pending == null ? new ArrayList<>() : pending;
    }
}
