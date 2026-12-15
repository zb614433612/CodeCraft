package com.example.agentdeepseek.tool.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Map;

/**
 * 工具调用展示详情门面（tool 域对外唯一入口）。
 *
 * <p>批次 19：原 {@code util/OperationDetailGenerator} 依赖 tool 域的权限注册中心与
 * 桌面动作摘要，不属于平台基础工具（util 不依赖业务域），故归位到 tool 域并收口为门面接口。
 * 跨域调用方（chat 的对话引擎、tool 内部的执行器）只依赖本接口，不接触实现类。</p>
 */
public interface ToolDetailService {

    /**
     * 判断工具是否需要审查（数据权限/高风险审批口径统一来自权限注册中心）。
     */
    boolean isRestricted(String toolName);

    /**
     * 从工具调用参数生成操作详情 markdown 文本（授权弹窗/思考流展示用）。
     *
     * @return 无需生成时返回 {@code null}
     */
    String generate(String toolName, JsonNode arguments);

    /**
     * 生成参数级展示元数据（前端工具卡片的折叠摘要原料）。
     *
     * @return {@code null} 表示该工具没有专门展示规则，由前端兜底策略处理
     */
    Map<String, Object> generateMeta(String toolName, JsonNode arguments);
}
