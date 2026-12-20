package com.example.agentdeepseek.chat.service;

import com.example.agentdeepseek.chat.model.dto.PetChatRequest;
import com.example.agentdeepseek.chat.model.vo.PetChatResponseVO;

/**
 * 桌宠对话服务（一次性短文本补全 + 记账）。
 *
 * <p>{@link #chat(PetChatRequest)} <b>不抛异常</b>：任何失败都转成 {@code degraded=true}，
 * 由主进程/渲染进程静默回落预设句库。</p>
 */
public interface PetChatService {

    /**
     * 桌宠对话 / 主动短句。
     *
     * @param req 请求（text 必填；scene = chat | proactive；history 可选）
     * @return 响应（成功 degraded=false；失败 degraded=true + reason）
     */
    PetChatResponseVO chat(PetChatRequest req);
}
