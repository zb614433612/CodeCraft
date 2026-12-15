package com.example.agentdeepseek.workspace.model.dto;

/**
 * 文件「磁盘状态」快照：前端据此判断打开着的文件是否被外部（AI 工具、其他编辑器）改过。
 *
 * <p>为什么用「大小 + 修改时间」而不是内容哈希：轮询每 2 秒一次，算哈希要把整个文件读一遍，
 * 大文件上就是持续 IO；而 size + lastModified 只需一次 stat，足够覆盖真实的编辑场景
 * （改了内容几乎不可能大小与 mtime 同时不变）。</p>
 *
 * @param exists       文件是否存在（外部删除 / 改名时为 false，前端据此提示）
 * @param size         字节数
 * @param lastModified 最后修改时间（epoch millis）
 */
public record FileStatDto(boolean exists, long size, long lastModified) {
}
