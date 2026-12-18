package com.example.agentdeepseek.ops.acp.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 方向 B 的 {@code fs/read_text_file} / {@code fs/write_text_file} 处理者（T16）。
 *
 * <p><b>判定一律走 {@link #isInsideWorkDir} + {@link #isProtectedDir}</b>：工作目录内且非受保护目录的
 * **读** 两档位都自动通过（并留痕）；其余（目录外读 / 受保护目录读 / **写**）一律人工确认，
 * 且写文件**不提供**「本次任务内始终允许」。</p>
 *
 * <p>写文件硬上限 2MB；越界或读不到一律回结构化错误，不做静默截断。</p>
 */
public final class AcpFsHandler {

    /** 写文件大小上限（字节） */
    public static final long MAX_WRITE_BYTES = 2L * 1024 * 1024;

    /** 受保护目录（相对文件名 / 目录名段）：读这些路径也要人工确认 */
    private static final List<String> PROTECTED_SEGMENTS = List.of(
            ".ssh", ".gnupg", ".aws", ".kube", "windows/system32", "windows/syswow64", "/etc", "program files");

    private AcpFsHandler() {
    }

    /** 把外部传来的路径解析成真实路径（相对 = 相对工作目录） */
    public static Path resolve(String workDir, String filePath) {
        Path p = Path.of(filePath == null ? "" : filePath);
        if (!p.isAbsolute()) {
            p = Path.of(workDir).resolve(p);
        }
        return p.normalize();
    }

    /** 目标是否落在工作目录内（normalize 之后 startsWith；解析失败按「不在」处理，宁严不宽） */
    public static boolean isInsideWorkDir(String workDir, String filePath) {
        try {
            if (workDir == null || workDir.isBlank() || filePath == null || filePath.isBlank()) {
                return false;
            }
            Path root = Path.of(workDir).toAbsolutePath().normalize();
            Path target = resolve(workDir, filePath).toAbsolutePath().normalize();
            return target.startsWith(root);
        } catch (Exception e) {
            return false;
        }
    }

    /** 是否受保护目录（命中即必须人工确认，任何档位） */
    public static boolean isProtectedDir(String filePath) {
        if (filePath == null) {
            return false;
        }
        String lower = filePath.replace('\\', '/').toLowerCase();
        for (String seg : PROTECTED_SEGMENTS) {
            if (lower.contains(seg)) {
                return true;
            }
        }
        return false;
    }

    /** 读文件（调用方已决定「允许」之后才调） */
    public static String read(String workDir, String filePath) throws IOException {
        Path target = resolve(workDir, filePath);
        if (!Files.isRegularFile(target)) {
            throw new IOException("文件不存在或不是普通文件: " + filePath);
        }
        return Files.readString(target, StandardCharsets.UTF_8);
    }

    /** 写文件（调用方已决定「允许」之后才调）；超过 2MB 直接拒绝 */
    public static void write(String workDir, String filePath, String content) throws IOException {
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_WRITE_BYTES) {
            throw new IOException("写入内容超过 2MB 上限");
        }
        Path target = resolve(workDir, filePath);
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.write(target, bytes);
    }

    /** 留痕用的可读摘要（只写路径与字节数，不写内容） */
    public static String auditLine(String action, String filePath, long bytes) {
        return action + " " + filePath + (bytes >= 0 ? "（" + bytes + " 字节）" : "");
    }
}
