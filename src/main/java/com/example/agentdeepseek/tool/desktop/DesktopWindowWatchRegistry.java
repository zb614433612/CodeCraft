package com.example.agentdeepseek.tool.desktop;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 窗口变化提醒（轻量版「窗口活动监视」）：记住上次窗口清单的指纹，下次列清单时指出变化。
 *
 * <p><b>为什么要有它</b>：模型拿到一份窗口清单后，中间可能隔了几轮别的操作（甚至是用户自己
 * 动了窗口）——再看旧清单里的「#2 在 595,98」就可能已经过期。这里对比两次清单，把
 * 「标题变了 / 位置动了 / 尺寸变了 / 前台切换了」一字说清，让模型知道哪些信息要重新确认。</p>
 *
 * <p><b>它不做什么</b>：不监听系统级输入、不判断「是谁」动的窗口（那需要全局钩子，成本高收益低）。
 * 它只是把「两次清单之间确实变了」如实说出来。新出现的窗口不算「变化」（免得每次列清单都被
 * 一堆新窗口刷屏）。</p>
 */
@Component
public class DesktopWindowWatchRegistry {

    /** 上次记录的一个窗口指纹 */
    public record Watch(long hwnd, String title, int x, int y, int width, int height, boolean foreground) {

        public Watch {
            title = title == null ? "" : title;
        }
    }

    /** 会话 → （hwnd → 指纹） */
    private final Map<Long, Map<Long, Watch>> watches = new ConcurrentHashMap<>();

    /**
     * 与上次清单对比，返回变化描述（最多 6 条），同时把本次清单记为新的基线。
     *
     * @param conversationId 会话ID（null → 直接返回空，不记录）
     * @param windows        本次窗口清单
     * @return 变化描述（空列表 = 没有可报的变化，或没有上次基线）
     */
    public List<String> diffAndUpdate(Long conversationId, List<DesktopWindow> windows) {
        if (conversationId == null || windows == null) {
            return List.of();
        }
        Map<Long, Watch> previous = watches.getOrDefault(conversationId, Map.of());
        List<String> changes = new ArrayList<>();
        for (DesktopWindow w : windows) {
            Watch was = previous.get(w.hwnd());
            if (was == null) {
                continue;
            }
            List<String> parts = new ArrayList<>();
            if (!was.title().equals(w.title())) {
                parts.add("标题「" + shorten(was.title()) + "」→「" + shorten(w.title()) + "」");
            }
            if (was.x() != w.x() || was.y() != w.y()) {
                parts.add("位置 (" + was.x() + "," + was.y() + ") → (" + w.x() + "," + w.y() + ")");
            }
            if (was.width() != w.width() || was.height() != w.height()) {
                parts.add("尺寸 " + was.width() + "x" + was.height() + " → " + w.width() + "x" + w.height());
            }
            if (was.foreground() != w.foreground()) {
                parts.add(w.foreground() ? "变成了前台窗口" : "不再是前台窗口");
            }
            if (!parts.isEmpty()) {
                changes.add("「" + shorten(w.title()) + "」" + String.join("；", parts));
            }
        }
        Map<Long, Watch> now = new LinkedHashMap<>();
        for (DesktopWindow w : windows) {
            now.put(w.hwnd(), new Watch(w.hwnd(), w.title(), w.x(), w.y(), w.width(), w.height(), w.foreground()));
        }
        watches.put(conversationId, now);
        if (changes.size() > 6) {
            List<String> trimmed = new ArrayList<>(changes.subList(0, 6));
            trimmed.add("…（其余 " + (changes.size() - 6) + " 个窗口也有变化）");
            return trimmed;
        }
        return changes;
    }

    private static String shorten(String title) {
        String text = title == null ? "" : title.replaceAll("\\s+", " ").trim();
        return text.length() > 24 ? text.substring(0, 24) + "…" : text;
    }
}
