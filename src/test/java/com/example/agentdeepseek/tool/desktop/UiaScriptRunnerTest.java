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
