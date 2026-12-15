package com.example.agentdeepseek.llm.service;

import com.example.agentdeepseek.llm.model.vo.ProviderBalanceVO;

/**
 * Provider 账户余额查询。
 *
 * <p>各平台口径差异很大：DeepSeek 走 {@code /user/balance} 返回余额明细；
 * 火山引擎走费用中心签名接口；MiniMax 查 Token Plan 套餐额度；
 * 小米 MiMo 只接受会话 Cookie；通义千问走阿里云账号余额接口。</p>
 *
 * <p>批次 7b 起为接口，实现见 {@code impl/ProviderBalanceServiceImpl}。</p>
 */
public interface ProviderBalanceService {

    /**
     * 查询指定 Provider 的账户余额。
     *
     * @param providerCode Provider 编码（如 deepseek / volcengine / minimax）
     * @return 余额视图；平台不支持或查询失败时返回带错误说明的对象，不抛异常
     */
    ProviderBalanceVO queryBalance(String providerCode);
}