package com.example.agentdeepseek.workspace.controller;

import com.example.agentdeepseek.common.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * 项目文件操作：复制 / 移动 / 删除 / 重命名 / 新建目录。
 *
 * <h3>为谁而做</h3>
 * <p>右侧「文件」面板原先只能浏览和打开，想把一个文件挪到别的目录只能去资源管理器。
 * 这里补上文件树右键菜单与拖拽所依赖的写操作。</p>
 *
 * <h3>为什么单独一个控制器</h3>
 * <p>{@link ProjectController} 里全是只读查询（树 / 读文件 / 搜索），
 * 而这里每个端点都会改磁盘。读写混在一起会让「哪些接口是安全的」变得看不出来——
 * 将来要加权限拦截时，按控制器粒度加比按方法粒度加可靠得多。</p>
 *
 * <h3>安全边界（最重要的一点）</h3>
 * <p><b>所有路径都必须落在 {@code root} 之内</b>。{@code root} 由前端传入（当前 Agent 的工作目录），
 * 每个路径都经过 {@link #resolveInside} 规范化 + 前缀校验：
 * {@code ../../etc/passwd} 这类输入在 {@code normalize()} 之后前缀就不再匹配，会被直接拒绝。
 * 没有这道校验，一个写错的相对路径就能删掉工作目录外面的东西。</p>
 *
 * <p>另外：<b>不允许删除 / 移动 {@code root} 自身</b>——那等于把用户的项目根目录端掉。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/project/fs")
@Tag(name = "项目文件操作", description = "文件与目录的复制、移动、删除、重命名、新建")
public class ProjectFsController {

    /** 回收站根目录：{@code <工作目录>/.codecraft/trash}（.codecraft 已在 .gitignore 中） */
    private static final String DIR_NAME = ".codecraft";
    private static final String TRASH_DIR = "trash";

    /**
     * 请求体。
     *
     * <p>用一个通用的 record 而不是每个端点各定义一个：字段少、语义相近，
     * 分成五个类只会让前端多记五个形状。</p>
     *
     * @param root      工作目录（安全边界，必填）
     * @param source    源路径（绝对路径）
     * @param targetDir 目标目录（复制 / 移动用，绝对路径）
     * @param newName   新名字（重命名 / 新建目录用，只给名字不给路径）
     * @param overwrite 目标已存在时是否覆盖（仅复制用）
     * @param trashId   回收站条目 id（仅撤销删除用）
     */
    public record FsRequest(String root, String source, String targetDir, String newName,
                            Boolean overwrite, String trashId) {
    }

    /**
     * 复制文件或目录。
     *
     * <p>目录走递归复制；目标同名文件已存在时，除非显式 {@code overwrite=true} 否则报错——
     * 静默覆盖是文件管理器最容易被骂的行为之一。</p>
     */
    @PostMapping("/copy")
    @Operation(summary = "复制文件或目录", description = "把 source 复制到 targetDir 下，保持原文件名；目录递归复制")
    public ApiResponse<Void> copy(@RequestBody FsRequest req) {
        Path root = rootOf(req.root());
        // 源允许在项目外：从桌面拖文件进项目是正经需求，由用户主动发起。
        // 目标必须落在项目内——「往工作目录外写东西」才是真正危险的那个方向。
        Path src = resolveAny(req.source());
        Path dstDir = resolveInside(root, req.targetDir());
        requireExists(src);
        requireDirectory(dstDir);

        Path dst = dstDir.resolve(src.getFileName().toString());
        if (Files.exists(dst)) {
            if (!Boolean.TRUE.equals(req.overwrite())) {
                throw new IllegalArgumentException("目标已存在同名文件：" + dst.getFileName());
            }
            deleteRecursively(dst);
        }
        // 复制到自己的子目录会无限递归 → 直接拒绝
        if (dst.startsWith(src)) {
            throw new IllegalArgumentException("不能把目录复制到它自己内部");
        }
        copyRecursively(src, dst);
        log.info("已复制: {} -> {}", src, dst);
        return ApiResponse.success(null);
    }

    /**
     * 移动文件或目录（文件树拖拽落地的后端实现）。
     *
     * <p>先试 {@code Files.move}；跨盘符会抛 {@code AtomicMoveNotSupportedException} /
     * {@code FileSystemException}，此时退化为「复制 + 删源」。</p>
     */
    @PostMapping("/move")
    @Operation(summary = "移动文件或目录", description = "把 source 移到 targetDir 下；跨盘自动退化为复制+删除")
    public ApiResponse<Void> move(@RequestBody FsRequest req) {
        Path root = rootOf(req.root());
        Path src = resolveInside(root, req.source());
        Path dstDir = resolveInside(root, req.targetDir());
        requireExists(src);
        requireDirectory(dstDir);

        if (src.equals(root)) {
            throw new IllegalArgumentException("不能移动工作目录本身");
        }
        Path dst = dstDir.resolve(src.getFileName().toString());
        if (src.equals(dst)) {
            return ApiResponse.success(null);       // 拖回原目录：什么都不用做
        }
        if (Files.exists(dst)) {
            throw new IllegalArgumentException("目标已存在同名文件：" + dst.getFileName());
        }
        if (dst.startsWith(src)) {
            throw new IllegalArgumentException("不能把目录移动到它自己内部");
        }
        moveOrCopy(src, dst);
        log.info("已移动: {} -> {}", src, dst);
        return ApiResponse.success(null);
    }

    /**
     * 删除文件或目录 —— <b>移入回收站，不是真删</b>。
     *
     * <p>之所以不做硬删除：前端要支持 Ctrl+Z 撤销，真删掉之后就再也拿不回来了。
     * 回收站放在 {@code .codecraft/trash/}（该目录已在 .gitignore 里，不会污染版本库）。</p>
     *
     * @return {@code {"trashId": "..."} }，撤销时把它原样传回 {@code /restore}
     */
    @PostMapping("/delete")
    @Operation(summary = "删除文件或目录（进回收站）", description = "移入 .codecraft/trash/ 并返回 trashId，可用 /restore 撤销")
    public ApiResponse<Map<String, String>> delete(@RequestBody FsRequest req) {
        Path root = rootOf(req.root());
        Path src = resolveInside(root, req.source());
        requireExists(src);
        if (src.equals(root)) {
            throw new IllegalArgumentException("不能删除工作目录本身");
        }
        Path trashRoot = root.resolve(DIR_NAME).resolve(TRASH_DIR);
        // 删 .codecraft 会把回收站自己一起搬走，后续撤销全乱；直接拒绝更简单可靠
        if (src.equals(root.resolve(DIR_NAME))) {
            throw new IllegalArgumentException("不能删除 .codecraft 目录（任务台账与回收站在其中）");
        }
        if (src.startsWith(trashRoot)) {
            throw new IllegalArgumentException("回收站内的内容不能再次删除");
        }

        // 顺手清理过期条目：回收站会一直攒，不清的话用户删几千次就把磁盘占满了。
        // 放在删除路径上做（低频、且此刻正好在操作文件系统），不额外加定时任务。
        cleanupTrash(trashRoot);

        String trashId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Path trashDir = trashRoot.resolve(trashId);
        try {
            Files.createDirectories(trashDir);
            moveOrCopy(src, trashDir.resolve("item"));
            // 记下原路径：撤销时要知道搬回哪里
            Files.writeString(trashDir.resolve("meta.txt"), src.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("移入回收站失败：" + e.getMessage(), e);
        }
        log.info("已移入回收站: {} -> trash/{}", src, trashId);
        return ApiResponse.success(Map.of("trashId", trashId));
    }

    /**
     * 从回收站恢复（Ctrl+Z 的后端实现）。
     *
     * <p>原路径从 {@code meta.txt} 读回，并<b>重新做一次边界校验</b>——meta 文件在磁盘上，
     * 理论上可被外部篡改，不能无条件相信它指向哪里。</p>
     */
    @PostMapping("/restore")
    @Operation(summary = "从回收站恢复", description = "按 trashId 把内容搬回原路径")
    public ApiResponse<Void> restore(@RequestBody FsRequest req) {
        Path root = rootOf(req.root());
        String trashId = req.trashId();
        if (trashId == null || trashId.isBlank() || trashId.contains("..")
                || trashId.contains("/") || trashId.contains("\\")) {
            throw new IllegalArgumentException("trashId 不合法");
        }
        Path trashDir = root.resolve(DIR_NAME).resolve(TRASH_DIR).resolve(trashId);
        Path item = trashDir.resolve("item");
        Path meta = trashDir.resolve("meta.txt");
        if (!Files.isRegularFile(meta) || !Files.exists(item)) {
            throw new IllegalArgumentException("回收站里找不到这一项（可能已被清理或已恢复）");
        }

        Path original;
        try {
            original = Paths.get(Files.readString(meta, StandardCharsets.UTF_8).trim())
                    .toAbsolutePath().normalize();
        } catch (IOException e) {
            throw new IllegalStateException("读取回收站记录失败：" + e.getMessage(), e);
        }
        // 再校验一次：meta 是可被外部改写的普通文本，不能直接信任
        if (!original.startsWith(root)) {
            throw new IllegalArgumentException("原路径不在当前工作目录内，已拒绝恢复");
        }
        if (Files.exists(original)) {
            throw new IllegalArgumentException("原位置已存在同名文件：" + original.getFileName());
        }
        try {
            Files.createDirectories(original.getParent());
            moveOrCopy(item, original);
            deleteRecursively(trashDir);
        } catch (IOException e) {
            throw new IllegalStateException("恢复失败：" + e.getMessage(), e);
        }
        log.info("已从回收站恢复: trash/{} -> {}", trashId, original);
        return ApiResponse.success(null);
    }

    /**
     * 重命名（只改名字，不挪位置）。
     */
    @PostMapping("/rename")
    @Operation(summary = "重命名文件或目录", description = "在同级目录内换一个名字")
    public ApiResponse<Void> rename(@RequestBody FsRequest req) {
        Path root = rootOf(req.root());
        Path src = resolveInside(root, req.source());
        requireExists(src);
        String name = req.newName();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("新名字不能为空");
        }
        // 名字里带分隔符等于变相移动，口令要堵住
        if (name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new IllegalArgumentException("新名字不能包含路径分隔符或 ..");
        }
        // 名字没变：直接当成功。否则下面 exists(dst) 命中的是文件自己，
        // 会报「同级已存在同名文件」，用户点确定后看到一句莫名其妙的错误。
        if (src.getFileName().toString().equals(name)) {
            return ApiResponse.success(null);
        }
        Path dst = src.resolveSibling(name);
        if (Files.exists(dst)) {
            throw new IllegalArgumentException("同级已存在同名文件：" + name);
        }
        try {
            Files.move(src, dst);
        } catch (IOException e) {
            throw new IllegalStateException("重命名失败：" + e.getMessage(), e);
        }
        log.info("已重命名: {} -> {}", src, dst);
        return ApiResponse.success(null);
    }

    /**
     * 新建目录。
     */
    @PostMapping("/mkdir")
    @Operation(summary = "新建目录", description = "在 targetDir 下创建名为 newName 的目录")
    public ApiResponse<Void> mkdir(@RequestBody FsRequest req) {
        Path root = rootOf(req.root());
        Path parent = resolveInside(root, req.targetDir());
        requireDirectory(parent);
        String name = req.newName();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("目录名不能为空");
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new IllegalArgumentException("目录名不能包含路径分隔符或 ..");
        }
        Path dir = parent.resolve(name);
        if (Files.exists(dir)) {
            throw new IllegalArgumentException("已存在同名文件或目录：" + name);
        }
        try {
            Files.createDirectory(dir);
        } catch (IOException e) {
            throw new IllegalStateException("创建目录失败：" + e.getMessage(), e);
        }
        log.info("已创建目录: {}", dir);
        return ApiResponse.success(null);
    }

    /**
     * 新建空文件（{@code touch}）。
     *
     * <p>与 mkdir 分开而不是合并成「新建 + 由名字猜类型」：名字里带不带点号不是可靠判据
     * （{@code Makefile} 没有点号、{@code .env} 全是点号），让调用方明确说明意图最省事。</p>
     */
    @PostMapping("/touch")
    @Operation(summary = "新建空文件", description = "在 targetDir 下创建名为 newName 的空文件")
    public ApiResponse<Void> touch(@RequestBody FsRequest req) {
        Path root = rootOf(req.root());
        Path parent = resolveInside(root, req.targetDir());
        requireDirectory(parent);
        String name = req.newName();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..")) {
            throw new IllegalArgumentException("文件名不能包含路径分隔符或 ..");
        }
        Path file = parent.resolve(name);
        if (Files.exists(file)) {
            throw new IllegalArgumentException("已存在同名文件或目录：" + name);
        }
        try {
            Files.createFile(file);
        } catch (IOException e) {
            throw new IllegalStateException("新建文件失败：" + e.getMessage(), e);
        }
        log.info("已新建文件: {}", file);
        return ApiResponse.success(null);
    }

    // ==================== 内部实现 ====================

    /**
     * 解析工作目录：必须是存在的绝对目录。
     *
     * <p>不提供「为空则用当前项目」的默认值：本控制器的每个操作都会改磁盘，
     * 让调用方明确给出边界，比猜一个默认值安全。</p>
     */
    private Path rootOf(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("缺少工作目录 root");
        }
        Path root;
        try {
            root = Paths.get(raw).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("工作目录不合法：" + raw);
        }
        requireDirectory(root);
        return root;
    }

    /**
     * 把用户路径规范化并校验它确实落在 {@code root} 之内。
     *
     * <p>{@code normalize()} 会消解 {@code ..}，所以 {@code root/a/../../etc} 会先变成
     * {@code root 的父目录/etc}，前缀校验随即失败 —— 这一步是整个类里最关键的一行。</p>
     */
    private Path resolveInside(Path root, String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("路径不能为空");
        }
        Path p;
        try {
            p = Paths.get(raw).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("路径不合法：" + raw);
        }
        if (!p.startsWith(root)) {
            throw new IllegalArgumentException("路径超出工作目录范围：" + raw);
        }
        return p;
    }

    /**
     * 规范化路径但不校验边界（仅用于复制的<b>源</b>）。
     *
     * <p>从桌面拖一个文件进项目，源路径必然在工作目录之外——这是用户主动发起的合理操作。
     * 但目标目录仍走 {@link #resolveInside}，所以不存在「被引导着往系统目录写文件」的路径。</p>
     */
    private Path resolveAny(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("路径不能为空");
        }
        try {
            return Paths.get(raw).toAbsolutePath().normalize();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("路径不合法：" + raw);
        }
    }

    private void requireExists(Path p) {
        if (!Files.exists(p)) {
            throw new IllegalArgumentException("路径不存在：" + p.getFileName());
        }
    }

    private void requireDirectory(Path p) {
        if (!Files.isDirectory(p)) {
            throw new IllegalArgumentException("不是目录：" + p);
        }
    }

    /**
     * 移动，跨盘时退化为「复制 + 删源」。
     *
     * <p>{@code Files.move} 在同一文件系统内是原子 rename，很快；跨盘符（D: → C:）会抛异常。
     * 用户不会因为「跨盘」就认为移动该失败，所以这里兜底。</p>
     */
    private void moveOrCopy(Path src, Path dst) {
        try {
            if (dst.getParent() != null) {
                Files.createDirectories(dst.getParent());
            }
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log.debug("直接移动失败，退化为复制+删除: {} -> {} ({})", src, dst, e.getMessage());
            copyRecursively(src, dst);
            deleteRecursively(src);
        }
    }

    /** 递归复制（文件直接 copy，目录先建后遍历） */
    private void copyRecursively(Path src, Path dst) {
        try {
            if (Files.isDirectory(src)) {
                Files.createDirectories(dst);
                try (Stream<Path> children = Files.list(src)) {
                    for (Path child : children.toList()) {
                        copyRecursively(child, dst.resolve(child.getFileName().toString()));
                    }
                }
            } else {
                Files.createDirectories(dst.getParent());
                Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("复制失败：" + e.getMessage(), e);
        }
    }

    /** 回收站保留天数：超过这个时间的条目在下次删除时被清掉 */
    private static final int TRASH_KEEP_DAYS = 7;

    /**
     * 清理回收站里超过保留期的条目。
     *
     * <p>必须清理：每次删除都会往里搬一份内容，不清理的话删得越多磁盘占用越大，
     * 而用户几乎不会主动去 {@code .codecraft/trash} 里手动清。</p>
     *
     * <p>失败只记日志：清理是顺手做的事，不该让一次删除因为「某个旧条目删不掉」而失败。</p>
     */
    private void cleanupTrash(Path trashRoot) {
        if (!Files.isDirectory(trashRoot)) {
            return;
        }
        long cutoff = System.currentTimeMillis() - TRASH_KEEP_DAYS * 24L * 60 * 60 * 1000;
        try (Stream<Path> dirs = Files.list(trashRoot)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                try {
                    if (Files.getLastModifiedTime(dir).toMillis() < cutoff) {
                        deleteRecursively(dir);
                        log.debug("清理过期回收站条目: {}", dir.getFileName());
                    }
                } catch (IOException | RuntimeException ignore) {
                    // 单个条目清理失败不影响其它条目
                }
            }
        } catch (IOException e) {
            log.debug("清理回收站失败（已忽略）: {}", e.getMessage());
        }
    }

    /** 递归删除（先删子项再删自己，否则非空目录删不掉） */
    private void deleteRecursively(Path target) {
        try {
            if (Files.isDirectory(target)) {
                try (Stream<Path> walk = Files.walk(target)) {
                    for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            } else {
                Files.deleteIfExists(target);
            }
        } catch (IOException e) {
            throw new IllegalStateException("删除失败：" + e.getMessage(), e);
        }
    }
}
