package com.example.agentdeepseek.git.service;

import java.util.Map;

/**
 * Git 标签服务（批次 5b-2）。
 *
 * <p>标签推送走带凭据的通道：与 push 一样，私有仓库没有 Token 会直接失败。</p>
 */
public interface GitTagService {

    /** 标签列表（返回标签名数组） */
    Map<String, Object> list(String projectRoot);

    /** 创建标签（有 message 走附注标签 -a -m，否则轻量标签） */
    Map<String, Object> create(String projectRoot, String name, String message);

    /** 删除本地标签 */
    Map<String, Object> delete(String projectRoot, String name);

    /** 推送标签（不传 name 则推送全部 --tags） */
    Map<String, Object> push(String projectRoot, String name, String remote);
}