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
 * <p>把「分层单向 / 跨域只走门面 / 依赖矩阵 / 平台基础不依赖业务域 / 实现类进 impl 子包 / SQL 必须外置」
 * 变成可执行的检查，避免结构随着新代码逐步退化。</p>
 *
 * <p><b>默认严格（批次 13 收官后已挂进构建）</b>：早年为了不在存量欠账上全红、避免团队
 * 到处加豁免，守卫先以报告模式上线；批次 13 完成后豁免清单已清零，自本批起
 * {@code mvn test} 默认按严格模式执行（有未豁免违规即失败，pom 里 property
 * {@code module.boundary.strict} 默认 {@code true}）。确需排查时可
 * {@code -Dmodule.boundary.strict=false} 临时回退到报告模式（仅打印不失败）。</p>
 *
 * <p><b>批次 19 新增</b>：</p>
 * <ul>
 *   <li><b>R6 矩阵守卫</b>：直接解析 {@code docs/MODULE_BOUNDARIES.md} 第 2 节的依赖矩阵
 *       （文档即唯一依据，不再另存一份 Java 矩阵），矩阵未登记 / 标 {@code —} 的跨域依赖即违规；</li>
 *   <li><b>平台基础检查</b>：{@code common/config/util/filter} 作为 {@code platform} 行参与矩阵校验，
 *       它们依赖任何业务域都会被拦下（对应「平台基础不依赖业务域」硬约束）；</li>
 *   <li><b>R2 补齐 support / controller</b>：原 R2 只查他域 {@code mapper} / {@code service.impl}，
 *       本批补齐 AGENTS 第 7 节同样禁止的他域 {@code support} / {@code controller}。</li>
 * </ul>
 *
 * <p><b>白名单</b>：{@link ModuleBoundaryAllowlist}，每条包含「规则码 / 文件路径 / 原因 / 计划移除批次」。
 * 每批重构完成后必须清掉该域条目，不允许长期豁免。</p>
 *
 * <p><b>为什么不用 ArchUnit</b>：本测试只用 JDK 自带 API 扫源码，零新增依赖；
 * 且项目 {@code AGENTS.md} 明确「不允许引入与现有能力重复的新库」。</p>
 */
class ModuleBoundaryTest {

    /** 源码根目录（surefire 的工作目录是项目根） */
    private static final Path SOURCE_ROOT = Paths.get("src", "main", "java");
    /** 依赖矩阵文档（矩阵唯一依据） */
    private static final Path MATRIX_DOC = Paths.get("docs", "MODULE_BOUNDARIES.md");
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
    private static final String R2_SUPPORT = "R2-跨域禁引他域支持类";
    private static final String R2_CONTROLLER = "R2-跨域禁引他域控制器";
    private static final String R6_MATRIX = "R6-跨域依赖不在矩阵内";

    /** 已知业务域（用于从包名解析所属域；新增域时必须同步这里，否则规则对它是空转） */
    private static final Set<String> DOMAINS = Set.of(
            "chat", "conversation", "agent", "llm", "cost", "tool",
            "workspace", "git", "asset", "datasource", "knowledge", "ops", "p2p");

    /** 平台基础包（不依赖业务域，参与矩阵 platform 行校验） */
    private static final Set<String> PLATFORM = Set.of("common", "config", "util", "filter");

    @Test
    @DisplayName("模块边界守卫：分层规则 + 依赖矩阵 + 实现分包 + SQL 外置（严格模式，有违规即失败）")
    void checkModuleBoundaries() throws IOException {
        List<SourceFile> sources = loadSources();
        Set<String> allowlist = loadAllowlist();
        DependencyMatrix matrix = loadDependencyMatrix();

        Map<String, List<Violation>> violations = new LinkedHashMap<>();
        Map<String, List<Violation>> exempted = new LinkedHashMap<>();

        for (SourceFile source : sources) {
            for (Violation violation : check(source, matrix)) {
                if (allowlist.contains(violation.key())) {
                    exempted.computeIfAbsent(violation.rule(), key -> new ArrayList<>()).add(violation);
                } else {
                    violations.computeIfAbsent(violation.rule(), key -> new ArrayList<>()).add(violation);
                }
            }
        }

        // 批次 13 白名单清零后默认严格：mvn test 有未豁免违规即失败（-Dmodule.boundary.strict=false 可临时回报告模式）
        boolean strict = Boolean.parseBoolean(System.getProperty("module.boundary.strict", "true"));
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
     */
    private List<Violation> check(SourceFile source, DependencyMatrix matrix) {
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

        // R2 / R6：跨域只走门面 + 依赖矩阵（platform 行同样参与）
        String ownDomain = domainOf(source.pkg());
        String ownRow = ownDomain != null ? ownDomain : platformOf(source.pkg());
        for (ImportRef ref : source.imports()) {
            String targetDomain = domainOf(ref.name());
            if (targetDomain == null || targetDomain.equals(ownDomain)) {
                continue;
            }
            if (ownRow != null && !matrix.allows(ownRow, targetDomain)) {
                found.add(new Violation(R6_MATRIX, source.relative(), ref.line(),
                        "依赖未在 docs/MODULE_BOUNDARIES.md 矩阵登记：" + ownRow + " → " + targetDomain
                                + "（" + ref.name() + "）"));
            }
            String targetPrefix = PKG + targetDomain + ".";
            if (ref.name().startsWith(targetPrefix + "mapper.")) {
                found.add(new Violation(R2_MAPPER, source.relative(), ref.line(),
                        "跨域引用 " + targetDomain + " 域的数据访问层：" + ref.name()));
            }
            if (ref.name().startsWith(targetPrefix + "service.impl.")) {
                found.add(new Violation(R2_IMPL, source.relative(), ref.line(),
                        "跨域引用 " + targetDomain + " 域的实现类：" + ref.name()));
            }
            if (ref.name().startsWith(targetPrefix + "support.")) {
                found.add(new Violation(R2_SUPPORT, source.relative(), ref.line(),
                        "跨域引用 " + targetDomain + " 域的支持类：" + ref.name()));
            }
            if (ref.name().startsWith(targetPrefix + "controller.")) {
                found.add(new Violation(R2_CONTROLLER, source.relative(), ref.line(),
                        "跨域引用 " + targetDomain + " 域的控制器：" + ref.name()));
            }
        }

        return found;
    }

    /**
     * 从全限定名解析所属业务域。
     */
    private String domainOf(String qualifiedName) {
        String first = firstSegmentAfterRoot(qualifiedName);
        return first != null && DOMAINS.contains(first) ? first : null;
    }

    /** 平台基础包归属（common/config/util/filter → platform 行） */
    private String platformOf(String pkg) {
        String first = firstSegmentAfterRoot(pkg);
        return first != null && PLATFORM.contains(first) ? "platform" : null;
    }

    private String firstSegmentAfterRoot(String qualifiedName) {
        if (qualifiedName == null || !qualifiedName.startsWith(PKG)) {
            return null;
        }
        String rest = qualifiedName.substring(PKG.length());
        int dot = rest.indexOf('.');
        return dot < 0 ? rest : rest.substring(0, dot);
    }

    /**
     * 解析 {@code docs/MODULE_BOUNDARIES.md} 第 2 节依赖矩阵。
     *
     * <p>文档是依赖允许关系的唯一依据：这里不维护第二份 Java 矩阵，避免文档与守卫漂移。
     * 解析失败 / 缺行 / 缺列时直接抛异常让测试失败，不静默放过。</p>
     */
    private DependencyMatrix loadDependencyMatrix() throws IOException {
        if (!Files.isRegularFile(MATRIX_DOC)) {
            throw new IllegalStateException("找不到依赖矩阵文档：" + MATRIX_DOC.toAbsolutePath());
        }
        List<String> headerColumns = null;
        Map<String, Set<String>> allowed = new LinkedHashMap<>();
        for (String rawLine : Files.readAllLines(MATRIX_DOC, StandardCharsets.UTF_8)) {
            String line = rawLine.trim();
            if (!line.startsWith("|")) {
                continue;
            }
            String[] parts = line.split("\\|");
            if (parts.length < 3) {
                continue;
            }
            List<String> cells = new ArrayList<>();
            for (int i = 1; i < parts.length - 1; i++) {
                cells.add(parts[i].trim());
            }
            if (cells.size() < 2) {
                continue;
            }
            String first = normalizeDomainToken(cells.get(0));
            if (cells.get(0).contains("调用方")) {
                headerColumns = new ArrayList<>();
                for (int i = 1; i < cells.size(); i++) {
                    headerColumns.add(normalizeDomainToken(cells.get(i)));
                }
                continue;
            }
            if (headerColumns == null) {
                continue;
            }
            if (!DOMAINS.contains(first) && !"platform".equals(first)) {
                continue;
            }
            Set<String> targets = new LinkedHashSet<>();
            for (int i = 1; i < cells.size() && i - 1 < headerColumns.size(); i++) {
                if (cells.get(i).contains("✓")) {
                    targets.add(headerColumns.get(i - 1));
                }
            }
            allowed.put(first, targets);
        }
        if (headerColumns == null) {
            throw new IllegalStateException("MODULE_BOUNDARIES.md 依赖矩阵解析失败：未找到表头");
        }
        for (String domain : DOMAINS) {
            if (!allowed.containsKey(domain)) {
                throw new IllegalStateException("依赖矩阵缺少调用方行：" + domain);
            }
            if (!headerColumns.contains(domain)) {
                throw new IllegalStateException("依赖矩阵缺少被调方列：" + domain);
            }
        }
        if (!allowed.containsKey("platform")) {
            throw new IllegalStateException("依赖矩阵缺少 platform 行");
        }
        return new DependencyMatrix(allowed);
    }

    /** 矩阵单元格里的域简写归一（conv → conversation；去掉 Markdown 加粗星号） */
    private String normalizeDomainToken(String token) {
        String t = token.replace("*", "").trim();
        return "conv".equals(t) ? "conversation" : t;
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

    private Set<String> loadAllowlist() {
        Set<String> result = new LinkedHashSet<>();
        for (ModuleBoundaryAllowlist.Entry entry : ModuleBoundaryAllowlist.ENTRIES) {
            result.add(entry.key());
        }
        return result;
    }

    private String renderReport(int scanned, int allowlistSize, Map<String, List<Violation>> violations,
                                Map<String, List<Violation>> exempted, boolean strict) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== 模块边界检查报告 ===\n");
        sb.append("模式：").append(strict ? "严格（有未豁免违规即失败）" : "报告（只记录，不失败）").append('\n');
        sb.append("扫描：").append(scanned).append(" 个源文件｜白名单：").append(allowlistSize)
                .append(" 条｜矩阵：").append(MATRIX_DOC).append('\n');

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

    /** 依赖矩阵（行 → 允许的被调域集合） */
    private record DependencyMatrix(Map<String, Set<String>> allowed) {

        boolean allows(String from, String to) {
            Set<String> targets = allowed.get(from);
            return targets != null && targets.contains(to);
        }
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
