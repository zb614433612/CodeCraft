package com.example.agentdeepseek.git.service.impl;

import com.example.agentdeepseek.git.service.GitStashService;
import com.example.agentdeepseek.git.support.GitCommandExecutor;
import com.example.agentdeepseek.git.support.GitResults;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Git 储藏服务实现（批次 5b-2：从控制器原样搬出，行为不变）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitStashServiceImpl implements GitStashService {

    private final GitCommandExecutor gitExecutor;

    @Override
    public Map<String, Object> save(String projectRoot, String message) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }

        List<String> args = new ArrayList<>();
        args.add("stash");
        args.add("push");
        if (message != null && !message.isBlank()) {
            args.add("-m");
            args.add(message);
        }
        return GitResults.of(gitExecutor.execute(projectRoot, args.toArray(new String[0])));
    }

    @Override
    public Map<String, Object> list(String projectRoot) {
        return GitResults.of(gitExecutor.execute(projectRoot, "stash", "list"));
    }

    @Override
    public Map<String, Object> pop(String projectRoot, Integer index) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        String stashRef = buildStashRef(index);
        GitCommandExecutor.GitResult r = stashRef == null
                ? gitExecutor.execute(projectRoot, "stash", "pop")
                : gitExecutor.execute(projectRoot, "stash", "pop", stashRef);
        return GitResults.of(r);
    }

    @Override
    public Map<String, Object> drop(String projectRoot, Integer index) {
        if (projectRoot == null || projectRoot.isEmpty()) {
            return GitResults.error("缺少必要参数 projectRoot");
        }
        String stashRef = buildStashRef(index);
        GitCommandExecutor.GitResult r = stashRef == null
                ? gitExecutor.execute(projectRoot, "stash", "drop")
                : gitExecutor.execute(projectRoot, "stash", "drop", stashRef);
        return GitResults.of(r);
    }

    /** 将索引转换为 stash@{n}；未提供时返回 null（使用默认最新） */
    private static String buildStashRef(Integer index) {
        if (index == null) {
            return null;
        }
        return "stash@{" + Math.max(index, 0) + "}";
    }
}