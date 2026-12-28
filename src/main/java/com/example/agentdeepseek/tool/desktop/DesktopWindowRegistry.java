package com.example.agentdeepseek.tool.desktop;

import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 会话级「最近一次窗口清单」注册表（desktop action=windows 写入 / capture + control 读取）。
 *
 * <p>对外给模型看的窗口编号是 1-based 的 {@code #N}（与窗口清单文本一致），
 * capture 的 {@code window=N} 与 control 的 {@code targetWindow=N} 都用这个编号。
 * 存的是完整 {@link DesktopWindow}（含 hwnd 与矩形），所以后续既能按句柄重新校验
 * 「窗口是否还在原位」，也能拿到窗口矩形作为坐标基准。</p>
 *
 * <ul>
 *   <li>过期：超过 {@link #TTL_MS} 视为失效（窗口标题/位置变化很快，陈旧清单会指到别的窗口）。</li>
 *   <li>容量：{@link #MAX_ENTRIES} 上限，按插入顺序淘汰最旧会话条目。</li>
 * </ul>
 */
@Component
public class DesktopWindowRegistry {

    /**
     * 条目过期时间（毫秒）：10 分钟（窗口标题/位置比截图更容易变）。
     *
     * <p>注意：截图基准 {@link CaptureContextRegistry} 的 TTL 已改为 5 分钟，本值（10 分钟）现在反而<b>长于</b>
     * 截图基准——因此不能靠「窗口清单比基准先过期」来做基准校验，窗口基准校验由 {@link DesktopWindowBaseline}
     * 另行负责。</p>
     */
    private static final long TTL_MS = 10 * 60 * 1000L;

    /** 容量上限（会话数） */
    private static final int MAX_ENTRIES = 200;

    /**
     * 一次窗口枚举的快照。
     *
     * @param windows            窗口清单（1-based 编号 = 下标+1）
     * @param capturedAtEpochMs  写入时间戳（毫秒）
     */
    public record WindowSnapshot(java.util.List<DesktopWindow> windows, long capturedAtEpochMs) {

        public WindowSnapshot {
            windows = windows == null ? java.util.List.of() : java.util.List.copyOf(windows);
        }
    }

    private final Map<Long, WindowSnapshot> snapshots = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, WindowSnapshot> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });

    /** 记录会话最近一次窗口清单（覆盖旧值；空清单也覆盖——表示「本次没找到窗口」） */
    public void put(Long conversationId, java.util.List<DesktopWindow> windows) {
        if (conversationId == null) {
            return;
        }
        snapshots.put(conversationId, new WindowSnapshot(windows, System.currentTimeMillis()));
    }

    /** 读取会话最近一次窗口快照（过期/不存在返回 null） */
    public WindowSnapshot get(Long conversationId) {
        if (conversationId == null) {
            return null;
        }
        WindowSnapshot snapshot = snapshots.get(conversationId);
        if (snapshot == null) {
            return null;
        }
        if (System.currentTimeMillis() - snapshot.capturedAtEpochMs() > TTL_MS) {
            snapshots.remove(conversationId);
            return null;
        }
        return snapshot;
    }

    /**
     * 按 1-based 编号取窗口（与窗口清单文本里的 #N 一致）。
     *
     * @return 窗口；无快照/编号越界/已过期返回 null
     */
    public DesktopWindow byNumber(Long conversationId, int number) {
        WindowSnapshot snapshot = get(conversationId);
        if (snapshot == null || number < 1 || number > snapshot.windows().size()) {
            return null;
        }
        return snapshot.windows().get(number - 1);
    }

    /**
     * 按 hwnd 取窗口（窗口级基准校验用：判断该窗口是否还在清单里）。
     */
    public DesktopWindow byHwnd(Long conversationId, long hwnd) {
        WindowSnapshot snapshot = get(conversationId);
        if (snapshot == null || hwnd <= 0) {
            return null;
        }
        for (DesktopWindow window : snapshot.windows()) {
            if (window.hwnd() == hwnd) {
                return window;
            }
        }
        return null;
    }

    /** 移除会话窗口快照（会话删除等场景可选调用） */
    public void remove(Long conversationId) {
        if (conversationId != null) {
            snapshots.remove(conversationId);
        }
    }
}
