package com.example.agentdeepseek.ops.service.impl;

import com.example.agentdeepseek.ops.mapper.SysConfigMapper;
import com.example.agentdeepseek.ops.model.entity.SysConfig;
import com.example.agentdeepseek.ops.service.ConfigService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class ConfigServiceImpl implements ConfigService {

    private final SysConfigMapper sysConfigMapper;

    public ConfigServiceImpl(SysConfigMapper sysConfigMapper) {
        this.sysConfigMapper = sysConfigMapper;
    }

    @Override
    public String getValue(String key) {
        SysConfig config = sysConfigMapper.selectByKey(key);
        return config != null ? config.getConfigValue() : null;
    }

    @Override
    public void setValue(String key, String value) {
        sysConfigMapper.upsert(key, value);
        log.info("更新配置: key={}", key);
    }
}
