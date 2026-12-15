package com.example.agentdeepseek.llm.service;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.model.vo.ProviderCapabilityVO;

import java.util.List;
import java.util.Map;

/**
 * Provider 能力探测：把「这个平台能干什么」从散落的 if 判断收敛成一张能力表。
 *
 * <p>能力结论用于三处：设置页展示（哪些能力可用/被拦/未配置）、
 * 工具调用前的准入判断、以及排查「界面说能发、实际被拦」时的对照依据。</p>
 *
 * <p>批次 7b 起为接口，实现见 {@code impl/ProviderCapabilityServiceImpl}。</p>
 */
public interface ProviderCapabilityService {

    /**
     * 全部内置模板的能力清单（设置页「新建 Provider」时的选项来源）。
     *
     * @return 按模板顺序排列的能力视图
     */
    List<ProviderCapabilityVO> templates();

    /**
     * 单个 Provider 的能力结论。
     *
     * @param config Provider 配置（可为表单里尚未保存的值）
     * @return 能力视图；config 为空时返回空视图而不是 null
     */
    ProviderCapabilityVO forProvider(ProviderConfig config);

    /**
     * 批量能力结论，键为 Provider 编码。
     *
     * @param configs Provider 配置列表（可为空）
     * @return 编码 → 能力视图；入参为空时返回空 Map
     */
    Map<String, ProviderCapabilityVO> forAllProviders(List<ProviderConfig> configs);
}