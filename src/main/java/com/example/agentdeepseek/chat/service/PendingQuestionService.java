package com.example.agentdeepseek.chat.service;

import java.util.Map;

/**
 * 「回答待处理问题」的唯一实现点（T5 / M-3）。
 *
 * <p>为什么要有这个接口：{@code POST /api/deepseek/answer} 与 ACP 桥的
 * {@code POST /api/acp/bridge/permission/{uuid}/answer} 是<b>同一个语义</b>
 * （唤醒正在等待的 {@code PendingQuestion} future），但 ACP 侧属于 ops 域，
 * 跨域只能引他域 {@code service/} 接口 —— 逻辑下沉到本接口后，两边调用同一实现，
 * 且不必改 {@code DeepSeekServiceImpl}（只减不增债务文件）。</p>
 */
public interface PendingQuestionService {

    /**
     * 回答一个待处理问题（等价于原 {@code DeepSeekController#answerQuestion} 的行为）。
     *
     * <p>返回体沿用既有原生 Map 契约（{@code {success, error}}），<b>不改</b>。</p>
     *
     * @param uuid   待处理问题 ID
     * @param action 取值 {@code approve} / {@code approve_all} / {@code reject} / {@code custom}；
     *               为空按 {@code approve}（兼容旧前端）
     * @param answer 用户输入（可为空串，不可为 null）
     * @return {@code {success:true}} 或 {@code {success:false, error:"..."}}
     */
    Map<String, Object> answer(String uuid, String action, String answer);
}
