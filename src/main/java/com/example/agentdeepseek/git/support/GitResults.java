package com.example.agentdeepseek.git.support;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Git 命令结果 → 接口返回体的统一封装（批次 5b 抽取）。
 *
 * <p>抽取原因：控制器与新的 {@code GitWorkspaceService} 都要把
 * {@link GitCommandExecutor.GitResult} 转成前端约定的 {@code {success, output, error}} 结构。
 * 如果各写一份，失败分支是否带 {@code error} 字段就会慢慢分叉，前端只能靠猜。</p>
 */
public final class GitResults {

    private GitResults() {
    }

    /** 成功/失败统一封装：失败时额外带 error（与前端既有约定一致） */
    public static Map<String, Object> of(GitCommandExecutor.GitResult result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", result.success());
        body.put("output", result.output());
        if (!result.success()) {
            body.put("error", result.output());
        }
        return body;
    }

    /** 参数校验失败等「未执行命令」的错误返回 */
    public static Map<String, Object> error(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", message);
        return body;
    }
}