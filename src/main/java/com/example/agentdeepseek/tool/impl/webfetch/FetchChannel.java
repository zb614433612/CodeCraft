package com.example.agentdeepseek.tool.impl.webfetch;

/**
 * 抓取通道统一契约。
 *
 * <p>四条通道（官方 API / Jina Reader / 本地 HTTP / 未来的渲染通道）都实现本接口，
 * 编排器只依赖接口，不关心具体实现——新增通道不需要改动编排逻辑，
 * 调整通道内部策略也不影响其它通道。</p>
 *
 * <p>契约约定：</p>
 * <ul>
 *   <li>{@link #isApplicable} 只做「前置条件判断」，不做任何网络请求——它必须足够廉价，
 *       因为编排器会对每个通道调用一次；</li>
 *   <li>{@link #fetch} 只在 isApplicable 为 true 时被调用；</li>
 *   <li>通道内部应尽最大努力返回内容，但「判定内容质量」不是通道的职责——
 *       拿到内容即算成功，质量由 {@link QualityGate} 统一把关。</li>
 * </ul>
 */
public interface FetchChannel {

    /** 通道展示名（会出现在工具输出里，模型据此判断内容来源可靠性） */
    String name();

    /**
     * 前置条件是否满足。
     *
     * @param privateTarget 目标是否为内网地址（内网地址必须跳过所有第三方通道）
     */
    boolean isApplicable(boolean privateTarget);

    /**
     * 执行抓取。
     *
     * @param url           目标地址
     * @param privateTarget 是否为内网地址
     * @return 执行结果；失败时应返回 {@link FetchOutcome#failed} 并带上给模型的建议
     */
    FetchOutcome fetch(String url, boolean privateTarget);
}
