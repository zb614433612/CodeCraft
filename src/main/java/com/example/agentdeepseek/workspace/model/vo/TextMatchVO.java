package com.example.agentdeepseek.workspace.model.vo;

/**
 * 全文搜索命中的一行。
 *
 * <p>只返回「一行」的粒度而不是整文件内容：全局搜索列表要展示的是命中上下文，
 * 整文件内容动辄几十 KB，几百条结果一次性回传会把响应体撑爆。</p>
 *
 * @param path   相对项目根的路径（统一 / 分隔，跨平台一致）
 * @param line   行号（1 起）
 * @param column 列号（1 起，指向命中词在本行中的起始位置）
 * @param text   命中行原文（已 trim，超长截断为 200 字符，避免单行压缩代码刷屏）
 */
public record TextMatchVO(String path, int line, int column, String text) {
}
