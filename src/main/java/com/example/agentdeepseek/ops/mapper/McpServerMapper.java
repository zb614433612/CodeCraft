package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.model.entity.McpServerConfig;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * MCP 外部服务器配置数据访问接口。
 *
 * <p>SQL 全部在 {@code resources/mapper/ops/McpServerMapper.xml}（批次 11b 从注解外置）。</p>
 */
@Mapper
@Repository
public interface McpServerMapper {

    McpServerConfig selectById(@Param("id") Long id);

    List<McpServerConfig> selectAll();

    List<McpServerConfig> selectAllEnabled();

    int insert(McpServerConfig config);

    /**
     * 更新服务器配置：null 字段保持原值。
     *
     * <p>不能改成全量覆盖：headers 含密钥，列表接口只回显「是否有 headers」，
     * 前端编辑时拿不到明文，留空即表示保持原值。全量 UPDATE 会把密钥清空，
     * 导致改个名字后突然鉴权失败（静默数据丢失）。</p>
     */
    int update(McpServerConfig config);

    int delete(@Param("id") Long id);
}
