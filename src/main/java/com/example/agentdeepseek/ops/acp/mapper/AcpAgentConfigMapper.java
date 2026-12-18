package com.example.agentdeepseek.ops.acp.mapper;

import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 外部 ACP Agent 配置数据访问（SQL 全部在 {@code resources/mapper/ops/AcpAgentConfigMapper.xml}）。
 */
@Mapper
public interface AcpAgentConfigMapper {

    int insert(AcpAgentConfig config);

    /** 局部更新：null 字段保持原值（env 含密钥，全量覆盖会静默清空） */
    int update(AcpAgentConfig config);

    int delete(@Param("id") Long id);

    AcpAgentConfig selectById(@Param("id") Long id);

    List<AcpAgentConfig> selectAll();

    AcpAgentConfig selectByName(@Param("name") String name);

    /** 启用中的配置（委托可选项 / 启动自动连接用） */
    List<AcpAgentConfig> selectEnabled();

    /** 启停 + 展示态（只动 enabled 与 last_status） */
    int updateEnabled(@Param("id") Long id, @Param("enabled") boolean enabled,
                      @Param("lastStatus") String lastStatus);

    /** 运行态回写（连接成功后记 last_status = CONNECTED/IDLE/FAILED，拉起时记 PID） */
    int updateRuntime(@Param("id") Long id, @Param("lastStatus") String lastStatus,
                      @Param("lastChildPid") Long lastChildPid);
}
