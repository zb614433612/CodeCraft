package com.example.agentdeepseek.llm.service.impl;

import com.example.agentdeepseek.llm.service.ModelListService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模型列表拉取的入口校验测试（批次 7b 补）。
 *
 * <p>这里只压「还没发请求就该拒绝」的两个分支——它们不发网络请求、不依赖外部服务。
 * 真正的端点探测（404 才换路径、401 立即失败）需要可注入的 WebClient，
 * 当前实现内部自建 client，等后续改造时再补。</p>
 */
class ModelListServiceImplTest {

    private ModelListService service;

    @BeforeEach
    void setUp() {
        service = new ModelListServiceImpl(new ObjectMapper());
    }

    @Test
    @DisplayName("Base URL 为空时先提示填写，不要发出无意义的请求")
    void blankBaseUrlFailsFast() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.fetch("openai", "openai", "  ", "sk-x"));

        assertTrue(ex.getMessage().contains("Base URL"), "实际文案：" + ex.getMessage());
    }

    @Test
    @DisplayName("平台没有模型列表接口时，提示用户手动填写而不是报网络错误")
    void unknownPlatformAsksForManualInput() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.fetch("unknown-template", "unknown-code", "https://example.invalid", "sk-x"));

        String msg = ex.getMessage();
        assertTrue(msg.contains("模型列表接口") || msg.contains("手动填写"),
                "应提示无公开接口或让用户手填，实际：" + msg);
    }
}