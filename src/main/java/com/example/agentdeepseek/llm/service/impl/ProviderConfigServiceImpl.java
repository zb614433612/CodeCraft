package com.example.agentdeepseek.llm.service.impl;

import com.example.agentdeepseek.llm.mapper.ProviderConfigMapper;
import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import com.example.agentdeepseek.llm.service.ProviderConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Provider 配置服务实现（批次 1 新增，按新规范：接口与实现分包、构造器注入）。
 */
@Service
@RequiredArgsConstructor
public class ProviderConfigServiceImpl implements ProviderConfigService {

    private final ProviderConfigMapper providerConfigMapper;

    @Override
    public List<ProviderConfig> listEnabled() {
        return providerConfigMapper.selectAllEnabled();
    }

    @Override
    public ProviderConfig getByCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return providerConfigMapper.selectByCode(code);
    }

    @Override
    public ProviderConfig getById(Long id) {
        if (id == null) {
            return null;
        }
        return providerConfigMapper.selectById(id);
    }

    @Override
    public void create(ProviderConfig config) {
        providerConfigMapper.insert(config);
    }

    @Override
    public void update(ProviderConfig config) {
        providerConfigMapper.update(config);
    }

    @Override
    public void delete(Long id) {
        providerConfigMapper.delete(id);
    }
}