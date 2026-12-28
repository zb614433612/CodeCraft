package com.example.agentdeepseek.tool.desktop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 常驻脚本进程（uia-worker.ps1）协议与复用的集成测试。
 *
 * <p>这个测试起真实的 PowerShell worker，验证的是「协议能不能跑通」而不是纯逻辑：</p>
 * <ol>
 *   <li>worker 预热后打印就绪标记；</li>
 *   <li>一次真实 dump 请求能产出含新字段的 JSON；</li>
 *   <li>第二次请求复用同一个进程，比首次明显更快（省掉约 1.3 秒的进程启动 + 程序集加载）；</li>
 *   <li>含中文的参数经 base64 + JSON 往返不乱码（UIA 元素名含中文是常态，也是已知的编码坑）。</li>
 * </ol>
 *
 * <p>需要 Windows + 图形会话：非 Windows 环境自动跳过（Assumptions）。</p>
 */
class UiaScriptRunnerTest {

    private static final String WORKER_RESOURCE = "/tool/desktop/uia-worker.ps1";
    private static final String DUMP_RESOURCE = "/tool/desktop/uia-dump.ps1";
    private static final String READY_MARKER = "DSH_UIA_WORKER_READY";

    @Test
    @DisplayName("常驻 worker：能预热、能连续应答同一请求，且复用比冷启动快")
    void workerStartsAndReusesProcess() throws Exception {
        assumeTrue(isWindows(), "UIA 脚本只在 Windows 生效");

        Path worker = extract(WORKER_RESOURCE, "codecraft-test-worker-");
        Path dump = extract(DUMP_RESOURCE, "codecraft-test-dump-");

        ProcessBuilder pb = new ProcessBuilder(List.of(
                "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
                "-File", worker.toString()));
        pb.redirectErrorStream(false);
        Process process = pb.start();
        BufferedWriter toWorker = new BufferedWriter(
                new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        BufferedReader fromWorker = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        Path outFile = Files.createTempFile("codecraft-test-out-", ".json");
        try {
            String ready = fromWorker.readLine();
            assertTrue(READY_MARKER.equals(ready), "worker 预热完成并打印就绪标记，实际=" + ready);

            // 第一次：真实 dump 请求（含预热）
            long t1 = System.currentTimeMillis();
            String resp1 = roundTrip(toWorker, fromWorker, dump, outParams(outFile));
            long ms1 = System.currentTimeMillis() - t1;
            assertTrue(resp1 != null && resp1.startsWith("OK"), "第一次请求成功响应 OK，实际=" + resp1);
            assertTrue(Files.isRegularFile(outFile) && Files.size(outFile) > 0, "第一次请求产出结果文件");
            String json = Files.readString(outFile, StandardCharsets.UTF_8);
            assertTrue(json.contains("\"elements\""), "dump 输出含 elements 字段");
            assertTrue(json.contains("\"depth\""), "dump 输出含 depth 字段（batch5 新增层级）");

            // 第二次：同一个 worker 再跑一次
            Files.deleteIfExists(outFile);
            long t2 = System.currentTimeMillis();
            String resp2 = roundTrip(toWorker, fromWorker, dump, outParams(outFile));
            long ms2 = System.currentTimeMillis() - t2;
            assertTrue(resp2 != null && resp2.startsWith("OK"), "第二次请求成功响应 OK，实际=" + resp2);
            assertTrue(Files.isRegularFile(outFile) && Files.size(outFile) > 0, "第二次请求产出结果文件");
            assertTrue(ms2 < ms1, "复用比首次快（首次 " + ms1 + "ms，复用 " + ms2 + "ms）");
        } finally {
            try {
                toWorker.write("quit");
                toWorker.newLine();
                toWorker.flush();
                process.waitFor(5, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // 清理阶段失败不影响断言结果
            }
            process.destroyForcibly();
            Files.deleteIfExists(outFile);
        }
    }

    @Test
    @DisplayName("中文参数经 base64 + JSON 往返不乱码")
    void chineseParameterSurvivesBase64JsonRoundTrip() {
        String original = "保存（另存为）";
        String json = "{\"op\":\"echo\",\"script\":\"x.ps1\",\"params\":{\"Name\":\"" + original + "\"}}";
        String b64 = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        String decoded = new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
        assertTrue(decoded.contains(original), "中文参数经编码链路应完全还原");
    }

    // ==================== 脚本契约（B3） ====================

    @Test
    @DisplayName("TC-31 / TC-38 纯 ASCII：桌面脚本（8 个：win-list / win-capture / win-display / win-post / win-focus / win-idle / win-apps / uia-worker）均无非 ASCII 字节")
    void desktopWindowScriptsArePureAscii() throws Exception {
        for (String resource : List.of("/tool/desktop/win-list.ps1", "/tool/desktop/win-capture.ps1",
                "/tool/desktop/win-display.ps1", "/tool/desktop/win-post.ps1",
                "/tool/desktop/win-focus.ps1", "/tool/desktop/win-idle.ps1",
                "/tool/desktop/win-apps.ps1", "/tool/desktop/uia-worker.ps1")) {
            byte[] raw = resourceBytes(resource);
            int bad = 0;
            for (byte b : raw) {
                if ((b & 0xFF) > 127) {
                    bad++;
                }
            }
            assertEquals(0, bad, resource + " 必须是纯 ASCII（PS 5.1 按系统代码页解码，非 ASCII 会吞换行）");
        }
    }

    @Test
    @DisplayName("B4 脚本契约：win-display stdout 静默；win-post 补 DPI 感知与 100% 恒等换算")
    void winDisplaySilenceAndWinPostDpiContract() throws Exception {
        String disp = new String(resourceBytes("/tool/desktop/win-display.ps1"), StandardCharsets.UTF_8);
        assertTrue(disp.contains("EnumDisplayMonitors"), "win-display 必须用 EnumDisplayMonitors");
        assertTrue(disp.contains("GetMonitorInfo"), "win-display 必须用 GetMonitorInfo 取 rcMonitor");
        assertTrue(disp.contains("SetProcessDpiAwareness(2)"), "win-display 必须 DPI 感知，否则拿到的是逻辑像素");
        assertTrue(disp.contains("\"virtual\""), "输出契约必须含 virtual（虚拟屏并集）");
        assertFalse(disp.contains("Write-Output"),
                "win-display 不得往 stdout 打任何行（UiaScriptRunner 按 stdout 行判成败，额外行会被当失败）");
        assertFalse(disp.contains("DISP_OUT="), "不得再打 DISP_OUT= 之类诊断行（评审 S1）");

        String post = new String(resourceBytes("/tool/desktop/win-post.ps1"), StandardCharsets.UTF_8);
        assertTrue(post.contains("SetProcessDpiAwareness(2)"), "win-post 必须补 DPI 感知（否则 WindowFromPoint/ScreenToClient 返回逻辑坐标）");
        assertTrue(post.contains("GetDpiForWindow"), "必须读接收窗口的 DPI");
        assertTrue(post.contains("GetWindowDpiAwarenessContext")
                && post.contains("GetAwarenessFromDpiAwarenessContext"), "必须判定接收窗口是否 DPI UNAWARE");
        assertTrue(post.contains("$scale = 1.0"), "默认 scale 必须是 1.0（100% 恒等、API 不可用时也恒等）");
        assertTrue(post.contains("$level -eq 0 -and $dpi -gt 96"), "只有 UNAWARE 且 dpi>96 才换算");
        assertTrue(post.contains("scale = [double]$scale"), "输出 JSON 必须带 scale（纯增量字段）");
    }

    @Test
    @DisplayName("B3 脚本契约：DWM attr 9 已接入；$enableCrop 是脚本内常量（不入 param、不读环境）")
    void dwmAttrAndCropSwitchContract() throws Exception {
        String list = new String(resourceBytes("/tool/desktop/win-list.ps1"), StandardCharsets.UTF_8);
        String cap = new String(resourceBytes("/tool/desktop/win-capture.ps1"), StandardCharsets.UTF_8);

        assertTrue(list.contains("DwmGetWindowAttribute($hWnd, 9, [ref]$ef, 16)"),
                "win-list 必须用 DWMWA_EXTENDED_FRAME_BOUNDS(9) + sizeof(RECT)=16");
        assertTrue(list.contains("$frame = 'dwm'") && list.contains("$frame = 'rect'"),
                "win-list 必须标记本次用的是哪种矩形口径");
        assertTrue(list.contains("IsIconic"), "最小化窗口要先跳过 DWM 分支");

        assertTrue(cap.contains("DwmGetWindowAttribute($h, 9, [ref]$ef, 16)"), "win-capture 必须用同一 attr 9");
        assertTrue(cap.contains("$frame = 'dwm'"), "裁剪生效时 frame 必须置为 dwm");
        assertTrue(cap.contains("'black_frame'"), "黑帧检查必须保留（裁剪前 + 裁剪后）");
        assertTrue(cap.contains("$diag = "), "必须输出 diag 诊断对象");

        // $enableCrop 只能是脚本体内的普通赋值：不能进 param 块、不能从环境/参数读
        assertTrue(cap.contains("$enableCrop = $true"), "$enableCrop 必须是脚本内普通赋值");
        int paramStart = cap.indexOf("param(");
        assertTrue(paramStart >= 0, "找不到 param(...) 块");
        int paramEnd = cap.indexOf(")", paramStart);
        assertTrue(paramEnd > paramStart, "param(...) 块未闭合");
        assertFalse(cap.substring(paramStart, paramEnd).contains("enableCrop"),
                "$enableCrop 不得写进 param(...)（否则就是事实上的隐藏配置项）");
        for (String line : cap.split("\n")) {
            if (line.contains("enableCrop")) {
                assertFalse(line.contains("$env:"), "$enableCrop 不得从环境变量读：" + line);
                assertFalse(line.trim().startsWith("["), "$enableCrop 不得写成 param 参数：" + line);
            }
        }
    }

    private static byte[] resourceBytes(String resource) throws Exception {
        try (var in = UiaScriptRunnerTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("脚本资源缺失: " + resource);
            }
            return in.readAllBytes();
        }
    }

    // ==================== 辅助 ====================

    private static String roundTrip(BufferedWriter toWorker, BufferedReader fromWorker,
                                    Path script, Map<String, String> params) throws Exception {
        String json = buildJson("dump", script.toString(), params);
        String b64 = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        toWorker.write(b64);
        toWorker.newLine();
        toWorker.flush();
        return fromWorker.readLine();
    }

    private static Map<String, String> outParams(Path outFile) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("Region", "0,0,100000,100000");
        params.put("OutFile", outFile.toString());
        return params;
    }

    /** 极简 JSON 拼装（只为测试构造请求） */
    private static String buildJson(String op, String script, Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"op\":\"").append(op).append("\",\"script\":\"").append(escape(script))
                .append("\",\"params\":{");
        boolean first = true;
        for (Map.Entry<String, String> e : params.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(escape(e.getKey())).append("\":\"")
                    .append(escape(e.getValue())).append('"');
        }
        sb.append("}}");
        return sb.toString();
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static Path extract(String resource, String prefix) throws Exception {
        try (var in = UiaScriptRunnerTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("脚本资源缺失: " + resource);
            }
            Path p = Files.createTempFile(prefix, ".ps1");
            Files.write(p, in.readAllBytes());
            p.toFile().deleteOnExit();
            return p;
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
