package com.example.agentdeepseek.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 模块边界守卫（重构批次 0 产出，对应 {@code docs/MODULE_BOUNDARIES.md}）。
 *
 * <p>把「分层单向 / 跨域只走门面 / 实现类进 impl 子包 / SQL 必须外置」这些约定
 * 变成可执行的检查，避免结构随着新代码逐步退化。</p>
 *
 * <p><b>为什么默认只报告不拦截</b>：存量欠账一次列清后才知道要豁免什么。守卫一上线
 * 就全红的话，团队会开始到处加豁免，规则直接废掉。严格模式用
 * {@code -Dmodule.boundary.strict=true} 打开，建议在批次 2 试点通过后再挂到构建上。</p>
 *
 * <p><b>白名单外置</b>：{@code src/test/resources/module-boundary-allowlist.txt}，
 * 一行一条「规则码|文件相对路径|原因|计划移除批次」。每批重构完成后必须清掉该域条目，
 * 不允许长期豁免。</p>
 *
 * <p><b>为什么不用 ArchUnit</b>：本测试只用 JDK 自带 API 扫源码，零新增依赖；
 * 且项目 {@code AGENTS.md} 明确「不允许引入与现有能力重复的新库」。</p>
 */
class ModuleBoundaryTest {

    /** 源码根目录（surefire 的工作目录是项目根） */
    private static final Path SOURCE_ROOT = Paths.get("src", "main", "java");
    /** 豁免清单 */
    private static final Path ALLOWLIST = Paths.get("src", "test", "resources", "module-boundary-allowlist.txt");
    /** 报告输出位置（构建产物目录，不污染仓库） */
    private static final Path REPORT = Paths.get("target", "module-boundary-report.txt");

    private static final String PKG = "com.example.agentdeepseek.";

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern IMPORT = Pattern.compile("^\\s*import\\s+(static\\s+)?([\\w.*]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern SQL_ANNOTATION = Pattern.compile(
            "@(Select|Insert|Update|Delete|SelectProvider|InsertProvider|UpdateProvider|DeleteProvider)\\s*\\(");

    private static final String R1 = "R1-控制器禁引数据访问层";
    private static final String R3 = "R3-数据访问层禁引服务层";
    private static final String R4 = "R4-数据访问接口禁写SQL注解";
    private static final String R5 = "R5-实现类必须在impl子包";
    private static final String R2_MAPPER = "R2-跨域禁引他域数据访问层";
    private static final String R2_IMPL = "R2-跨域禁引他域实现类";

    /** 已知业务域（用于从包名解析所属域；新增域时必须同步这里，否则规则对它是空转） */
    private static final Set<String> DOMAINS = Set.of(
            "chat", "conversation", "agent", "llm", "cost", "tool",
            "workspace", "git", "asset", "datasource", "knowledge", "ops", "p2p");

    @Test
    @DisplayName("模块边界守卫：分层规则 + 实现分包 + SQL 外置（批次 0，默认只报告）")
    void checkModuleBoundaries() throws IOException {
        List<SourceFile> sources = loadSources();
        Set<String> allowlist = loadAllowlist();

        Map<String, List<Violation>> violations = new LinkedHashMap<>();
        Map<String, List<Violation>> exempted = new LinkedHashMap<>();

        for (SourceFile source : sources) {
            for (Violation violation : check(source)) {
                if (allowlist.contains(violation.key())) {
                    exempted.computeIfAbsent(violation.rule(), key -> new ArrayList<>()).add(violation);
                } else {
                    violations.computeIfAbsent(violation.rule(), key -> new ArrayList<>()).add(violation);
                }
            }
        }

        boolean strict = Boolean.parseBoolean(System.getProperty("module.boundary.strict", "false"));
        String report = renderReport(sources.size(), allowlist.size(), violations, exempted, strict);
        System.out.println(report);
        Files.createDirectories(REPORT.getParent());
        Files.writeString(REPORT, report, StandardCharsets.UTF_8);

        if (strict) {
            long total = violations.values().stream().mapToLong(List::size).sum();
            assertTrue(total == 0,
                    "存在 " + total + " 处未豁免的模块边界违规，详见 " + REPORT.toAbsolutePath());
        }
    }

    /**
     * 逐文件跑规则。
     *
     * <p>跨域规则（R2：禁止引用其他域的 impl / mapper / support）依赖域包已经建好，
     * 当前代码还集中在 {@code service} 根与 {@code service/impl}，无法按域判定，
     * 故留到批次 2 试点结束后再启用，避免现在产生大量假阳性。</p>
     */
    private List<Violation> check(SourceFile source) {
        List<Violation> found = new ArrayList<>();
        boolean controller = source.pkg().endsWith(".controller");
        boolean mapper = source.pkg().endsWith(".mapper");

        if (controller) {
            for (ImportRef ref : source.imports()) {
                if (ref.name().startsWith(PKG + "mapper.")) {
                    found.add(new Violation(R1, source.relative(), ref.line(), "直连 " + ref.name()));
                }
            }
        }

        if (mapper) {
            for (ImportRef ref : source.imports()) {
                if (ref.name().startsWith(PKG + "service.")) {
                    found.add(new Violation(R3, source.relative(), ref.line(), "反向依赖 " + ref.name()));
                }
            }
            Matcher matcher = SQL_ANNOTATION.matcher(source.content());
            while (matcher.find()) {
                found.add(new Violation(R4, source.relative(), lineOf(source.content(), matcher.start()),
                        matcher.group(1) + " 把 SQL 写在了代码里"));
            }
        }

        String fileName = source.path().getFileName().toString();
        if (fileName.endsWith("Impl.java") && !source.pkg().contains(".impl")) {
            found.add(new Violation(R5, source.relative(), 1, "实现类不在 impl 子包（" + source.pkg() + "）"));
        }

        // R2：跨域只走门面（只对已迁入域包的 mapper / impl 生效，未迁移的顶层包不参与判定）
        String ownDomain = domainOf(source.pkg());
        for (ImportRef ref : source.imports()) {
            String targetDomain = domainOf(ref.name());
            if (targetDomain == null || targetDomain.equals(ownDomain)) {
                continue;
            }
            if (ref.name().startsWith(PKG + targetDomain + ".mapper.")) {
                found.add(new Violation(R2_MAPPER, source.relative(), ref.line(),
                        "跨域引用 " + targetDomain + " 域的数据访问层：" + ref.name()));
            }
            if (ref.name().startsWith(PKG + targetDomain + ".service.impl.")) {
                found.add(new Violation(R2_IMPL, source.relative(), ref.line(),
                        "跨域引用 " + targetDomain + " 域的实现类：" + ref.name()));
            }
        }

        return found;
    }

    /**
     * 从全限定名解析所属域。
     *
     * <p>只有已迁入域的代码才有「域」；仍在 {@code service} 根 / {@code model} / 顶层 {@code mapper}
     * 等旧位置的代码返回 {@code null}，它们作为「未归属代码」仍受约束：
     * 可以引用任何域的门面，但禁止直连他域的 mapper / impl。</p>
     */
    private String domainOf(String qualifiedName) {
        if (qualifiedName == null || !qualifiedName.startsWith(PKG)) {
            return null;
        }
        String rest = qualifiedName.substring(PKG.length());
        int dot = rest.indexOf('.');
        String first = dot < 0 ? rest : rest.substring(0, dot);
        return DOMAINS.contains(first) ? first : null;
    }

    private List<SourceFile> loadSources() throws IOException {
        if (!Files.isDirectory(SOURCE_ROOT)) {
            throw new IllegalStateException("找不到源码目录：" + SOURCE_ROOT.toAbsolutePath());
        }
        List<SourceFile> result = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(SOURCE_ROOT)) {
            List<Path> javaFiles = stream.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            for (Path path : javaFiles) {
                String content;
                try {
                    content = Files.readString(path, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                Matcher packageMatcher = PACKAGE.matcher(content);
                String pkg = packageMatcher.find() ? packageMatcher.group(1) : "";
                List<ImportRef> imports = new ArrayList<>();
                Matcher importMatcher = IMPORT.matcher(content);
                while (importMatcher.find()) {
                    // 静态导入不参与跨层判断
                    if (importMatcher.group(1) != null) {
                        continue;
                    }
                    imports.add(new ImportRef(importMatcher.group(2), lineOf(content, importMatcher.start())));
                }
                String relative = SOURCE_ROOT.relativize(path).toString().replace('\\', '/');
                result.add(new SourceFile(path, relative, pkg, imports, content));
            }
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return result;
    }

    private Set<String> loadAllowlist() throws IOException {
        Set<String> result = new LinkedHashSet<>();
        if (!Files.isRegularFile(ALLOWLIST)) {
            return result;
        }
        for (String raw : Files.readAllLines(ALLOWLIST, StandardCharsets.UTF_8)) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\|");
            if (parts.length < 2) {
                continue;
            }
            result.add(parts[0].trim() + "|" + parts[1].trim());
        }
        return result;
    }

    private String renderReport(int scanned, int allowlistSize, Map<String, List<Violation>> violations,
                                Map<String, List<Violation>> exempted, boolean strict) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== 模块边界检查报告 ===\n");
        sb.append("模式：").append(strict ? "严格（有未豁免违规即失败）" : "报告（只记录，不失败）").append('\n');
        sb.append("扫描：").append(scanned).append(" 个源文件｜白名单：").append(allowlistSize).append(" 条\n");

        long total = violations.values().stream().mapToLong(List::size).sum();
        sb.append("未豁免违规：").append(total).append(" 处\n\n");

        if (total == 0) {
            sb.append("（无）\n");
        } else {
            violations.forEach((rule, list) -> {
                sb.append(rule).append("：").append(list.size()).append(" 处\n");
                list.forEach(violation -> sb.append(violation.render()).append('\n'));
                sb.append('\n');
            });
        }

        if (!exempted.isEmpty()) {
            sb.append("--- 白名单豁免（待分批清理）---\n");
            long exemptTotal = exempted.values().stream().mapToLong(List::size).sum();
            sb.append("合计：").append(exemptTotal).append(" 处\n");
            exempted.forEach((rule, list) ->
                    sb.append(rule).append("：").append(list.size()).append(" 处\n"));
        }
        return sb.toString();
    }

    private int lineOf(String content, int index) {
        int line = 1;
        int limit = Math.min(index, content.length());
        for (int i = 0; i < limit; i++) {
            if (content.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /** 一条 import（含行号，便于报告直接定位） */
    private record ImportRef(String name, int line) {
    }

    /** 一个待检查的源文件 */
    private record SourceFile(Path path, String relative, String pkg, List<ImportRef> imports, String content) {
    }

    /** 一条违规 */
    private record Violation(String rule, String file, int line, String detail) {

        String key() {
            return rule + "|" + file;
        }

        String render() {
            return "  - " + file + ":" + line + " → " + detail;
        }
    }
}