package com.example.agentdeepseek.workspace.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.awt.Desktop;
import java.nio.file.Path;

/**
 * 系统回收站服务（项目外删除的可恢复兜底）
 *
 * <p><b>为什么优先系统回收站而不是自己实现暂存目录</b>：
 * 用户对「回收站」有天然预期——知道去哪找、知道能还原、知道怎么清空。
 * 自建的暂存目录需要额外的入口、过期策略与磁盘占用说明，反而制造认知负担。
 * 桌面端（Windows / macOS）都原生支持「移入回收站」；只有无桌面环境的 Linux
 * 会返回不支持，此时调用方拒绝删除而不是降级为永久删除。</p>
 *
 * <p><b>为什么失败也绝不降级为永久删除</b>：项目外文件不在代码快照范围内，
 * 永久删除后没有任何恢复手段。宁可让用户手动处理，也不替用户做不可逆的决定。</p>
 */
@Slf4j
@Service
public class TrashService {

    /** 移入回收站的结果 */
    public enum Result {
        /** 已成功移入系统回收站 */
        MOVED,
        /** 当前系统 / 运行环境不支持回收站（无桌面、headless 等） */
        UNSUPPORTED,
        /** 支持但本次移动失败（文件被占用、权限不足、网络盘等） */
        FAILED
    }

    /**
     * 把文件或目录移入系统回收站。
     *
     * <p>文件与目录都支持；调用成功返回 {@link Result#MOVED}，此时目标路径已不存在。
     * 本方法不抛出异常——所有失败都转成枚举，由调用方决定提示文案。</p>
     */
    public Result moveToTrash(Path target) {
        if (target == null) {
            return Result.FAILED;
        }
        try {
            if (!Desktop.isDesktopSupported()) {
                log.info("当前环境不支持桌面集成，无法使用系统回收站: {}", target);
                return Result.UNSUPPORTED;
            }
            Desktop desktop = Desktop.getDesktop();
            if (!desktop.isSupported(Desktop.Action.MOVE_TO_TRASH)) {
                log.info("当前平台不支持「移入回收站」动作: {}", target);
                return Result.UNSUPPORTED;
            }
            boolean moved = desktop.moveToTrash(target.toFile());
            if (moved) {
                log.info("已移入系统回收站: {}", target);
                return Result.MOVED;
            }
            log.warn("移入回收站返回失败（文件可能被占用）: {}", target);
            return Result.FAILED;
        } catch (Throwable t) {
            // HeadlessException / UnsupportedOperationException / 安全异常等一律兜住，
            // 避免「删除工具」因桌面集成差异把整个工具调用链打挂
            log.warn("移入回收站异常: {} - {}", target, t.getMessage());
            return Result.FAILED;
        }
    }
}
