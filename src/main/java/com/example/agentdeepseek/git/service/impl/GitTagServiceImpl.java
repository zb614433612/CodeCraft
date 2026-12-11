package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.service.GitTagService;
import com.example.agentdeepseek.git.support.GitCommandExecutor;
import com.example.agentdeepseek.git.support.GitResults;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Git 标签服务实现（批次 5b-2：从控制器原样搬出，行为不变）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitTagServiceImpl implements GitTagService {

    private final GitCommandExecutor gitExecutor;

    @Override
    public Map<String, Object> list(String projectRoot) {
        Map<String, Object> result = new LinkedHashMap<>();
        GitCommandExecutor.GitResult r = gitExecutor.execute(projectRoot, "tag", "-l");
        if (!r.success()) {
            result.put("success", false);
            result.put("error", r.output());
            return result;
        }
        List<String> tags = new ArrayList<>();
        for (String line : r.output().split("\n")) {
            String name = line.trim();
            if (!name.isEmpty()) {
                tags.add(name);
            }
        }
        result.put("success", true);
        result.put("tags", tags);
        return result;
    }

    @Override
    public Map<String, Object> create(String projectRoot, String name, String message) {
        if (projectRoot == null || projectRoot.isEmpty() || name == null || name.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot 或 name");
        }
        if (name.startsWith("-")) {
            return GitResults.error("参数不合法：标签名不能以 '-' 开头");
        }

        List<String> args = new ArrayList<>();
        args.add("tag");
        if (message != null && !message.isBlank()) {
            args.add("-a");
            args.add(name);
            args.add("-m");
            args.add(message);
        } else {
            args.add(name);
        }
        return GitResults.of(gitExecutor.execute(projectRoot, args.toArray(new String[0])));
    }

    @Override
    public Map<String, Object> delete(String projectRoot, String name) {
        if (name != null && name.startsWith("-")) {
            return GitResults.error("参数不合法：标签名不能以 '-' 开头");
        }
        return GitResults.of(gitExecutor.execute(projectRoot, "tag", "-d", name));
    }

    @Override
    public Map<String, Object> push(String projectRoot, String name, String remote) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        String useRemote = (remote == null || remote.isBlank()) ? "origin" : remote;

        List<String> args = new ArrayList<>();
        args.add("push");
        args.add(useRemote);
        if (name != null && !name.isBlank()) {
            args.add(name);
        } else {
            args.add("--tags");
        }
        return GitResults.of(gitExecutor.executeWithStoredAuth(projectRoot, args.toArray(new String[0])));
    }
}