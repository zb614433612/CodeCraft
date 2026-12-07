package com.example.agentdeepseek.tool;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 工具失败归一化测试（结构化工具结果的后端地基）。
 *
 * <h3>这个测试在守什么</h3>
 * <p>结构化改造的核心不是「错误码写得多全」（那永远穷举不完），而是守住三条不变式：</p>
 * <ol>
 *   <li><b>任何异常都接得住</b>——普通异常也要变成结构化失败（INTERNAL），不依赖工具作者写前缀；</li>
 *   <li><b>文案与状态判据不脱节</b>——归一化产出的文案必须能被 {@code deriveStatus} 判为失败，
 *       否则又会回到「真的失败了却显示成功」的老坑；</li>
 *   <li><b>旧调用方零改动</b>——9 参构造保持原行为（errorCode / statusSource 为 null）。</li>
 * </ol>
 */
class ToolFailureNormalizeTest {

    @Test
    @DisplayName("普通异常：归一化为 INTERNAL，且文案必须被状态判据判为失败")
    void normalizePlainException() {
        RuntimeException e = new RuntimeException("磁盘已满");
        ToolExecutor.ToolFailureInfo info = ToolExecutor.describeFailure(e);

        assertEquals(ToolException.INTERNAL, info.errorCode(), "未自报类别的异常一律归 INTERNAL");
        assertTrue(info.content().startsWith("工具执行异常: "), "文案必须带固定前缀：" + info.content());
        assertTrue(info.content().contains("磁盘已满"), "原始信息不能丢");
        /*
          最关键的一条断言：归一化文案必须与 deriveStatus 的识别表对齐。
          这两处一旦脱节，失败就会被判成功——历史上已经发生过同类事故。
         */
        assertEquals("error", ToolExecutor.deriveStatus(info.content()));
    }

    @Test
    @DisplayName("ToolException：工具自报的错误码优先于 INTERNAL")
    void normalizeToolException() {
        ToolException e = new ToolException(ToolException.TIMEOUT, "命令执行超过 20 秒");
        ToolExecutor.ToolFailureInfo info = ToolExecutor.describeFailure(e);

        assertEquals(ToolException.TIMEOUT, info.errorCode());
        assertTrue(info.content().contains("命令执行超过 20 秒"));
        assertEquals("error", ToolExecutor.deriveStatus(info.content()));
    }

    @Test
    @DisplayName("异常消息为空：用异常类名兜底，绝不产生 null 文案")
    void normalizeNullMessage() {
        ToolExecutor.ToolFailureInfo info = ToolExecutor.describeFailure(new IllegalStateException());

        assertNotNull(info.content());
        assertTrue(info.content().contains("IllegalStateException"),
                "消息为空时必须用类名兜底，否则模型只能看到『工具执行异常: null』");
        assertEquals("error", ToolExecutor.deriveStatus(info.content()));
    }

    @Test
    @DisplayName("超长异常消息：截断到 120 字符以内（异常本身不能撑爆上下文）")
    void normalizeLongMessage() {
        String longMsg = "x".repeat(500);
        ToolExecutor.ToolFailureInfo info = ToolExecutor.describeFailure(new RuntimeException(longMsg));

        // 前缀「工具执行异常: 」+ 120 字符 + "..."
        assertTrue(info.content().length() < 150, "异常文案必须截断：" + info.content().length());
        assertTrue(info.content().endsWith("..."));
    }

    @Test
    @DisplayName("null 异常：防御性处理，不抛 NPE")
    void normalizeNullThrowable() {
        ToolExecutor.ToolFailureInfo info = ToolExecutor.describeFailure(null);

        assertNotNull(info);
        assertEquals(ToolException.INTERNAL, info.errorCode());
        assertEquals("error", ToolExecutor.deriveStatus(info.content()));
    }

    @Test
    @DisplayName("旧 9 参构造：保持向后兼容（errorCode / statusSource 为 null）")
    void legacyConstructorCompatible() {
        ToolExecutor.ToolCallResult r = new ToolExecutor.ToolCallResult(
                "call_1", "command", "执行命令：ls\n退出码：0", false, null, null, null, null, null);

        assertEquals("success", r.getStatus(), "退出码 0 必须判成功");
        assertNull(r.getErrorCode(), "旧调用方不应被强行塞错误码");
        assertNull(r.getStatusSource());
        assertFalse(r.isError());
    }

    @Test
    @DisplayName("全参构造：结构化字段原样保存，失败结果 isError 为真")
    void structuredConstructor() {
        ToolExecutor.ToolCallResult r = new ToolExecutor.ToolCallResult(
                "call_2", "command", "工具执行异常: 超时", false, null, null, null,
                "error", null, ToolException.TIMEOUT, ToolExecutor.STATUS_SOURCE_EXCEPTION);

        assertEquals("error", r.getStatus());
        assertEquals(ToolException.TIMEOUT, r.getErrorCode());
        assertEquals(ToolExecutor.STATUS_SOURCE_EXCEPTION, r.getStatusSource());
        assertTrue(r.isError());
    }

    @Test
    @DisplayName("取消不是失败：cancelled 结果不得被判为 error")
    void cancelledIsNotError() {
        ToolExecutor.ToolCallResult r = new ToolExecutor.ToolCallResult(
                "call_3", "file_writer", "未获批准：用户拒绝了本次文件修改",
                false, null, null, null, null, null);

        assertEquals("cancelled", r.getStatus());
        assertFalse(r.isError(), "权限拒绝是取消，不能当失败（否则成长体系会误记经验）");
        assertNull(r.getErrorCode(), "取消不是失败，不能带错误码");
    }

    @Test
    @DisplayName("文本判据兜底失败：错误码固定为 BUSINESS_ERROR，不新增枚举")
    void textFallbackUsesSingleCode() {
        // 模拟执行器正常路径：工具返回业务错误文本 → 只能靠判据得出错误码
        String businessError = "【参数缺失】file_writer 缺少必填参数：file_path";
        String status = ToolExecutor.deriveStatus(businessError);

        assertEquals("error", status);
        // 执行器给这类失败统一记 BUSINESS_ERROR（而不是按工具名建错误码表）
        assertEquals("BUSINESS_ERROR", ToolExecutor.ERROR_CODE_BUSINESS);
    }
}
