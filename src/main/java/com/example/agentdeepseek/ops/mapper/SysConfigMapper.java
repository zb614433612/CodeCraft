package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.model.entity.SysConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

/**
 * 系统配置数据访问接口。
 *
 * <p>SQL 全部在 {@code resources/mapper/ops/SysConfigMapper.xml}（批次 11b 从注解外置）。</p>
 */
@Mapper
@Repository
public interface SysConfigMapper {

    SysConfig selectByKey(@Param("configKey") String configKey);

    int updateValue(@Param("configKey") String configKey, @Param("configValue") String configValue);

    /**
     * 写配置：不存在则插入、存在则更新。
     */
    int upsert(@Param("configKey") String configKey, @Param("configValue") String configValue);
}
