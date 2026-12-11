package com.example.agentdeepseek.git.service;

import java.util.Map;

/**
 * Git 储藏服务（批次 5b-2）。
 *
 * <p>储藏是「临时保存未提交改动」的能力，索引 {@code index} 对应用户在列表里选的那一条
 * （{@code stash@{n}}）。索引非法时不报错，按「操作最新一条」处理 ——
 * 这与前端只传一个可选数字的既有约定一致。</p>
 */
public interface GitStashService {

    /** 储藏当前改动（可选 message） */
    Map<String, Object> save(String projectRoot, String message);

    /** 列出储藏记录（返回原始列表文本） */
    Map<String, Object> list(String projectRoot);

    /** 弹出储藏（index 为空时操作最新一条） */
    Map<String, Object> pop(String projectRoot, Integer index);

    /** 删除储藏（index 为空时操作最新一条） */
    Map<String, Object> drop(String projectRoot, Integer index);
}