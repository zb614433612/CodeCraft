package com.example.agentdeepseek.workspace.service.impl;

import com.example.agentdeepseek.workspace.service.CodeIndexService;
import com.example.agentdeepseek.workspace.model.vo.DefinitionVO;
import com.example.agentdeepseek.workspace.model.entity.CodeIndex;
import com.example.agentdeepseek.workspace.support.JavaSourceIndexer;
import com.example.agentdeepseek.util.FileEncodingDetector;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 代码跳转索引服务 —— Ctrl + 左键点符号时提供定义位置。
 *
 * <p><b>设计（对标 IDEA 的 Stub Index）</b>：</p>
 * <ol>
 *   <li>首次跳转时解析项目里所有 {@code .java}，用 javac 语法树抽出
 *       「类型 / 方法 / implements 关系」，写成 {@code <root>/.codecraft/code-index.json}；</li>
 *   <li>后续跳转直接查内存倒排表，**不遍历目录、不读源码**；</li>
 *   <li>文件 mtime/size 变了只重解析那几个文件，其余复用；</li>
 *   <li>「是不是项目内符号」由索引本身回答 —— 索引里没有就是外部类型（JDK/三方库），
 *       直接返回空，不会再去扫描撞到同名巧合。</li>
 * </ol>
 *
 * <p>这一层替代了此前的「正则扫全项目」实现：那版既慢（每次读几千个文件），
 * 又会把 {@code toList(} 误判成「定义了 List 方法」。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CodeIndexServiceImpl implements CodeIndexService {

    /** 索引文件放在项目根的 .codecraft 下（该目录已用于任务台账，不污染源码树） */
    private static final String INDEX_DIR = ".codecraft";
    private static final String INDEX_FILE = "code-index.json";

    /** 索引文件数上限：再大的项目就只索引前 N 个，避免首次构建把用户卡住 */
    private static final int MAX_FILES = 8000;

    /** 单文件上限：超过多半是生成代码，跳过 */
    private static final long MAX_FILE_BYTES = 1024L * 1024;

    /**
     * 同一份索引的校验周期：这段时间内不再做磁盘校验。
     *
     * <p>校验本身要 walk 一遍项目（几百上千次 stat），放在点击路径上就是实打实的延迟。
     * 60 秒的代价是「刚改的文件最多一分钟内可能返回旧行号」，换来每次点击只查内存表。</p>
     */
    private static final long REVALIDATE_INTERVAL_MS = 60_000L;

    private static final Set<String> EXCLUDED_NAMES = Set.of(
            ".git", "node_modules", "target", ".mvn", "dist", "build", "out",
            ".idea", ".vscode", ".gradle", "bin");

    private final JavaSourceIndexer indexer;
    private final ObjectMapper objectMapper;

    /** root 绝对路径 → 索引条目（含上次校验时间） */
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    private static class Entry {
        private CodeIndex index;
        private long lastCheck;
    }

    /** 当前文件的 import 信息，用于把简单名解析成全限定名 */
    private static class Imports {
        private static final Imports EMPTY = new Imports();
        private final Map<String, String> exact = new HashMap<>();
        private final List<String> wildcards = new ArrayList<>();

        private String resolve(String simpleName) {
            return exact.get(simpleName);
        }

        private boolean matchesWildcard(String fqn) {
            for (String prefix : wildcards) {
                if (fqn.startsWith(prefix + ".")) {
                    return true;
                }
            }
            return false;
        }
    }

    // ==================== 对外入口 ====================

    /**
     * 定位符号定义。
     *
     * @param rootPath    项目根目录
     * @param currentFile 当前文件绝对路径（可为空）
     * @param symbol      被点击的标识符
     * @param clickLine   点击所在行号（1 起；0 表示未知）
     * @param limit       返回条数上限
     * @return 按 score 降序的候选；JDK/三方库符号返回空列表
     */
    public List<DefinitionVO> search(String rootPath, String currentFile, String symbol,
                                     int clickLine, int limit) {
        if (symbol == null || symbol.isBlank()) {
            return List.of();
        }
        String sym = symbol.trim();
        // 只接受合法标识符：避免把用户点到的括号、引号拼进正则
        if (!sym.matches("[A-Za-z_$][A-Za-z0-9_$]{0,127}")) {
            return List.of();
        }
        int max = Math.max(1, Math.min(limit <= 0 ? 10 : limit, 50));

        Path rootDir = normalizeRoot(rootPath);
        if (rootDir == null) {
            return List.of();
        }
        long start = System.currentTimeMillis();

        CodeIndex index = indexOf(rootDir);
        String currentRel = relativize(rootDir, currentFile);
        // 当前文件只读一次：import 解析、包名回退、接收者推导全用这一份内容
        List<String> currentLines = currentRel == null ? null : readLines(rootDir.resolve(currentRel));
        Imports imports = currentLines == null ? Imports.EMPTY : parseImports(currentLines);

        List<DefinitionVO> result = Character.isUpperCase(sym.charAt(0))
                // ① 类型名：查索引里的类型表
                ? searchType(index, rootDir, currentRel, imports, sym, max)
                // ② 方法名：先接收者推导，再按名字兜底
                : searchMethod(index, rootDir, currentRel, currentLines, imports, sym, clickLine, max);

        if (log.isDebugEnabled()) {
            log.debug("符号定位 {} → {} 条, {} ms", sym, result.size(), System.currentTimeMillis() - start);
        }
        return result;
    }

    /** 方法名查询：接收者推导优先，按名字兜底 */
    private List<DefinitionVO> searchMethod(CodeIndex index, Path rootDir, String currentRel,
                                            List<String> currentLines, Imports imports,
                                            String sym, int clickLine, int max) {
        if (currentLines != null) {
            CodeIndex.MethodSymbol resolved =
                    resolveMethodByReceiver(index, currentRel, currentLines, imports, sym, clickLine);
            if (resolved != null) {
                return List.of(toVO(rootDir, resolved, currentRel, 300));
            }
        }
        // 兜底：按方法名在所有方法里找（同文件 > 同包 > 其他）
        List<DefinitionVO> hits = new ArrayList<>();
        for (CodeIndex.MethodSymbol method : index.methodsNamed(sym)) {
            hits.add(toVO(rootDir, method, currentRel, 100));
        }
        hits.sort(Comparator.comparingInt(DefinitionVO::getScore).reversed()
                .thenComparing(DefinitionVO::getPath));
        return hits.stream().limit(max).toList();
    }

    /**
     * 项目内可跳转的符号清单（类型名 + 方法名）。
     *
     * <p>前端按住 Ctrl 时用它决定「给哪些词画下划线」：不在清单里的
     * （{@code String} / {@code List} 这类 JDK 类型、三方库类型）没有项目内定义，画线只会误导。</p>
     *
     * <p><b>这里刻意不按「当前文件」过滤</b>：同一个名字可能既是某个文件的声明，
     * 又是别的文件的调用（{@code LogController.getAvailableDates} 与
     * {@code logService.getAvailableDates()}）。按名字删会把调用处一起误伤。
     * 「声明处不画线」交给前端按语法位置判断（CodeMirror 的 definition 节点）。</p>
     */
    public Map<String, List<String>> symbols(String rootPath) {
        Path rootDir = normalizeRoot(rootPath);
        if (rootDir == null) {
            return Map.of("types", List.of(), "methods", List.of());
        }
        CodeIndex index = indexOf(rootDir);
        return Map.of(
                "types", new ArrayList<>(index.typeNames()),
                "methods", new ArrayList<>(index.methodNames()));
    }

    /** 取（必要时构建/增量更新）某个项目的索引 */
    public CodeIndex indexOf(Path rootDir) {
        String key = keyOf(rootDir);
        long now = System.currentTimeMillis();
        Entry cached = cache.get(key);
        if (cached != null && now - cached.lastCheck < REVALIDATE_INTERVAL_MS) {
            return cached.index;
        }
        synchronized (this) {
            cached = cache.get(key);
            if (cached != null && System.currentTimeMillis() - cached.lastCheck < REVALIDATE_INTERVAL_MS) {
                return cached.index;
            }
            CodeIndex index = loadOrBuild(rootDir, cached == null ? null : cached.index);
            Entry entry = new Entry();
            entry.index = index;
            entry.lastCheck = System.currentTimeMillis();
            cache.put(key, entry);
            return index;
        }
    }

    /** 强制重建索引（文件大幅变动或排查问题时用） */
    public void invalidate(String rootPath) {
        Path rootDir = normalizeRoot(rootPath);
        if (rootDir != null) {
            cache.remove(keyOf(rootDir));
        }
    }

    /**
     * 应用启动后异步预热索引。
     *
     * <p>「第一次 Ctrl+点击要等 2~3 秒」几乎全部来自这里：索引没建好时要现场解析整个项目。
     * 放到启动后异步跑，用户开始写代码的这会儿索引已经就绪，第一次点击就是查表。</p>
     *
     * <p>用 {@code CompletableFuture} 而不是 {@code @Async}：不想为了一个预热
     * 去开 @EnableAsync 影响全局代理行为。失败也不影响使用（第一次点击会同步构建）。</p>
     */
    @EventListener(ApplicationReadyEvent.class)
    public void warmUp() {
        CompletableFuture.runAsync(() -> {
            try {
                Path rootDir = normalizeRoot(ProjectRootContext.get());
                if (rootDir == null) {
                    return;
                }
                long start = System.currentTimeMillis();
                CodeIndex index = indexOf(rootDir);
                log.info("代码索引预热完成: {} 个文件, {} ms", index.fileCount(),
                        System.currentTimeMillis() - start);
            } catch (Exception e) {
                log.debug("代码索引预热失败（不影响正常使用）: {}", e.getMessage());
            }
        });
    }

    // ==================== 类型查找 ====================

    private List<DefinitionVO> searchType(CodeIndex index, Path rootDir, String currentRel,
                                          Imports imports, String simpleName, int max) {
        List<CodeIndex.TypeSymbol> candidates = index.typesNamed(simpleName);
        if (candidates.isEmpty()) {
            /*
             * 索引里没有 = 项目里没有这个类型的源码（JDK / 三方库）。
             * 这是「点 List / Long 跳到随机文件」的根本解法：
             * 不靠名单、不靠 import 前缀猜，直接由索引给出确定答案。
             */
            return List.of();
        }
        CodeIndex.TypeSymbol primary = pickType(candidates, imports, simpleName);
        List<DefinitionVO> result = new ArrayList<>();
        result.add(toVO(rootDir, primary, currentRel, 240));

        // 接口：把实现类也带上（前端第一次落接口、已在接口里再点落实现）
        if ("interface".equals(primary.getKind())) {
            for (CodeIndex.TypeSymbol impl : index.implementationsOf(primary.getSimpleName())) {
                if (impl.getFqn() != null && !impl.getFqn().equals(primary.getFqn())) {
                    result.add(toVO(rootDir, impl, currentRel, 90));
                }
                if (result.size() >= max) {
                    break;
                }
            }
        }
        return result;
    }

    /** 多个同名类型时用 import 消歧；消歧不成就取第一个 */
    private CodeIndex.TypeSymbol pickType(List<CodeIndex.TypeSymbol> candidates, Imports imports,
                                          String simpleName) {
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        String expected = imports.resolve(simpleName);
        if (expected != null) {
            for (CodeIndex.TypeSymbol t : candidates) {
                if (expected.equals(t.getFqn())) {
                    return t;
                }
            }
        }
        for (CodeIndex.TypeSymbol t : candidates) {
            if (t.getFqn() != null && imports.matchesWildcard(t.getFqn())) {
                return t;
            }
        }
        return candidates.get(0);
    }

    // ==================== 方法查找 ====================

    /**
     * 从调用点的接收者变量反推方法所属类型：{@code agentConfigService.update()} → AgentConfigService。
     *
     * @param clickLine 点击行（1 起；0 表示未知，退回全文第一个调用点）
     */
    private CodeIndex.MethodSymbol resolveMethodByReceiver(CodeIndex index, String currentRel,
                                                           List<String> lines, Imports imports,
                                                           String methodName, int clickLine) {
        // 1) 找 `receiver.method(` 的接收者
        Pattern call = Pattern.compile(
                "\\b([A-Za-z_$][\\w$]*)\\s*\\.\\s*" + Pattern.quote(methodName) + "\\s*\\(");
        String receiver = null;
        if (clickLine > 0 && clickLine <= lines.size()) {
            Matcher m = call.matcher(lines.get(clickLine - 1));
            if (m.find()) {
                receiver = m.group(1);
            }
        }
        if (receiver == null) {
            for (String text : lines) {
                Matcher m = call.matcher(text);
                if (m.find()) {
                    receiver = m.group(1);
                    break;
                }
            }
        }
        if (receiver == null || "this".equals(receiver) || "super".equals(receiver)) {
            return null;
        }

        // 2) 接收者的声明类型：private AgentConfigService agentConfigService;
        Pattern decl = Pattern.compile(
                "\\b([A-Z][\\w$]*)\\s+" + Pattern.quote(receiver) + "\\s*[;=,)]");
        String typeName = null;
        for (String text : lines) {
            Matcher m = decl.matcher(text);
            if (m.find()) {
                typeName = m.group(1);
                break;
            }
        }
        if (typeName == null) {
            return null;
        }

        // 3) 简单名 → 全限定名（import 优先，否则按同包）
        String fqn = imports.resolve(typeName);
        if (fqn == null) {
            String pkg = parsePackage(lines);
            fqn = pkg.isEmpty() ? typeName : pkg + "." + typeName;
        }

        // 4) 先查该类型自身，再查它的实现类（接口方法实现在 impl 里）
        List<CodeIndex.MethodSymbol> own = index.methodsOf(fqn, methodName);
        if (!own.isEmpty()) {
            // 接口里的抽象声明不是终点：优先给「有方法体」的那个
            for (CodeIndex.MethodSymbol m : own) {
                if (!m.isAbstractMethod()) {
                    return m;
                }
            }
            for (CodeIndex.TypeSymbol impl : index.implementationsOf(typeName)) {
                List<CodeIndex.MethodSymbol> implMethods = index.methodsOf(impl.getFqn(), methodName);
                for (CodeIndex.MethodSymbol m : implMethods) {
                    if (!m.isAbstractMethod()) {
                        return m;
                    }
                }
            }
            return own.get(0);
        }
        for (CodeIndex.TypeSymbol impl : index.implementationsOf(typeName)) {
            List<CodeIndex.MethodSymbol> implMethods = index.methodsOf(impl.getFqn(), methodName);
            if (!implMethods.isEmpty()) {
                return implMethods.get(0);
            }
        }
        return null;
    }

    // ==================== 索引构建 / 持久化 ====================

    private CodeIndex loadOrBuild(Path rootDir, CodeIndex previous) {
        CodeIndex index = previous != null ? previous : readCache(rootDir);
        if (index == null) {
            index = buildFull(rootDir);
        } else {
            refreshChanged(rootDir, index);
        }
        index.rebuildInverted();
        return index;
    }

    private CodeIndex buildFull(Path rootDir) {
        long start = System.currentTimeMillis();
        CodeIndex index = new CodeIndex();
        index.setRoot(keyOf(rootDir));
        index.setBuiltAt(start);

        List<Path> javaFiles = collectJavaFiles(rootDir);
        Map<String, CodeIndex.FileSymbols> parsed = indexer.parse(rootDir, javaFiles);
        index.getSymbols().putAll(parsed);
        for (Path file : javaFiles) {
            String rel = relativize(rootDir, file.toString());
            if (rel != null) {
                index.getFiles().put(rel, stampOf(file));
            }
        }
        index.rebuildInverted();
        writeCache(rootDir, index);
        log.info("代码索引构建完成: {} 个文件（成功解析 {}），耗时 {} ms",
                javaFiles.size(), parsed.size(), System.currentTimeMillis() - start);
        return index;
    }

    /** 增量：只重解析 mtime/size 变化的文件，并剔除已删除的文件 */
    private void refreshChanged(Path rootDir, CodeIndex index) {
        List<Path> current = collectJavaFiles(rootDir);
        Set<String> currentRel = new LinkedHashSet<>();
        List<Path> changed = new ArrayList<>();

        for (Path file : current) {
            String rel = relativize(rootDir, file.toString());
            if (rel == null) {
                continue;
            }
            currentRel.add(rel);
            CodeIndex.FileStamp old = index.getFiles().get(rel);
            CodeIndex.FileStamp now = stampOf(file);
            if (old == null || old.getMtime() != now.getMtime() || old.getSize() != now.getSize()) {
                changed.add(file);
                index.getFiles().put(rel, now);
            }
        }
        // 已删除的文件：元数据和符号都要清掉，否则会跳到不存在的路径
        index.getFiles().keySet().retainAll(currentRel);
        index.getSymbols().keySet().retainAll(currentRel);

        if (!changed.isEmpty()) {
            Map<String, CodeIndex.FileSymbols> parsed = indexer.parse(rootDir, changed);
            index.getSymbols().putAll(parsed);
            writeCache(rootDir, index);
            log.info("代码索引增量更新: {} 个文件", changed.size());
        }
    }

    private CodeIndex readCache(Path rootDir) {
        Path file = rootDir.resolve(INDEX_DIR).resolve(INDEX_FILE);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            CodeIndex index = objectMapper.readValue(file.toFile(), CodeIndex.class);
            if (index == null || index.getVersion() != CodeIndex.VERSION
                    || !keyOf(rootDir).equals(index.getRoot())) {
                // 格式升级或换了项目目录：缓存不可用，重建
                return null;
            }
            return index;
        } catch (IOException e) {
            log.debug("索引缓存读取失败（将重建）: {}", e.getMessage());
            return null;
        }
    }

    private void writeCache(Path rootDir, CodeIndex index) {
        try {
            Path dir = rootDir.resolve(INDEX_DIR);
            if (!Files.isDirectory(dir)) {
                Files.createDirectories(dir);
            }
            index.setBuiltAt(System.currentTimeMillis());
            objectMapper.writeValue(dir.resolve(INDEX_FILE).toFile(), index);
        } catch (IOException e) {
            // 写不进去不影响本次会话的跳转（内存里已经有了），下次启动重建即可
            log.debug("索引缓存写入失败: {}", e.getMessage());
        }
    }

    /** 收集项目内待索引的 .java 文件 */
    private List<Path> collectJavaFiles(Path rootDir) {
        List<Path> result = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(rootDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".java"))
                    .filter(p -> !isExcluded(rootDir, p))
                    .filter(this::isSmallEnough)
                    .limit(MAX_FILES)
                    .forEach(result::add);
        } catch (IOException e) {
            log.warn("扫描 Java 文件失败: {}", e.getMessage());
        }
        return result;
    }

    private boolean isExcluded(Path rootDir, Path file) {
        Path rel = rootDir.relativize(file);
        for (Path part : rel) {
            if (EXCLUDED_NAMES.contains(part.toString())) {
                return true;
            }
        }
        return false;
    }

    private boolean isSmallEnough(Path file) {
        try {
            return Files.size(file) <= MAX_FILE_BYTES;
        } catch (IOException e) {
            return false;
        }
    }

    private CodeIndex.FileStamp stampOf(Path file) {
        CodeIndex.FileStamp stamp = new CodeIndex.FileStamp();
        try {
            stamp.setMtime(Files.getLastModifiedTime(file).toMillis());
            stamp.setSize(Files.size(file));
        } catch (IOException e) {
            stamp.setMtime(0);
            stamp.setSize(0);
        }
        return stamp;
    }

    // ==================== 工具方法 ====================

    private Path normalizeRoot(String rootPath) {
        String root = (rootPath == null || rootPath.isBlank())
                ? System.getProperty("user.dir")
                : rootPath;
        root = root.replace('\\', '/');
        if (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        Path path;
        try {
            path = Paths.get(root);
        } catch (RuntimeException e) {
            return null;
        }
        return Files.isDirectory(path) ? path : null;
    }

    private String keyOf(Path rootDir) {
        return rootDir.toAbsolutePath().toString().replace('\\', '/');
    }

    private String relativize(Path rootDir, String absolute) {
        if (absolute == null || absolute.isBlank()) {
            return null;
        }
        try {
            Path path = Paths.get(absolute.replace('\\', '/'));
            if (!path.startsWith(rootDir)) {
                return null;
            }
            return rootDir.relativize(path).toString().replace('\\', '/');
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 从已读入的行里取 package 声明；没有返回空串 */
    private String parsePackage(List<String> lines) {
        if (lines == null) {
            return "";
        }
        Pattern pkg = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;");
        for (String line : lines) {
            Matcher m = pkg.matcher(line);
            if (m.find()) {
                return m.group(1);
            }
            // package 语句一定在文件开头；遇到第一行实质代码就不用再找了
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("//") && !trimmed.startsWith("*")
                    && !trimmed.startsWith("/*") && !trimmed.startsWith("@")) {
                break;
            }
        }
        return "";
    }

    /** 从已读入的行里解析 import（精确导入映射简单名 → 全限定名，通配单独收集） */
    private Imports parseImports(List<String> lines) {
        Imports imports = new Imports();
        if (lines == null) {
            return imports;
        }
        Pattern exact = Pattern.compile("^import\\s+([\\w$.]+)\\s*;");
        Pattern wildcard = Pattern.compile("^import\\s+([\\w$.]+)\\.\\*\\s*;");
        for (String raw : lines) {
            String text = raw.trim();
            if (!text.startsWith("import ")) {
                continue;
            }
            if (text.startsWith("import static ")) {
                continue;
            }
            Matcher wm = wildcard.matcher(text);
            if (wm.matches()) {
                imports.wildcards.add(wm.group(1));
                continue;
            }
            Matcher em = exact.matcher(text);
            if (em.matches()) {
                String fqn = em.group(1);
                int dot = fqn.lastIndexOf('.');
                if (dot > 0) {
                    imports.exact.put(fqn.substring(dot + 1), fqn);
                }
            }
        }
        return imports;
    }

    /** 自动识别编码读行（GBK 文件用 UTF-8 硬解会抛异常）；失败返回 null */
    private List<String> readLines(Path file) {
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > MAX_FILE_BYTES) {
                return null;
            }
            String content = FileEncodingDetector.readString(file);
            return List.of(content.split("\r?\n", -1));
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== VO 转换 ====================

    private DefinitionVO toVO(Path rootDir, CodeIndex.TypeSymbol type, String currentRel, int baseScore) {
        DefinitionVO vo = base(rootDir, type.getFile(), type.getLine(), type.getKind(),
                type.getSimpleName(), baseScore + proximityScore(currentRel, type.getFile()));
        vo.setSignature("public " + type.getKind() + " " + type.getSimpleName());
        return vo;
    }

    private DefinitionVO toVO(Path rootDir, CodeIndex.MethodSymbol method, String currentRel, int baseScore) {
        DefinitionVO vo = base(rootDir, method.getFile(), method.getLine(), "method",
                method.getOwner(), baseScore + proximityScore(currentRel, method.getFile()));
        vo.setSignature(method.getSignature());
        return vo;
    }

    /**
     * 就近优先打分：同文件 +200、同目录 +40、其他 +0。
     *
     * <p>方法名满项目重名是常态（{@code list} / {@code get} / {@code save} / {@code create}
     * 一个项目里能有几十个），没有这一层时排序退化成按路径字母序，
     * 点自己 Controller 的 {@code list} 可能跳到别的模块去 —— 用户看到的「跳转位置错误」就是这个。</p>
     */
    private int proximityScore(String currentRel, String targetRel) {
        if (currentRel == null || targetRel == null) {
            return 0;
        }
        if (currentRel.equals(targetRel)) {
            return 200;
        }
        int a = currentRel.lastIndexOf('/');
        int b = targetRel.lastIndexOf('/');
        if (a > 0 && b > 0 && currentRel.substring(0, a).equals(targetRel.substring(0, b))) {
            return 40;
        }
        return 0;
    }

    private DefinitionVO base(Path rootDir, String rel, int line, String kind,
                              String container, int baseScore) {
        DefinitionVO vo = new DefinitionVO();
        vo.setRelativePath(rel);
        vo.setPath(rel == null ? null : rootDir.resolve(rel).toAbsolutePath().toString().replace('\\', '/'));
        vo.setLine(line);
        vo.setKind(kind);
        vo.setContainer(container);
        vo.setScore(baseScore);
        return vo;
    }
}
