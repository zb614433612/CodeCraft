package com.example.agentdeepseek.git.service;

import java.util.List;
import java.util.Map;

/**
 * Git 工作区与提交流程服务（git 域业务层，批次 5b 第一组）。
 *
 * <p><b>为什么要从控制器抽出来</b>：这些方法原来直接写在 42KB 的控制器里，
 * 「组装 git 参数、调用命令、解析输出、拼返回体」与 HTTP 语义混在一处 ——
 * 既没法单测（必须先起 Spring、还得有真实仓库），也无法被其他调用方复用
 * （例如 AI 工具需要同样的「当前工作区有哪些改动」口径）。</p>
 *
 * <p>本接口只覆盖第一组（状态 / 差异 / 暂存 / 提交 / 历史）。
 * 分支、远程、储藏、标签等仍在控制器内，后续按组迁入。</p>
 */
public interface GitWorkspaceService {

    /**
     * 仓库状态：是否 git 仓库、当前分支、变更文件清单、是否有 Token、远程地址。
     *
     * <p>变更清单由「已跟踪文件的内容差异」+「未跟踪文件」两部分组成，
     * 并过滤构建产物目录（{@code target/}、{@code node_modules/} 等）。</p>
     */
    Map<String, Object> status(String projectRoot);

    /**
     * 文件差异：始终以 HEAD 为基准（{@code git diff [--cached] HEAD -- file}），
     * 展示的是「工作区/暂存区 vs 最新提交」，而不是「工作区 vs 暂存区」。
     */
    Map<String, Object> diff(String projectRoot, String file, boolean staged);

    /** 暂存文件：{@code all=true} 走 {@code git add -A}，否则按文件列表暂存 */
    Map<String, Object> add(String projectRoot, List<String> files, boolean all);

    /** 提交：暂存区为空时直接返回失败，不产生空提交 */
    Map<String, Object> commit(String projectRoot, String message);

    /** 提交历史（{@code git log --oneline -n <maxCount>}） */
    Map<String, Object> log(String projectRoot, int maxCount);
}