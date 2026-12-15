package com.example.agentdeepseek.llm.service;

import java.util.List;

/**
 * 在线拉取模型列表。
 *
 * <h3>为什么需要它</h3>
 * <p>模型列表一直靠用户手写 JSON（{@code ["model-a","model-b"]}），写错一个字符要等到发消息才暴露。
 * 大多数平台其实提供了「列出模型」的接口，这里把它们归一成一个 {@code List<String>}。</p>
 *
 * <h3>三类协议</h3>
 * <ul>
 *   <li><b>OpenAI 风格</b>：{@code GET {baseUrl}/models} → {@code {data:[{id}]}}。覆盖 OpenAI 官方、
 *       DeepSeek、Mistral、千问兼容层、以及绝大多数中转站；</li>
 *   <li><b>Anthropic</b>：{@code GET {baseUrl}/v1/models}，必须带 {@code anthropic-version} 头；</li>
 *   <li><b>Ollama</b>：{@code GET {baseUrl}/api/tags} → {@code {models:[{name}]}}，本地无需认证。</li>
 * </ul>
 *
 * <p>批次 7b 起为接口，实现见 {@code impl/ModelListServiceImpl}。</p>
 */
public interface ModelListService {

    /**
     * 拉取模型列表。
     *
     * @param template 请求模板（可为空，此时按 code / baseUrl 兜底识别）
     * @param code     Provider 编码（可为空）
     * @param baseUrl  Base URL（可以是表单里尚未保存的值）
     * @param apiKey   API Key（同上；为空时只发协议必需头，不发认证头）
     * @return 模型 ID 列表（去重、保留服务端顺序）
     * @throws IllegalArgumentException 平台不支持 / 认证失败 / 端点不存在 / 超时（文案可直接展示给用户）
     */
    List<String> fetch(String template, String code, String baseUrl, String apiKey);
}