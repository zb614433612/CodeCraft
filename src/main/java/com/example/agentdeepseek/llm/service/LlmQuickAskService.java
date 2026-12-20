package com.example.agentdeepseek.llm.service;

import com.example.agentdeepseek.llm.model.dto.QuickAskCommand;
import com.example.agentdeepseek.llm.model.vo.QuickAskResultVO;

/**
 * 一次性短文本补全门面（桌宠对话用）。
 *
 * <p><b>唯一语义</b>：一次性、非流式、无工具、无会话的短文本补全。别往里塞流式/工具循环/会话上下文的东西。</p>
 *
 * <p>为什么要有这个门面：{@code chat} 域不允许直接 import {@code llm.support.*}
 * （{@code ModuleBoundaryTest} 的 R2 规则，allowlist 只减不增），所以跨域只能走这个接口。
 * 用量快照以同域 DTO（{@code QuickAskUsageVO}）返回 —— llm 域不得 import {@code cost.*}。</p>
 */
public interface LlmQuickAskService {

    /**
     * 执行一次短文本补全。<b>不抛异常</b>：任何失败都以 {@code success=false + error} 表达。
     *
     * @param cmd 请求（system prompt / 历史 / 用户文本 / maxTokens / 超时 / 温度）
     * @return 结果（含 usage 快照与耗时；失败时为错误枚举）
     */
    QuickAskResultVO ask(QuickAskCommand cmd);
}
