package com.example.agentdeepseek.llm.service;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;

import java.util.List;

/**
 * LLM Provider 配置服务（批次 1 新增）。
 *
 * <p>为什么单独抽出来：控制层原先直接注入数据访问接口做 Provider 的增删改查，
 * 违反「controller → service → mapper」的分层约定，也让「code 唯一性校验」
 * 「默认值兜底」这类规则散落在控制器里。这里只做最简单的转发 + 少量收敛，
 * 不搬控制器里的脱敏与默认值逻辑（那属于对外协议，留在控制器更合适）。</p>
 */
public interface ProviderConfigService {

    /** 所有已启用的 Provider（列表 / 能力预热共用） */
    List<ProviderConfig> listEnabled();

    /** 按 code 查（不存在返回 null） */
    ProviderConfig getByCode(String code);

    /** 按 id 查（不存在返回 null） */
    ProviderConfig getById(Long id);

    /** 新建 */
    void create(ProviderConfig config);

    /** 更新（全字段覆盖，调用方负责只改允许修改的字段） */
    void update(ProviderConfig config);

    /** 按 id 删除 */
    void delete(Long id);
}