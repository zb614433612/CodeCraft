package com.example.agentdeepseek.llm.model.dto;

import lombok.Data;

/**
 * 模型列表探测请求。
 *
 * <p>与其它 Provider 请求 DTO 的区别：它允许携带<b>尚未保存</b>的配置 ——
 * 用户在编辑抽屉里通常刚填完 Base URL 就想试一下能不能拉到模型，
 * 这时库里还没有这条记录，只能由前端把表单值带上来。</p>
 */
@Data
public class ModelListProbeRequest {

    /**
     * Provider 编码（可选）。
     * <p>两个用途：① 模板为空时用于识别平台；② API Key 传掩码时用它去库里取真实 key。</p>
     */
    private String code;

    /** 请求模板（可选；为空时按 code / baseUrl 兜底识别） */
    private String requestTemplate;

    /** Base URL（必填；可以是表单里尚未保存的值） */
    private String baseUrl;

    /**
     * API Key（可选）。
     *
     * <p>传空或 {@code ****} 表示「用库里已保存的真实 key」——
     * 详情接口只返回掩码，前端拿不到明文，硬发掩码只会得到 401。</p>
     */
    private String apiKey;
}