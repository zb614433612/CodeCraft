package com.example.agentdeepseek.chat.service.impl;

import com.example.agentdeepseek.llm.support.LLMClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import reactor.core.publisher.Flux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * DeepSeekServiceImpl 的纯逻辑行为护栏（批次 12c）。
 *
 * <p><b>为什么要它</b>：12d 要把这个 6553 行的中枢拆成若干组件，拆的时候最怕的不是编译错
 * （编译器会拦），而是「搬走之后某个 if 的条件写反了、默认值变了、边界差一位」——
 * 这些只有跑行为才能发现。本类先用测试把 <b>不依赖任何实例字段的纯逻辑</b> 钉住，
 * 拆分完成后它们必须原样通过。</p>
 *
 * <p><b>为什么全是反射调用</b>：这些方法都是 private，且都在 6553 行的同一个类里。
 * 为测试把它们逐一放宽可见性会动到生产代码（拆分时还要再改回来），项目里已有反射测试先例
 * （{@code ProxyResolverTest} 用 {@code getDeclaredMethod} + {@code setAccessible}），沿用。</p>
 */
class DeepSeekServiceImplBehaviorTest {

    /**
     * 42 个依赖全传 null：下面测的方法都不碰实例字段，构造器也只做字段赋值（无副作用）。
     * 这样既不需要为 42 个依赖造 mock，也能保证「测试只测纯逻辑」这条约束不被偷偷破坏
     * ——一旦哪个被测方法开始依赖字段，这里会立刻 NPE 报出来。
     */
    private static final DeepSeekServiceImpl SERVICE = new DeepSeekServiceImpl(
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null, null, null, null, null, null, null,
            null, null, null, null,
            null, null, null, null, null, null, null, null);

    /** 反射调用私有方法；签名对不上直接报「改名了？护栏需同步」，而不是含糊的 NPE */
    private static Object call(String name, Class<?>[] types, Object... args) {
        try {
            Method m = DeepSeekServiceImpl.class.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m.invoke(SERVICE, args);
        } catch (NoSuchMethodException e) {
            throw new AssertionError("私有方法签名不存在（是改名/改签名了？护栏需同步）: "
                    + name + Arrays.toString(types), e);
        } catch (Exception e) {
            throw new AssertionError("调用私有方法失败: " + name, e);
        }
    }

    // ==================== resolveMaxIterations ====================

    @DisplayName("resolveMaxIterations：默认 50，显式值生效并封顶 200，非正数/非数字回落默认")
    @Test
    void resolveMaxIterations() {
        Class<?>[] t = {Map.class};
        assertEquals(50, call("resolveMaxIterations", t, (Object) null));
        assertEquals(50, call("resolveMaxIterations", t, Map.of()));
        assertEquals(30, call("resolveMaxIterations", t, Map.of("_maxIterations", 30)));
        assertEquals(200, call("resolveMaxIterations", t, Map.of("_maxIterations", 999)));
        assertEquals(50, call("resolveMaxIterations", t, Map.of("_maxIterations", 0)));
        assertEquals(50, call("resolveMaxIterations", t, Map.of("_maxIterations", -1)));
        assertEquals(50, call("resolveMaxIterations", t, Map.of("_maxIterations", "30")));
    }

    // ==================== createCompactionStatusEvent ====================

    @DisplayName("createCompactionStatusEvent：event/status/耗时齐全，conversationId 与 message 空值按约定处理")
    @Test
    void createCompactionStatusEvent() {
        Class<?>[] t6 = {Long.class, String.class, int.class, String.class, int.class, int.class};

        String withBatches = (String) call("createCompactionStatusEvent", t6, 5L, "running", 12, "压缩中", 2, 5);
        assertTrue(withBatches.contains("\"event\":\"compaction_status\""), withBatches);
        assertTrue(withBatches.contains("\"conversationId\":5"), withBatches);
        assertTrue(withBatches.contains("\"status\":\"running\""), withBatches);
        assertTrue(withBatches.contains("\"elapsedSec\":12"), withBatches);
        assertTrue(withBatches.contains("\"message\":\"压缩中\""), withBatches);
        assertTrue(withBatches.contains("\"batch\":2"), withBatches);
        assertTrue(withBatches.contains("\"totalBatches\":5"), withBatches);

        // 4 参重载：batch/totalBatches 缺省 0 → 不带 batch 字段；conversationId 为 null 时省略；message null 变空串
        Class<?>[] t4 = {Long.class, String.class, int.class, String.class};
        String plain = (String) call("createCompactionStatusEvent", t4, null, "done", 3, null);
        assertFalse(plain.contains("conversationId"), plain);
        assertFalse(plain.contains("batch"), plain);
        assertTrue(plain.contains("\"message\":\"\""), plain);
    }

    // ==================== 注入提示文案 ====================

    @DisplayName("desktop 注入提示：无坐标上下文时只给基础前缀（browser 文案已随 12d-1 搬去 ChatPromptFragments）")
    @Test
    void desktopInjectNotice() {
        // captureContextRegistry 未注入（null）→ 只返回基础前缀，不带坐标协议段
        String desktop = (String) call("buildDesktopInjectNotice", new Class<?>[] {Long.class}, 5L);
        assertTrue(desktop.startsWith("[系统] 桌面截图已由工具自动注入（screen_capture）"), desktop);
        assertFalse(desktop.contains("坐标协议"), "无坐标上下文时不应带坐标协议段: " + desktop);
    }

    // ==================== 评委调用失败原因（转人工确认的提示文案） ====================

    @DisplayName("describeJudgeFailure：超时→中文超时说明；普通异常→原消息；无消息→异常类名；null→未知错误")
    @Test
    void describeJudgeFailure() {
        Class<?>[] t = {Throwable.class};

        String timeout = (String) call("describeJudgeFailure", t, new java.util.concurrent.TimeoutException());
        assertTrue(timeout.contains("超时"), "超时应翻成中文超时说明，实际: " + timeout);

        String plain = (String) call("describeJudgeFailure", t, new RuntimeException("HTTP 401: invalid api key"));
        assertEquals("HTTP 401: invalid api key", plain);

        String noMsg = (String) call("describeJudgeFailure", t, new RuntimeException());
        assertEquals("RuntimeException", noMsg);

        assertEquals("未知错误", call("describeJudgeFailure", t, (Object) null));
    }

    // ==================== guardStreamIdleTimeout（流式空闲超时兜底，2026-12-17） ====================

    @DisplayName("guardStreamIdleTimeout：空闲超时且工具调用未收齐 → 以 TimeoutException 终止（不能静默挂死）")
    @Test
    void guardStreamIdleTimeout_errorsWhenIdle() {
        AtomicBoolean idleLogged = new AtomicBoolean(false);
        Flux<String> guarded = DeepSeekServiceImpl.guardStreamIdleTimeout(
                Flux.never(), Duration.ofMillis(30), () -> false, () -> { }, e -> idleLogged.set(true));

        Throwable err = null;
        try {
            guarded.collectList().block(Duration.ofSeconds(3));
        } catch (Throwable t) {
            err = t;
        }
        assertNotNull(err, "流长时间无数据必须报错，不能永远不结束");
        assertTrue(err instanceof java.util.concurrent.TimeoutException
                        || err.getCause() instanceof java.util.concurrent.TimeoutException,
                "应以 TimeoutException 终止，实际: " + err);
        assertTrue(idleLogged.get(), "空闲超时应触发日志回调");
    }

    @DisplayName("guardStreamIdleTimeout：空闲超时但工具调用已收齐 → 按正常结束（不把已收齐的工具调用判失败）")
    @Test
    void guardStreamIdleTimeout_completesWhenToolsAlreadyComplete() {
        AtomicBoolean tailLogged = new AtomicBoolean(false);
        Flux<String> guarded = DeepSeekServiceImpl.guardStreamIdleTimeout(
                Flux.never(), Duration.ofMillis(30), () -> true, () -> tailLogged.set(true), e -> { });

        List<String> list = guarded.collectList().block(Duration.ofSeconds(3));
        assertNotNull(list);
        assertTrue(list.isEmpty(), "工具调用已收齐时尾部超时应按空流正常结束");
        assertTrue(tailLogged.get(), "尾部超时应走「按正常结束」分支");
    }

    @DisplayName("guardStreamIdleTimeout：正常数据流原样透传，行为不变")
    @Test
    void guardStreamIdleTimeout_passesThroughNormalStream() {
        Flux<String> guarded = DeepSeekServiceImpl.guardStreamIdleTimeout(
                Flux.just("a", "b"), Duration.ofSeconds(5), () -> false, () -> { }, e -> { });

        List<String> list = guarded.collectList().block(Duration.ofSeconds(3));
        assertEquals(List.of("a", "b"), list);
    }
}
