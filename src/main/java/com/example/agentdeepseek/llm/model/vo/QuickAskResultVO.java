package com.example.agentdeepseek.llm.model.vo;

import lombok.Data;

/**
 * 一次性短文本补全的结果（失败也用它表达，{@code success=false}）。
 */
@Data
public class QuickAskResultVO {

    private boolean success;
    /** 模型正文（已 trim）；失败时为 null */
    private String content;
    /** 错误枚举：NO_PROVIDER | TIMEOUT | EMPTY_REPLY | UPSTREAM_ERROR | BAD_REQUEST；成功时 null */
    private String error;

    private String provider;
    private String model;
    /** 用量快照；provider 未返回 usage 时为 null（此时不落库，避免造 0 值脏数据） */
    private QuickAskUsageVO usage;
    private long elapsedMs;

    public static QuickAskResultVO fail(String error, String provider, String model, long elapsedMs) {
        QuickAskResultVO vo = new QuickAskResultVO();
        vo.setSuccess(false);
        vo.setError(error);
        vo.setProvider(provider);
        vo.setModel(model);
        vo.setElapsedMs(elapsedMs);
        return vo;
    }
}
