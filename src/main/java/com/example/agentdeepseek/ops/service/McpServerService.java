package com.example.agentdeepseek.ops.service;

import com.example.agentdeepseek.ops.model.entity.McpServerConfig;
import com.example.agentdeepseek.ops.model.vo.McpServerVO;

import java.util.List;

/**
 * MCP 外部服务器配置服务。
 *
 * <p>提供 mcp_server 配置的增删改查，并在创建 / 更新 / 删除时联动客户端管理器
 * 完成连接建立、重连与断开（enabled=1 且 autoRegister=1 时自动注册工具）。</p>
 *
 * <p>批次 11c：从原本的无接口类拆为接口 + 实现，实现在 {@code impl} 子包。</p>
 */
public interface McpServerService {

    /**
     * 查询全部服务器配置（合并连接状态）。
     */
    List<McpServerVO> listAll();

    /**
     * 查询单个服务器配置（合并连接状态）；不存在返回 null。
     */
    McpServerVO getById(Long id);

    /**
     * 按 ID 查配置实体（含 headers 等敏感字段）；不存在返回 null。
     *
     * <p><b>为什么另开一个方法而不是复用 getById</b>：VO 出于安全只回显 hasHeaders 布尔值，
     * 而「只传部分字段做更新」的调用方需要读回原值做回填 —— update 内部会先走必填校验
     * （name / type 非空），不先补全就过不去；动态 SQL 虽对 null 字段保持原值，
     * 但那是在校验之后才生效的。</p>
     *
     * <p>返回值含密钥，请勿直接返回给前端或写进日志。</p>
     */
    McpServerConfig findConfigById(Long id);

    /**
     * 新增配置；enabled=1 且 autoRegister=1 时立即尝试连接。
     *
     * @throws IllegalArgumentException 校验失败（名称空、类型非法、名称重复等）
     */
    McpServerVO create(McpServerConfig config);

    /**
     * 更新配置。
     *
     * <p>headers 等敏感字段为 null 时保持原值（不允许被空值覆盖）。</p>
     *
     * @throws IllegalArgumentException 配置不存在或校验失败
     */
    McpServerVO update(Long id, McpServerConfig config);

    /**
     * 删除配置，同时断开连接并注销已注册的工具。
     *
     * @throws IllegalArgumentException 配置不存在
     */
    void delete(Long id);

    /**
     * 建立连接并注册工具。
     */
    McpServerVO connect(Long id);

    /**
     * 断开连接并注销工具。
     */
    McpServerVO disconnect(Long id);

    /**
     * 重新拉取工具列表（断开后重连）。
     */
    McpServerVO refresh(Long id);
}
