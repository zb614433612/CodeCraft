package com.example.agentdeepseek.git.service;

import java.util.Map;

/**
 * Git 分支与远程同步服务（批次 5b-2）。
 *
 * <p>把「分支浏览 / 切换 / 创建 / 删除 / 合并」与「pull / fetch / push」放在一起：
 * 它们共享同一套分支名解析规则与 Token 注入通道，拆开会让「远程分支名怎么切分」
 * 这类规则出现第二份实现。</p>
 *
 * <p><b>安全约束</b>：远程名与分支名会作为 git 命令行参数传入，以 {@code -} 开头会被
 * 当成选项（如 {@code --force} / {@code --orphan}），因此所有接收名字的方法都必须拒绝。</p>
 */
public interface GitBranchService {

    /** 分支列表：本地分支 + 远程分支（带 hasLocal 标记）+ 当前分支 */
    Map<String, Object> branches(String projectRoot);

    /** 检出远程分支到本地：已有同名则切换，否则建立跟踪分支 */
    Map<String, Object> checkoutRemote(String projectRoot, String remote, String branch);

    /** 切换分支 */
    Map<String, Object> switchBranch(String projectRoot, String name);

    /** 创建分支（switchTo=true 时创建并切换） */
    Map<String, Object> createBranch(String projectRoot, String name, boolean switchTo);

    /** 删除分支（force=true 走 -D） */
    Map<String, Object> deleteBranch(String projectRoot, String name, boolean force);

    /** 合并分支到当前分支；冲突时把 git 输出改写成可操作提示 */
    Map<String, Object> merge(String projectRoot, String branch, boolean noFf, String message);

    /** 拉取远程更新（自动注入已保存 Token） */
    Map<String, Object> pull(String projectRoot, String remote, String branch);

    /** 获取远程更新（不合并） */
    Map<String, Object> fetch(String projectRoot, String remote, boolean prune);

    /** 推送到远程；被拒绝时给出「先 pull」的可操作提示 */
    Map<String, Object> push(String projectRoot, String remote, String branch,
                             boolean setUpstream, boolean force);
}