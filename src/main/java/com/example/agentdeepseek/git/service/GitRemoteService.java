package com.example.agentdeepseek.git.service;

import java.util.Map;

/**
 * Git 远程仓库配置服务（批次 5b-2）。
 *
 * <p>只管理本地 remote 配置（add / set-url / remove），不涉及推送本身；
 * 推送在 {@link GitBranchService}。</p>
 */
public interface GitRemoteService {

    /** 远程仓库列表（原始 {@code git remote -v} 文本） */
    Map<String, Object> list(String projectRoot);

    /** 添加或修改远程仓库：已存在同名时 set-url，否则 add */
    Map<String, Object> save(String projectRoot, String name, String url);

    /** 移除远程仓库配置（仅移除本地配置，不影响远端） */
    Map<String, Object> remove(String projectRoot, String name);
}