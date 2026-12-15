package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.workspace.model.vo.DefinitionVO;
import com.example.agentdeepseek.workspace.support.JavaSourceIndexer;
import com.example.agentdeepseek.workspace.service.impl.CodeIndexServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * 代码索引冒烟验证（不依赖 JUnit，直接用 main 跑）。
 *
 * <p>验证三条最关键的断言：</p>
 * <ol>
 *   <li>项目内的接口能被索引到（解析链路通）；</li>
 *   <li>JDK 类型（{@code List} / {@code Long}）必须返回空 —— 「点 List 跳到随机文件」的回归防线；</li>
 *   <li>返回的路径必须真实存在。</li>
 * </ol>
 *
 * <p>跑法：{@code mvn test-compile} 后
 * {@code mvn exec:java -Dexec.mainClass=... -Dexec.classpathScope=test}</p>
 */
public final class CodeIndexSmokeTest {

    private static final Path PROJECT_ROOT = Paths.get("").toAbsolutePath();

    public static void main(String[] args) {
        CodeIndexService service = new CodeIndexServiceImpl(new JavaSourceIndexer(), new ObjectMapper());
        int failures = 0;

        // 用例 1：项目内接口
        String caller = PROJECT_ROOT
                .resolve("src/main/java/com/example/agentdeepseek/controller/ProjectController.java")
                .toString();
        List<DefinitionVO> typeHits = service.search(PROJECT_ROOT.toString(), caller,
                "AgentConfigService", 0, 10);
        if (typeHits.isEmpty()) {
            System.out.println("[FAIL] 项目内接口 AgentConfigService 没有被索引到");
            failures++;
        } else {
            DefinitionVO first = typeHits.get(0);
            String path = first.getPath() == null ? "" : first.getPath().replace('\\', '/');
            boolean ok = path.endsWith("AgentConfigService.java")
                    && Files.isRegularFile(Paths.get(first.getPath()));
            System.out.printf("[%s] 接口跳转 → %s:%d (%s)%n",
                    ok ? "OK" : "FAIL", path, first.getLine(), first.getKind());
            if (!ok) {
                failures++;
            }
        }

        // 用例 2：JDK 类型必须返回空
        String self = PROJECT_ROOT
                .resolve("src/main/java/com/example/agentdeepseek/service/codeindex/CodeIndexService.java")
                .toString();
        for (String jdkType : List.of("List", "Long", "String", "Map")) {
            List<DefinitionVO> hits = service.search(PROJECT_ROOT.toString(), self, jdkType, 0, 10);
            if (!hits.isEmpty()) {
                System.out.printf("[FAIL] JDK 类型 %s 返回了 %d 条结果，第一条: %s%n",
                        jdkType, hits.size(), hits.get(0).getPath());
                failures++;
            } else {
                System.out.printf("[OK] JDK 类型 %s 正确返回空%n", jdkType);
            }
        }

        // 用例 3：方法名跳转，路径必须真实存在
        List<DefinitionVO> methodHits = service.search(PROJECT_ROOT.toString(),
                PROJECT_ROOT.resolve("src/main/java/com/example/agentdeepseek/service/impl/ProjectServiceImpl.java")
                        .toString(),
                "searchFiles", 0, 5);
        if (methodHits.isEmpty()) {
            System.out.println("[WARN] 方法 searchFiles 没有解析到候选（可能索引未覆盖）");
        } else {
            boolean allExist = methodHits.stream()
                    .allMatch(h -> h.getPath() != null && Files.isRegularFile(Paths.get(h.getPath())));
            System.out.printf("[%s] 方法跳转 %d 条候选，路径%s%n",
                    allExist ? "OK" : "FAIL", methodHits.size(), allExist ? "均存在" : "有不存在项");
            if (!allExist) {
                failures++;
            }
        }

        System.out.println(failures == 0 ? "\n=== 全部通过 ===" : "\n=== 失败 " + failures + " 项 ===");
        if (failures > 0) {
            System.exit(1);
        }
    }

    private CodeIndexSmokeTest() {
    }
}
