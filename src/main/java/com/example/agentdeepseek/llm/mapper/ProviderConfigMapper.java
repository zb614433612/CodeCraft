package com.example.agentdeepseek.llm.mapper;

import com.example.agentdeepseek.llm.model.entity.ProviderConfig;
import org.apache.ibatis.annotations.Mapper;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * LLM Provider 配置数据访问接口。
 *
 * <p><b>批次 7a 起 SQL 全部外置</b>：{@code src/main/resources/mapper/llm/ProviderConfigMapper.xml}。</p>
 *
 * <p>{@code api_key} 由上层负责加密与解密，SQL 层只做原样存取——
 * 把加解密塞进数据访问层会让「换密钥算法」变成「改 SQL」。</p>
 */
@Mapper
@Repository
public interface ProviderConfigMapper {

    ProviderConfig selectById(Long id);

    ProviderConfig selectByCode(String code);

    /** 启用中的 Provider，按 sort_order 升序（默认 Provider 的判定由上层做） */
    List<ProviderConfig> selectAllEnabled();

    int insert(ProviderConfig config);

    int update(ProviderConfig config);

    int delete(Long id);
}