package com.example.agentdeepseek.ops.acp.service;

import com.example.agentdeepseek.ops.acp.model.dto.AcpAgentDtos;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;

import java.util.List;

/**
 * 外部 ACP Agent 配置服务（方向 B，B-1~B-6 / B-9 的数据面）。
 *
 * <p>校验失败一律抛 {@link IllegalArgumentException}（由 controller 转 400/409），不静默忽略。</p>
 */
public interface AcpAgentConfigService {

    /** B-1：列表（含实时态；env 永不回显） */
    List<AcpAgentDtos.AgentVO> listAll();

    /** B-2：详情（回填 argsLines + envKeys） */
    AcpAgentDtos.AgentVO getDetail(Long id);

    /** B-3：新建（name 重名 → 409 语义的 IllegalArgumentException；必须 riskAcknowledged=true） */
    AcpAgentDtos.AgentVO create(AcpAgentDtos.SaveRequest request);

    /** B-4：更新（env 的 value 为空 / null = 保持原值） */
    AcpAgentDtos.AgentVO update(Long id, AcpAgentDtos.SaveRequest request);

    /** B-5：删除（返回被删的配置，供 controller 先断开再删） */
    AcpAgentConfig delete(Long id);

    /** B-6：启用 / 停用 */
    AcpAgentDtos.AgentVO setEnabled(Long id, boolean enabled);

    /** 实体读（连接管理器 / 委托门面用） */
    AcpAgentConfig getEntity(Long id);

    /**
     * 解析「可委托」的外部配置（按数字 id 或名称）。
     *
     * @return 命中的启用中配置；找不到返回 null（调用方给「未找到可委托的外部 ACP Agent」）
     */
    AcpAgentConfig findDelegatable(String target);

    /** B-9：可委托列表（含 state / busy / reason / selectable） */
    List<AcpAgentDtos.DelegatableVO> listDelegatable();
}
