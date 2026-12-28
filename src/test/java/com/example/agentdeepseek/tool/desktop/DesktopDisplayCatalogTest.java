package com.example.agentdeepseek.tool.desktop;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 显示器几何数据源（{@link DesktopDisplayCatalog}）的单元测试。
 *
 * <p><b>为什么不 mock {@code UiaScriptRunner}</b>：它是包私有 <b>final</b> 类，不依赖 mock maker 的
 * inline 能力更稳；改为覆盖包可见的 {@link DesktopDisplayCatalog#runDisplayScript()} 喂假 JSON
 * ——一个类、一套脚本执行器，不为了测试再引入第二套执行器。</p>
 *
 * <p>本类必须与 {@code DesktopDisplayCatalog} 〔同在 {@code tool.desktop} 包〕，否则拿不到包可见方法。</p>
 */
class DesktopDisplayCatalogTest {

    private static final String TWO_SCREENS = "{\"count\":2,\"virtual\":{\"x\":0,\"y\":0,\"w\":3840,\"h\":1080},"
            + "\"monitors\":[{\"x\":0,\"y\":0,\"w\":1920,\"h\":1080,\"primary\":true},"
            + "{\"x\":1920,\"y\":0,\"w\":1920,\"h\":1080,\"primary\":false}]}";

    /** 假数据源：返回预设 JSON 并计数；不跑任何脚本 */
    private static class FakeCatalog extends DesktopDisplayCatalog {
        private final String json;
        final AtomicInteger scriptCalls = new AtomicInteger();
        private Rectangle awtScreen = new Rectangle(0, 0, 1280, 720);

        FakeCatalog(String json) {
            super(new ObjectMapper(), null);
            this.json = json;
        }

        @Override
        String runDisplayScript() {
            scriptCalls.incrementAndGet();
            return json;
        }

        @Override
        Rectangle awtPrimaryScreen() {
            return awtScreen;
        }

        void setAwtScreen(Rectangle screen) {
            this.awtScreen = screen;
        }
    }

    @Test
    @DisplayName("TC-33 脚本 JSON 解析：2 屏 → monitors 两条 + virtual 并集")
    void parsesTwoMonitors() {
        FakeCatalog catalog = new FakeCatalog(TWO_SCREENS);
        assertEquals(2, catalog.monitors().size());
        assertEquals(new Rectangle(0, 0, 1920, 1080), catalog.monitors().get(0));
        assertEquals(new Rectangle(1920, 0, 1920, 1080), catalog.monitors().get(1));
        assertEquals(new Rectangle(0, 0, 3840, 1080), catalog.virtualScreen(), "virtual = 所有显示器并集");
    }

    @Test
    @DisplayName("TC-33 monitors 为空 → 退用 virtual；两者都无 → 第一层兜底（AWT 主屏）")
    void emptyMonitorsFallsBackToVirtualThenAwt() {
        FakeCatalog onlyVirtual = new FakeCatalog(
                "{\"count\":0,\"virtual\":{\"x\":0,\"y\":0,\"w\":1600,\"h\":900},\"monitors\":[]}");
        assertEquals(1, onlyVirtual.monitors().size(), "只有 virtual 时按单一虚拟屏用");
        assertEquals(new Rectangle(0, 0, 1600, 900), onlyVirtual.virtualScreen());

        FakeCatalog empty = new FakeCatalog(
                "{\"count\":0,\"virtual\":{\"x\":0,\"y\":0,\"w\":0,\"h\":0},\"monitors\":[]}");
        assertEquals(new Rectangle(0, 0, 1280, 720), empty.virtualScreen(),
                "脚本无几何 → 走 awtPrimaryScreen() 兜底（本用例里被覆盖为 1280×720）");
        assertTrue(empty.virtualScreen().width > 0 && empty.virtualScreen().height > 0);
    }

    @Test
    @DisplayName("TC-33 非法 JSON / 垃圾字段：不抛异常，virtualScreen 永不为 null 且宽高 > 0")
    void invalidJsonNeverThrows() {
        for (String bad : List.of("", "not json", "{}", "{\"monitors\":[{\"x\":0,\"y\":0,\"w\":0,\"h\":0}]}")) {
            FakeCatalog catalog = new FakeCatalog(bad);
            Rectangle virtual = assertDoesNotThrow(catalog::virtualScreen);
            assertNotNull(virtual, "virtualScreen() 永不为 null");
            assertTrue(virtual.width > 0 && virtual.height > 0, "宽高必须 > 0，实际=" + virtual);
        }
    }

    @Test
    @DisplayName("TC-34 缓存：60s 内不重复跑脚本；invalidate() 后重跑")
    void cacheAvoidsRepeatedScriptRuns() {
        FakeCatalog catalog = new FakeCatalog(TWO_SCREENS);
        catalog.virtualScreen();
        catalog.monitors();
        catalog.virtualScreen();
        assertEquals(1, catalog.scriptCalls.get(), "同一实例多次取值只跑一次脚本（60s 缓存）");

        catalog.invalidate();
        catalog.virtualScreen();
        assertEquals(2, catalog.scriptCalls.get(), "invalidate() 后应重新取数");
    }

    @Test
    @DisplayName("TC-39 一次请求内多入口取值只跑一次脚本")
    void singleRequestReusesOneScriptRun() {
        FakeCatalog catalog = new FakeCatalog(TWO_SCREENS);
        catalog.virtualScreen();
        catalog.monitors();
        catalog.virtualScreen();
        catalog.monitors();
        assertEquals(1, catalog.scriptCalls.get(), "同一次 capture 的多分支取值不得各跑一次脚本");
    }

    @Test
    @DisplayName("TC-35 AWT 主屏兜底返回合法尺寸（无头环境下会走 1920×1080 分支）")
    void awtPrimaryScreenIsUsableOnThisMachine() {
        DesktopDisplayCatalog catalog = new DesktopDisplayCatalog(new ObjectMapper(), null);
        Rectangle screen = catalog.awtPrimaryScreen();
        assertNotNull(screen, "AWT 兜底不得返回 null");
        assertTrue(screen.width > 0 && screen.height > 0, "主屏尺寸应 > 0，实际=" + screen);
        // 说明：真正触发 HeadlessException / AWTError 需要无头 JVM，本机（有头桌面）无法构造；
        // 这里只钉住「返回值恒合法」；Toolkit 失败分支已包 try/catch 并落 1920×1080（见类源码）。
    }
}
