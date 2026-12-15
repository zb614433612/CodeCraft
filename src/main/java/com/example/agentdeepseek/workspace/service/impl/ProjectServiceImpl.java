package com.example.agentdeepseek.workspace.service.impl;

import com.example.agentdeepseek.workspace.model.dto.FileInspectDto;
import com.example.agentdeepseek.workspace.model.dto.FileStatDto;
import com.example.agentdeepseek.workspace.model.vo.DefinitionVO;
import com.example.agentdeepseek.workspace.model.vo.DirectoryEntry;
import com.example.agentdeepseek.workspace.model.vo.ProjectTreeNode;
import com.example.agentdeepseek.workspace.model.vo.TextMatchVO;
import com.example.agentdeepseek.workspace.service.ProjectService;
import com.example.agentdeepseek.workspace.service.CodeIndexService;
import com.example.agentdeepseek.tool.impl.readfile.FileReadEngine;
import com.example.agentdeepseek.util.FileEncodingDetector;
import com.example.agentdeepseek.util.ProjectRootContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 项目文件树服务实现
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectServiceImpl implements ProjectService {

    /** 代码跳转索引（javac 语法树 + 倒排表），跳转逻辑全部委托给它 */
    private final CodeIndexService codeIndexService;

    /** 需要跳过的目录/文件名（大小写不敏感）：搜索 / 路径解析 / 深递归树用，包含构建产物 */
    private static final Set<String> EXCLUDED_NAMES = Set.of(
        ".git", "node_modules", "target", ".mvn", "dist",
        "build", ".idea", ".vscode", ".settings", ".classpath",
        ".project", ".DS_Store", "Thumbs.db"
    );

    /**
     * 「逐层浏览」场景（文件树、目录选择器）的排除名单：只挡纯干扰项，<b>放行构建产物目录</b>。
     *
     * <p>为什么不沿用 {@link #EXCLUDED_NAMES}：用户经常需要看 target 里的 jar / class、
     * dist 里的产物来确认构建结果，一律隐藏等于「文件树里永远找不到刚打出来的包」。
     * 而这两个场景都是<b>懒加载</b>（点开一个目录才读一层），放行它们没有遍历代价；
     * 搜索 / 路径解析 / 深度建树（{@link #getProjectTree}）仍然用上面那份全量名单，
     * 那里要是把 target 扫进去，一个大项目就是几千个文件。</p>
     */
    private static final Set<String> BROWSE_EXCLUDED_NAMES = Set.of(
        ".git", "node_modules", ".mvn", ".idea", ".vscode", ".settings", ".classpath",
        ".project", ".DS_Store", "Thumbs.db"
    );

    /** 需要跳过的路径前缀 */
    private static final List<String> EXCLUDED_PREFIXES = List.of(
        "src/main/resources/static"
    );

    @Override
    public ProjectTreeNode getProjectTree(String rootPath, int depth) {
        if (rootPath == null || rootPath.trim().isEmpty()) {
            rootPath = System.getProperty("user.dir");
        }
        // 标准化路径分隔符
        String root = rootPath.replace('\\', '/');
        if (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        log.debug("扫描项目文件树，根目录: {}, 深度: {}", root, depth);
        return buildNode(new File(root), root, depth, 0);
    }

    /**
     * 递归构建树节点
     */
    private ProjectTreeNode buildNode(File file, String rootPath, int maxDepth, int currentDepth) {
        String relPath = getRelativePath(file, rootPath);
        ProjectTreeNode node = new ProjectTreeNode();
        node.setName(file.getName());
        node.setPath(relPath);
        node.setDirectory(file.isDirectory());

        if (file.isDirectory() && currentDepth < maxDepth) {
            File[] children = file.listFiles();
            if (children != null) {
                // 排序：目录在前，按名称排序
                Arrays.sort(children, (a, b) -> {
                    if (a.isDirectory() != b.isDirectory()) {
                        return a.isDirectory() ? -1 : 1;
                    }
                    return a.getName().compareToIgnoreCase(b.getName());
                });

                List<ProjectTreeNode> childNodes = new ArrayList<>();
                for (File child : children) {
                    if (shouldInclude(child, rootPath)) {
                        childNodes.add(buildNode(child, rootPath, maxDepth, currentDepth + 1));
                    }
                }
                if (!childNodes.isEmpty()) {
                    node.setChildren(childNodes);
                }
            }
        }

        return node;
    }

    /**
     * 判断文件/目录是否应该包含在树中（深递归建树，{@link #getProjectTree} 用）。
     */
    private boolean shouldInclude(File file, String rootPath) {
        return shouldInclude(file, rootPath, EXCLUDED_NAMES);
    }

    /**
     * 判断文件/目录是否应该出现在「逐层浏览」里（文件树 / 目录选择器，懒加载）。
     *
     * <p>与深递归那份的区别只有一条：这里放行 target / dist / build 等构建产物目录。
     * 详见 {@link #BROWSE_EXCLUDED_NAMES} 的注释。</p>
     */
    private boolean shouldIncludeForBrowse(File file, String rootPath) {
        return shouldInclude(file, rootPath, BROWSE_EXCLUDED_NAMES);
    }

    private boolean shouldInclude(File file, String rootPath, Set<String> excludedNames) {
        String name = file.getName();
        // 排除黑名单名称（如 .git、node_modules 等）
        if (excludedNames.contains(name)) {
            return false;
        }
        // 排除黑名单路径前缀
        String relPath = getRelativePath(file, rootPath);
        for (String prefix : EXCLUDED_PREFIXES) {
            if (relPath.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public List<DirectoryEntry> listDrives() {
        File[] roots = File.listRoots();
        List<DirectoryEntry> result = new ArrayList<>();
        for (File root : roots) {
            String path = root.getAbsolutePath().replace('\\', '/');
            String name = path;
            if (path.endsWith("/")) {
                name = "本地磁盘 (" + path + ")";
            }
            result.add(new DirectoryEntry(name, path));
        }
        log.debug("列出系统盘符: {}", result);
        return result;
    }

    @Override
    public List<DirectoryEntry> listChildren(String parentPath, boolean includeFiles) {
        if (parentPath == null || parentPath.isEmpty()) {
            return List.of();
        }
        File parent = new File(parentPath);
        if (!parent.isDirectory()) {
            return List.of();
        }
        File[] files = parent.listFiles();
        if (files == null) {
            return List.of();
        }
        List<DirectoryEntry> result = new ArrayList<>();
        for (File f : files) {
            boolean isDir = f.isDirectory();
            // 目录：始终通过浏览名单过滤（放行 target 等构建产物）
            // 文件：仅在 includeFiles=true 时包含，也通过浏览名单过滤
            if (isDir && shouldIncludeForBrowse(f, parentPath)) {
                String childPath = f.getAbsolutePath().replace('\\', '/');
                result.add(new DirectoryEntry(f.getName(), childPath, true));
            } else if (includeFiles && !isDir && shouldIncludeForBrowse(f, parentPath)) {
                String childPath = f.getAbsolutePath().replace('\\', '/');
                result.add(new DirectoryEntry(f.getName(), childPath, false));
            }
        }
        // 排序：目录在前，再按名称
        result.sort((a, b) -> {
            if (a.isDirectory() != b.isDirectory()) {
                return a.isDirectory() ? -1 : 1;
            }
            return a.getName().compareToIgnoreCase(b.getName());
        });
        log.debug("列出目录子项 {}: {} (includeFiles={})", parentPath, result.size(), includeFiles);
        return result;
    }

    /** 全文搜索：单文件超过这个大小直接跳过（日志 / 压缩产物里搜意义不大且极慢） */
    private static final long MAX_SEARCH_FILE_BYTES = 2L * 1024 * 1024;

    /** 全文搜索跳过的二进制扩展名（读了也只会是乱码） */
    private static final Set<String> BINARY_EXTENSIONS = Set.of(
        ".png", ".jpg", ".jpeg", ".gif", ".bmp", ".ico", ".webp", ".svg",
        ".woff", ".woff2", ".ttf", ".eot", ".otf",
        ".jar", ".zip", ".tar", ".gz", ".7z", ".rar", ".class", ".exe", ".dll", ".so", ".dylib",
        ".pdf", ".mp3", ".mp4", ".mov", ".avi", ".db", ".sqlite", ".lock"
    );

    @Override
    public FileStatDto statFile(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return new FileStatDto(false, 0, 0);
        }
        try {
            Path path = Paths.get(filePath);
            if (!path.isAbsolute()) {
                path = Paths.get(ProjectRootContext.get(), filePath);
            }
            if (!Files.isRegularFile(path)) {
                return new FileStatDto(false, 0, 0);
            }
            return new FileStatDto(true, Files.size(path), Files.getLastModifiedTime(path).toMillis());
        } catch (IOException e) {
            // 文件在 stat 与读取之间被删掉也算「不存在」，不往上抛：轮询接口不该产生错误日志
            return new FileStatDto(false, 0, 0);
        }
    }

    @Override
    public List<TextMatchVO> searchText(String rootPath, String keyword, int limit) {
        if (keyword == null || keyword.isBlank()) {
            return List.of();
        }
        String needle = keyword.trim();
        String lowerNeedle = needle.toLowerCase();
        int cap = limit <= 0 ? 200 : Math.min(limit, 500);

        String base = (rootPath == null || rootPath.isBlank()) ? ProjectRootContext.get() : rootPath;
        Path rootDir = Paths.get(base).toAbsolutePath().normalize();
        if (!Files.isDirectory(rootDir)) {
            return List.of();
        }

        /*
          预算上限（2026-12-08 修复「搜一次卡很久」）：
          旧实现只看命中数，关键字一个都不命中时会同步扫完整棵目录树
          （误选到盘符根目录就是几分钟的阻塞，把请求线程占死）。
          总时长与文件数两个上限任一触顶，就带着已找到的结果返回。
         */
        final long deadline = System.currentTimeMillis() + 8_000L;
        final int maxFiles = 20_000;
        java.util.concurrent.atomic.AtomicInteger visited = new java.util.concurrent.atomic.AtomicInteger();
        boolean[] truncated = {false};

        List<TextMatchVO> matches = new ArrayList<>();
        try {
            Files.walkFileTree(rootDir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (System.currentTimeMillis() > deadline) {
                        truncated[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    if (!dir.equals(rootDir)) {
                        String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                        // 与文件搜索共用同一套排除规则：构建产物 / 依赖 / IDE 目录整棵跳过
                        if (EXCLUDED_NAMES.contains(name)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        String rel = rootDir.relativize(dir).toString().replace('\\', '/');
                        for (String prefix : EXCLUDED_PREFIXES) {
                            if (rel.startsWith(prefix)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (matches.size() >= cap) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (visited.incrementAndGet() > maxFiles || System.currentTimeMillis() > deadline) {
                        truncated[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    if (!attrs.isRegularFile() || attrs.size() > MAX_SEARCH_FILE_BYTES) {
                        return FileVisitResult.CONTINUE;
                    }
                    String name = file.getFileName() != null ? file.getFileName().toString().toLowerCase() : "";
                    int dot = name.lastIndexOf('.');
                    if (dot >= 0 && BINARY_EXTENSIONS.contains(name.substring(dot))) {
                        return FileVisitResult.CONTINUE;
                    }
                    try {
                        // 走统一的编码探测：仓库里混着 GBK 文件时按 UTF-8 硬读会全是乱码，一条也搜不到
                        String content = FileEncodingDetector.readString(file);
                        String[] lines = content.split("\n", -1);
                        String rel = rootDir.relativize(file).toString().replace('\\', '/');
                        for (int i = 0; i < lines.length && matches.size() < cap; i++) {
                            int idx = lines[i].toLowerCase().indexOf(lowerNeedle);
                            if (idx < 0) {
                                continue;
                            }
                            matches.add(new TextMatchVO(rel, i + 1, idx + 1, previewOf(lines[i])));
                        }
                    } catch (Exception e) {
                        // 单个文件读失败（权限 / 编码 / 正在被写入）不该中断整次搜索
                        log.debug("全文搜索跳过文件 {}: {}", file, e.getMessage());
                    }
                    return matches.size() >= cap ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.warn("全文搜索遍历失败: root={}, keyword={}", base, needle, e);
        }
        if (truncated[0]) {
            log.warn("全文搜索触发预算上限提前结束: root={}, keyword={}, 已扫描文件={}, 命中={}",
                    base, needle, visited.get(), matches.size());
        }
        log.debug("全文搜索完成: keyword={}, 命中={}", needle, matches.size());
        return matches;
    }

    /** 命中行预览：去掉首尾空白，超长截断（压缩后的单行代码否则会把整块面板刷满） */
    private String previewOf(String rawLine) {
        String text = rawLine == null ? "" : rawLine.strip();
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }

    /**
     * 按文本方式打开时的字节上限。
     *
     * <p>超过这个体积就不再是「看一眼文件」，而是把整份内容搬进内存、序列化成 JSON、
     * 再塞进编辑器三个地方各存一份 —— 几百 MB 的日志足以让后端堆与渲染进程一起卡死。</p>
     */
    private static final long MAX_TEXT_FILE_BYTES = 8L * 1024 * 1024;

    /** 扩展名一眼能判定的非文本类别（不读盘：为一个 20MB 的安装包做字节嗅探是白费 IO） */
    private static final Set<String> OFFICE_EXTENSIONS = Set.of(
            "doc", "docx", "xls", "xlsx", "ppt", "pptx", "wps", "et", "dps", "odt", "ods", "odp");
    private static final Set<String> IMAGE_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "tif", "tiff", "psd", "heic");
    private static final Set<String> ARCHIVE_EXTENSIONS = Set.of(
            "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "jar", "war", "ear", "iso");
    private static final Set<String> EXECUTABLE_EXTENSIONS = Set.of(
            "exe", "dll", "so", "dylib", "class", "o", "obj", "bin", "msi", "dmg", "apk", "deb", "rpm");
    private static final Set<String> MEDIA_EXTENSIONS = Set.of(
            "mp4", "mp3", "wav", "flac", "mov", "avi", "mkv", "wmv", "flv", "m4a", "ogg", "aac", "webm");

    /**
     * 把入参路径解析成真实路径：绝对路径原样使用，相对路径以 Agent 工作目录为基准。
     *
     * <p>此前 {@code readFile} / {@code readFileBytes} / {@code writeFile} 各自复制了一遍这段逻辑，
     * 收敛成一处才能保证「同一个入参在三个接口里指向同一个文件」。</p>
     */
    private Path resolvePath(String filePath) {
        if (filePath == null || filePath.trim().isEmpty()) {
            throw new IllegalArgumentException("文件路径不能为空");
        }
        Path path = Paths.get(filePath);
        if (!path.isAbsolute()) {
            path = Paths.get(ProjectRootContext.get(), filePath);
        }
        return path;
    }

    @Override
    public FileInspectDto inspectFile(String filePath) {
        return inspectResolved(resolvePath(filePath));
    }

    /**
     * 判断「这个文件能不能按文本打开」。
     *
     * <p>为什么必须在读取之前判定：{@code readFile} 会把整份字节按猜出来的编码转成字符串，
     * 二进制文件转出来就是一屏乱码（xlsx 显示成 PK / docProps / xl/worksheets 的碎片）——
     * 既看不了，又白占一份内存与 JSON 体积。</p>
     *
     * <p>判定顺序有意为之：① 存在性 → ② 扩展名（Office / 图片 / 压缩包 / 可执行 / 音视频
     * 不读盘就能判）→ ③ 体积 → ④ 字节嗅探（只有扩展名认不出来时才读前 4KB）。
     * 扩展名排在体积之前，是为了让「一个 20MB 的 xlsx」给出「这是 Excel 文档」而不是
     * 「文件太大」——后者对用户没有指导意义。</p>
     */
    private FileInspectDto inspectResolved(Path path) {
        if (!Files.isRegularFile(path)) {
            return new FileInspectDto(false, 0L, false, "missing", "文件不存在或不是普通文件：" + path);
        }
        long size;
        try {
            size = Files.size(path);
        } catch (IOException e) {
            log.warn("读取文件大小失败: {}", path, e);
            return new FileInspectDto(false, 0L, false, "missing", "无法读取文件信息：" + e.getMessage());
        }

        String fileName = path.getFileName().toString();
        String binaryKind = classifyBinaryByExtension(fileName);
        if (binaryKind != null) {
            return new FileInspectDto(true, size, false, binaryKind, describeBinary(binaryKind, fileName, size));
        }

        if (size > MAX_TEXT_FILE_BYTES) {
            return new FileInspectDto(true, size, false, "too-large",
                    fileName + "（" + formatSize(size) + "）超过按文本打开的上限 "
                            + formatSize(MAX_TEXT_FILE_BYTES)
                            + "，请用「用默认程序打开」，或在终端里用命令行工具定位需要的内容。");
        }

        try {
            // UTF-16 文本同样满是 NUL，必须先认 BOM 再嗅探，否则正常文本会被误杀
            if (FileEncodingDetector.hasUtf16Bom(path)) {
                return new FileInspectDto(true, size, true, "text", "");
            }
            if (FileReadEngine.isBinaryFile(path)) {
                return new FileInspectDto(true, size, false, "binary",
                        fileName + "（" + formatSize(size) + "）的内容不是文本（探测到大量二进制字节），"
                                + "按文本打开只会得到乱码，请用「用默认程序打开」查看。");
            }
        } catch (IOException e) {
            // 探测失败不该阻断阅读：按文本处理，最坏情况是显示乱码（与改动之前一致）
            log.warn("二进制探测失败，按文本处理: {}", path, e);
        }
        return new FileInspectDto(true, size, true, "text", "");
    }

    /** 扩展名 → 非文本类别；返回 null 表示扩展名认不出来（交给字节嗅探） */
    private String classifyBinaryByExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return null;
        String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (OFFICE_EXTENSIONS.contains(ext)) return "office";
        if (IMAGE_EXTENSIONS.contains(ext)) return "image";
        if (ARCHIVE_EXTENSIONS.contains(ext)) return "archive";
        if (EXECUTABLE_EXTENSIONS.contains(ext)) return "executable";
        if (MEDIA_EXTENSIONS.contains(ext)) return "media";
        if ("pdf".equals(ext)) return "pdf";
        return null;
    }

    /** 非文本文件的提示文案：说清「为什么打不开」以及「该怎么办」 */
    private String describeBinary(String kind, String fileName, long size) {
        String what = switch (kind) {
            case "office" -> "本质是 ZIP 压缩包";
            case "pdf" -> "是二进制格式";
            case "image" -> "是二进制图片数据";
            case "archive" -> "是压缩包 / 归档文件";
            case "executable" -> "是可执行文件 / 程序库";
            case "media" -> "是音视频数据";
            default -> "不是文本文件";
        };
        return fileName + "（" + formatSize(size) + "）" + what
                + "，按文本打开只会得到乱码。请用「用默认程序打开」查看，或「在文件夹中显示」定位它。";
    }

    /** 字节数 → 人类可读（提示文案里不出现 8388608 这种数） */
    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024) {
            return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
        }
        if (bytes >= 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }

    @Override
    public String readFile(String filePath) {
        Path path = resolvePath(filePath);
        /*
         * 二进制 / 超大文件守卫：宁可回一句明确的原因，也不要把乱码塞给编辑器。
         * 前端打开文件前会先调 /inspect 拿同样的判定，这里再判一次是兜底 ——
         * 其他调用方（标签预览、历史搜索预览）直接调本方法时同样受保护。
         */
        FileInspectDto inspect = inspectResolved(path);
        if (!inspect.textOpenable()) {
            throw new IllegalArgumentException(inspect.hint());
        }
        try {
            log.debug("读取文件: {}", path);
            return FileEncodingDetector.readString(path);
        } catch (java.io.IOException e) {
            log.error("读取文件失败: {}", filePath, e);
            throw new RuntimeException("读取文件失败: " + e.getMessage());
        }
    }

    @Override
    public byte[] readFileBytes(String filePath) {
        // 注意：这是「原始字节」通道（图片 / PDF 预览），刻意不做二进制拦截 —— 二进制正是它的用途
        Path path = resolvePath(filePath);
        try {
            log.debug("读取文件字节: {}", path);
            return Files.readAllBytes(path);
        } catch (java.io.IOException e) {
            log.error("读取文件字节失败: {}", filePath, e);
            throw new RuntimeException("读取文件失败: " + e.getMessage());
        }
    }

    @Override
    public void writeFile(String filePath, String content) {
        Path path = resolvePath(filePath);
        try {
            log.debug("写入文件: {}", path);
            // 确保父目录存在
            Files.createDirectories(path.getParent());
            Files.write(path, content.getBytes(StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            log.error("写入文件失败: {}", filePath, e);
            throw new RuntimeException("写入文件失败: " + e.getMessage());
        }
    }

    /** resolveFilePath 候选数量上限（防御性：避免超大项目返回巨大候选列表） */
    private static final int RESOLVE_MAX_CANDIDATES = 50;

    @Override
    public List<String> resolveFilePath(String rootPath, String partialPath) {
        if (partialPath == null || partialPath.trim().isEmpty()) {
            return List.of();
        }
        // 归一化待解析路径：统一斜杠、去除前导 ./
        String partial = partialPath.trim().replace('\\', '/');
        while (partial.startsWith("./")) {
            partial = partial.substring(2);
        }
        if (partial.isEmpty()) {
            return List.of();
        }
        // 仅解析相对路径：绝对路径没有"后缀歧义"可解析
        if (partial.startsWith("/") || partial.matches("^[A-Za-z]:/.*")) {
            return List.of();
        }
        final String target = partial;

        String root = (rootPath == null || rootPath.trim().isEmpty())
                ? ProjectRootContext.get()
                : rootPath;
        root = root.replace('\\', '/');
        if (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        Path rootDir = Paths.get(root);
        if (!Files.isDirectory(rootDir)) {
            return List.of();
        }

        List<String> exact = new ArrayList<>();
        List<String> suffix = new ArrayList<>();
        try {
            Files.walkFileTree(rootDir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(rootDir)) {
                        String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                        // 排除黑名单目录（.git、node_modules、target、dist 等），整棵子树跳过
                        if (EXCLUDED_NAMES.contains(name)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        String rel = rootDir.relativize(dir).toString().replace('\\', '/');
                        for (String prefix : EXCLUDED_PREFIXES) {
                            if (rel.startsWith(prefix)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (exact.size() + suffix.size() >= RESOLVE_MAX_CANDIDATES) {
                        return FileVisitResult.TERMINATE;
                    }
                    String rel = rootDir.relativize(file).toString().replace('\\', '/');
                    if (rel.equals(target)) {
                        exact.add(rel);
                    } else if (rel.endsWith("/" + target)) {
                        suffix.add(rel);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE; // 个别文件不可访问不影响整体解析
                }
            });
        } catch (IOException e) {
            log.warn("解析文件路径失败: root={}, partial={}", root, target, e);
            return List.of();
        }

        suffix.sort(Comparator.naturalOrder());
        List<String> result = new ArrayList<>(exact);
        result.addAll(suffix);
        if (result.size() > RESOLVE_MAX_CANDIDATES) {
            result = result.subList(0, RESOLVE_MAX_CANDIDATES);
        }
        log.debug("路径解析: partial={}, 候选数量={}", target, result.size());
        return result;
    }

    /** searchFiles 单次遍历的文件数上限：超大仓库（几十万文件）不能把接口拖成几秒 */
    private static final int SEARCH_MAX_SCAN_FILES = 50000;

    @Override
    public List<String> searchFiles(String rootPath, String keyword, int limit) {
        if (keyword == null) {
            return List.of();
        }
        String kw = keyword.trim();
        if (kw.isEmpty()) {
            return List.of();
        }
        // 关键字长度收敛：搜索框最多几十个字符，超长串只可能来自异常调用
        if (kw.length() > 200) {
            kw = kw.substring(0, 200);
        }
        int max = Math.max(1, Math.min(300, limit <= 0 ? 100 : limit));

        String root = (rootPath == null || rootPath.trim().isEmpty())
                ? ProjectRootContext.get()
                : rootPath;
        root = root.replace('\\', '/');
        if (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        Path rootDir = Paths.get(root);
        if (!Files.isDirectory(rootDir)) {
            return List.of();
        }

        final String lowerKw = kw.toLowerCase(Locale.ROOT);
        // 四档命中分桶：返回时按「文件名全等 → 文件名前缀 → 文件名包含 → 仅路径包含」依次取用
        List<String> exact = new ArrayList<>();
        List<String> prefix = new ArrayList<>();
        List<String> nameHit = new ArrayList<>();
        List<String> pathHit = new ArrayList<>();
        int[] scanned = {0};

        try {
            Files.walkFileTree(rootDir, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(rootDir)) {
                        String name = dir.getFileName() != null ? dir.getFileName().toString() : "";
                        // 与 resolveFilePath 共用同一套排除规则：.git / node_modules / target 整棵子树跳过
                        if (EXCLUDED_NAMES.contains(name)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        String rel = rootDir.relativize(dir).toString().replace('\\', '/');
                        for (String excluded : EXCLUDED_PREFIXES) {
                            if (rel.startsWith(excluded)) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (scanned[0] >= SEARCH_MAX_SCAN_FILES) {
                        return FileVisitResult.TERMINATE;
                    }
                    scanned[0]++;
                    String fileName = file.getFileName() != null ? file.getFileName().toString() : "";
                    String lowerName = fileName.toLowerCase(Locale.ROOT);
                    String rel = rootDir.relativize(file).toString().replace('\\', '/');
                    String lowerRel = rel.toLowerCase(Locale.ROOT);

                    if (lowerName.equals(lowerKw)) {
                        exact.add(rel);
                    } else if (lowerName.startsWith(lowerKw)) {
                        prefix.add(rel);
                    } else if (lowerName.contains(lowerKw)) {
                        nameHit.add(rel);
                    } else if (lowerRel.contains(lowerKw)) {
                        pathHit.add(rel);
                    }
                    // 四桶全满：再扫也不会有位置，直接收工
                    if (exact.size() >= max && prefix.size() >= max
                            && nameHit.size() >= max && pathHit.size() >= max) {
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE; // 个别文件不可访问不影响整体搜索
                }
            });
        } catch (IOException e) {
            log.warn("搜索文件失败: root={}, keyword={}", root, kw, e);
        }

        // 同级按路径长度升序：浅层 / 短路径更可能是用户要找的那个
        Comparator<String> byLength = Comparator
                .comparingInt(String::length)
                .thenComparing(Comparator.naturalOrder());
        exact.sort(byLength);
        prefix.sort(byLength);
        nameHit.sort(byLength);
        pathHit.sort(byLength);

        List<String> result = new ArrayList<>(max);
        for (List<String> bucket : List.of(exact, prefix, nameHit, pathHit)) {
            for (String rel : bucket) {
                if (result.size() >= max) {
                    break;
                }
                result.add(rel);
            }
            if (result.size() >= max) {
                break;
            }
        }
        log.debug("文件搜索: keyword={}, 扫描={}, 命中={}", kw, scanned[0], result.size());
        return result;
    }

    /**
     * 获取文件相对于项目根目录的路径
     */
    private String getRelativePath(File file, String rootPath) {
        String absPath = file.getAbsolutePath().replace('\\', '/');
        if (!absPath.startsWith(rootPath)) {
            log.warn("文件路径不在项目根目录下: absPath={}, root={}", absPath, rootPath);
            return absPath;
        }
        String relPath = absPath.substring(rootPath.length());
        if (relPath.startsWith("/")) {
            relPath = relPath.substring(1);
        }
        return relPath.isEmpty() ? "." : relPath;
    }

    /**
     * 代码符号定位（Ctrl + 左键）。
     *
     * <p>本身不含匹配逻辑：真正的解析与查询在 {@link CodeIndexService} 里 ——
     * 那边用 javac 语法树建项目符号索引，跳转变成了查表，
     * 不再像早期实现那样每次点一下都要扫全项目、还容易撞上同名巧合。</p>
     */
    @Override
    public List<DefinitionVO> searchDefinition(String rootPath, String currentFile, String symbol,
                                               int line, int limit) {
        return codeIndexService.search(rootPath, currentFile, symbol, line, limit);
    }
}
