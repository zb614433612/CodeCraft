package com.example.agentdeepseek.ops.acp.service.impl;

import com.example.agentdeepseek.ops.acp.client.AcpClientManager;
import com.example.agentdeepseek.ops.acp.client.AcpConnectionState;
import com.example.agentdeepseek.ops.acp.client.AcpExternalTaskRegistry;
import com.example.agentdeepseek.ops.acp.model.entity.AcpAgentConfig;
import com.example.agentdeepseek.ops.acp.service.AcpAgentConfigService;
import com.example.agentdeepseek.ops.acp.service.AcpAgentInvokeService;
import com.example.agentdeepseek.ops.acp.service.AcpExternalTask;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 外部 ACP Agent 委托门面的实现：校验 → 提交给连接管理器（真正的四步都在 {@link AcpClientManager}）。
 *
 * <p>可读错误口径（FB6）：未连接 / 已停用 → 「该外部智能体尚未连接」；正在跑 → 「该外部智能体正在执行任务」。</p>
 */
@Slf4j
@Service
public class AcpAgentInvokeServiceImpl implements AcpAgentInvokeService {

    private final AcpClientManager clientManager;
    private final AcpAgentConfigService configService;

    public AcpAgentInvokeServiceImpl(AcpClientManager clientManager, AcpAgentConfigService configService) {
        this.clientManager = clientManager;
        this.configService = configService;
    }

    @Override
    public String invoke(String callId, Long acpConfigId, Long callerConversationId,
                         String prompt, String agentName) {
        if (acpConfigId == null || callId == null) {
            return "缺少外部 ACP 目标或 callId";
        }
        AcpAgentConfig cfg = configService.getEntity(acpConfigId);
        if (cfg == null) {
            return "外部 ACP Agent 配置不存在";
        }
        if (!Boolean.TRUE.equals(cfg.getEnabled())) {
            return "该外部智能体已停用";
        }
        AcpConnectionState state = clientManager.stateOf(acpConfigId);
        if (state != AcpConnectionState.CONNECTED) {
            return "该外部智能体尚未连接（当前状态：" + (state == null ? "未连接" : state.name()) + "）";
        }
        if (clientManager.busyOf(acpConfigId)) {
            return "该外部智能体正在执行任务，请等它结束或先取消";
        }
        boolean ok = clientManager.submitTask(acpConfigId, callId, callerConversationId, prompt,
                agentName == null ? cfg.getName() : agentName);
        if (!ok) {
            return "该外部智能体尚未连接或正在执行任务";
        }
        return null;
    }

    @Override
    public boolean cancel(Long acpConfigId) {
        return acpConfigId != null && clientManager.cancelTask(acpConfigId);
    }

    @Override
    public AcpExternalTask taskOf(String callId) {
        if (callId == null || callId.isBlank()) {
            return null;
        }
        AcpExternalTaskRegistry.View v = clientManager.externalTaskOf(callId);
        if (v == null) {
            return null;
        }
        return new AcpExternalTask(v.callId(), v.acpConfigId(), v.agentName(), v.status(),
                v.text(), v.error(), v.elapsedSec());
    }

    @Override
    public boolean cancelByCallId(String callId) {
        return callId != null && !callId.isBlank() && clientManager.cancelTaskByCallId(callId);
    }
}
