package com.example.agentdeepseek.workspace.service;

import com.example.agentdeepseek.util.FileEncodingDetector;
import com.example.agentdeepseek.util.ProjectRootContext;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 代码快照服务
 * 在文件被修改前备份原始内容，支持按对话消息回滚
 */
@Slf4j
@Service
public class SnapshotService {

    private static final long MAX_SNAPSHOT_SIZE = 500L * 1024 * 1024; // 500MB
    private static final long TARGET_SNAPSHOT_SIZE = 300L * 1024 * 1024; // 300MB
    private static final String SNAPSHOTS_DIR = "snapshots";
    private static final String INDEX_FILE = ".snapshots_index.json";
    private static final String METADATA_FILE = "snapshot.json";
    private static final String FILES_DIR = "files";

    private final ObjectMapper objectMapper = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    // 确保同一 turn 内多次文件修改使用同一个 snapshotId
    private final ConcurrentHashMap<String, String> turnIdToSnapshotId = new ConcurrentHashMap<>();

    // ==== 数据类 ====

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SnapshotIndex {
        private long totalSize = 0;
        private List<SnapshotEntry> snapshots = new ArrayList<>();
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SnapshotEntry {
        private String snapshotId;
        private String turnId;
        private Long sessionId;
        private String timestamp;
        private long totalSize;
        private int fileCount;
        private boolean rolledBack;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class SnapshotMetadata {
        private String snapshotId;
        private String turnId;
        private Long sessionId;
        private String timestamp;
        /** 创建快照时的项目根目录（用于回滚时准确定位目标文件） */
        private String projectRoot;
        private List<FileEntry> files = new ArrayList<>();
        private boolean rolledBack;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class FileEntry {
        private String relativePath;
        /**
         * 文件绝对路径（2026-10 新增）。
         *
         * <p>背景：相对路径由「对项目根做 relativize」得来，当被改文件不在项目根内（最典型的是
         * 工作目录在 E 盘、实际改的是 C 盘项目）时 relativize 会抛异常或得到 ../.. 逃逸路径，
         * 旧实现直接放弃快照 —— 表现为聊天里所有轮次都没有「回滚改动」按钮。</p>
         *
         * <p>现在统一记录绝对路径：定位文件以它为准，relativePath 只作为展示名（根外时即绝对路径）。
         * 旧快照没有该字段，读取时回退到「projectRoot + relativePath」。</p>
         */
        private String absolutePath;
        private long originalSize;
        private boolean wasNewFile;
        /** 新增行数（快照后由 computeDiffStats 计算填充） */
        private int linesAdded;
        /** 删除行数 */
        private int linesDeleted;
        /** 是否已回滚（单个文件回滚时标记） */
        private boolean rolledBack;
    }

    @Data
    public static class SessionChanges {
        private int totalFiles;
        private int totalLinesAdded;
        private int totalLinesDeleted;
        private List<SessionFileChange> files = new ArrayList<>();
    }

    @Data
    public static class SessionFileChange {
        private String relativePath;
        private int linesAdded;
        private int linesDeleted;
        private String snapshotId;
        private String timestamp;
        private boolean wasNewFile;
        private boolean rolledBack;
    }

    @Data
    public static class SnapshotSummary {
        private String snapshotId;
        private String turnId;
        private Long sessionId;
        private String timestamp;
        private int fileCount;
        private long totalSize;
        private boolean rolledBack;
        /**
         * 该快照所属轮次的用户提问（列表接口回填，非持久化字段）。
         *
         * <p>快照本身只有时间 / 文件数，改动面板里根本认不出是哪一轮；由 SnapshotController
         * 按 turnId 联查 conversation_message 回填，前端直接展示。</p>
         */
        private String turnPrompt;
    }

    @Data
    public static class RollbackPreview {
        private String snapshotId;
        private String timestamp;
        private List<RollbackFileInfo> files = new ArrayList<>();
    }

    @Data
    public static class RollbackFileInfo {
        private String relativePath;
        private String action; // "restore" 或 "delete"
    }

    // ==== 路径辅助 ====

    private Path getBasePath() {
        return Path.of(System.getProperty("user.dir"));
    }

    /**
     * 获取用户当前操作的项目根目录（来自 ProjectRootContext）
     * 与 getBasePath() 不同，项目可能位于与应用程序不同的盘符。
     *
     * <p>上下文缺失时返回 null（旧实现直接 Path.of(null) 会 NPE）。
     * 调用方需容忍 null：此时所有文件都按「根外文件」处理，快照照样能建。</p>
     */
    private Path getProjectRootPath() {
        String root = ProjectRootContext.get();
        if (root == null || root.isBlank()) return null;
        try {
            return Path.of(root).normalize().toAbsolutePath();
        } catch (Exception e) {
            log.warn("项目根目录不合法，按无根处理: {}", root);
            return null;
        }
    }

    /** 取快照元数据里记录的项目根；缺失时回退到当前上下文（兼容旧快照） */
    private Path projectRootOf(SnapshotMetadata meta) {
        if (meta != null) {
            String root = meta.getProjectRoot();
            if (root != null && !root.isBlank()) {
                try {
                    return Path.of(root).normalize().toAbsolutePath();
                } catch (Exception ignore) {
                    // 落到下面的上下文兜底
                }
            }
        }
        return getProjectRootPath();
    }

    /**
     * 计算「展示用的文件标识」：能相对化就用相对路径，否则用绝对路径。
     *
     * <p>关键点：同盘不同目录时 {@code relativize} 会成功返回 {@code ../../x}，这种路径一旦拼到
     * 快照目录下就会逃逸出 files 目录，所以凡是以 {@code ..} 开头的一律按根外处理。</p>
     */
    private String toDisplayPath(Path projectRoot, Path absPath) {
        if (projectRoot != null) {
            try {
                Path rel = projectRoot.relativize(absPath);
                String s = rel.toString().replace('\\', '/');
                if (!rel.isAbsolute() && !s.startsWith("..")) {
                    return s;
                }
            } catch (Exception ignore) {
                // 跨盘符：relativize 抛 IllegalArgumentException，走绝对路径
            }
        }
        return absPath.toString().replace('\\', '/');
    }

    /**
     * 文件在快照目录里的备份位置。
     *
     * <ul>
     *   <li>根内文件 / 旧数据：{@code files/<relativePath>}（与旧结构完全一致，旧快照照旧可读）；</li>
     *   <li>根外文件：{@code files/_ext/<盘符>/<路径>}，避免 {@code ..} 逃逸与冒号等非法字符。</li>
     * </ul>
     */
    private Path resolveBackupPath(String snapshotId, SnapshotMetadata meta, FileEntry entry) {
        Path filesDir = getSnapshotFilesDir(snapshotId);
        String absStr = entry.getAbsolutePath();
        if (absStr == null || absStr.isBlank()) {
            // 旧快照：只有相对路径
            return filesDir.resolve(entry.getRelativePath());
        }
        Path abs = Path.of(absStr).normalize();
        Path root = projectRootOf(meta);
        if (root != null && abs.startsWith(root)) {
            return filesDir.resolve(root.relativize(abs).toString().replace('\\', '/'));
        }
        return filesDir.resolve(encodeExternal(abs));
    }

    /** 根外文件的备份相对名：{@code C:\a\b.txt} → {@code _ext/C/a/b.txt}（去掉冒号等非法字符） */
    private String encodeExternal(Path absPath) {
        String s = absPath.toString().replace('\\', '/').replace(":", "");
        if (s.startsWith("//")) {
            s = s.substring(1); // UNC：\\server\share → /server/share
        } else if (!s.startsWith("/")) {
            s = "/" + s;
        }
        return "_ext" + s.replaceAll("[*?\"<>|]", "_");
    }

    /** 快照里记录的目标文件真实位置：优先绝对路径，旧数据回退 projectRoot + 相对路径 */
    private Path resolveTargetPath(SnapshotMetadata meta, FileEntry entry) {
        String absStr = entry.getAbsolutePath();
        if (absStr != null && !absStr.isBlank()) {
            return Path.of(absStr).normalize();
        }
        Path root = projectRootOf(meta);
        if (root == null) {
            log.warn("无法定位回滚目标（缺少项目根）: {}", entry.getRelativePath());
            return null;
        }
        return root.resolve(entry.getRelativePath()).normalize();
    }

    private Path getSnapshotsDir() {
        return getBasePath().resolve(SNAPSHOTS_DIR);
    }

    private Path getIndexFile() {
        return getSnapshotsDir().resolve(INDEX_FILE);
    }

    private Path getSnapshotDir(String snapshotId) {
        return getSnapshotsDir().resolve(snapshotId);
    }

    private Path getMetadataFile(String snapshotId) {
        return getSnapshotDir(snapshotId).resolve(METADATA_FILE);
    }

    private Path getSnapshotFilesDir(String snapshotId) {
        return getSnapshotDir(snapshotId).resolve(FILES_DIR);
    }

    // ==== 初始化 ====

    @PostConstruct
    public void init() {
        try {
            Files.createDirectories(getSnapshotsDir());
            if (!Files.exists(getIndexFile())) {
                saveIndex(new SnapshotIndex());
                log.info("快照目录已初始化: {}", getSnapshotsDir().normalize());
            }
        } catch (IOException e) {
            log.error("初始化快照目录失败: {}", getSnapshotsDir(), e);
        }
    }

    // ==== 核心 API ====

    /**
     * 在文件修改前创建快照
     * 同一 turn 内每个文件只备份一次（首次修改前的状态）
     *
     * @param turnId          用户消息的 turnId（前端生成）
     * @param sessionId       会话ID
     * @param absoluteFilePath 要修改的文件的绝对路径
     * @return 快照摘要，null 表示无需创建
     */
    public synchronized SnapshotSummary createSnapshot(String turnId, Long sessionId, String absoluteFilePath) {
        if (turnId == null || sessionId == null || absoluteFilePath == null) {
            log.warn("createSnapshot 参数为空: turnId={}, sessionId={}, absoluteFilePath={}", turnId, sessionId, absoluteFilePath);
            return null;
        }

        Path absPath = Path.of(absoluteFilePath).normalize().toAbsolutePath();

        /*
          ⚠️ 目录（及设备文件等非普通文件）绝不纳入快照（2026-11-16 修复）。

          线上实证（用户 app.log）：
            computeDiffStats 失败: file=...\dexanet-auth\src\main\java\com\dexanet\auth\service\sso
            java.nio.file.AccessDeniedException: ...\snapshots\<id>\files\...\service\sso
          报错路径以 sso 结尾 —— 那是个**包目录**，不是 .java 文件。
          Windows 上对目录调 Files.readAllBytes 必定抛 AccessDeniedException（目录不是可读流）。

          目录是怎么混进来的：file_writer 执行 action=delete 且 path 指向目录时，
          ToolExecutor.resolveFilePath 会把目录当成「待修改文件」传进来。
          备份阶段 Files.copy(目录) 只建出空目录，之后 diff 统计/回滚读它就炸。

          这里提前拦截：既不建快照目录，也不写 metadata 与索引，避免留下
          「永远无法 patch」的失效条目（本方法 synchronized，脏条目还会拖慢后续快照）。
         */
        if (Files.exists(absPath) && !Files.isRegularFile(absPath)) {
            log.warn("跳过非普通文件，不创建快照: {}（目录/设备文件不支持 diff 统计与回滚）", absPath);
            return null;
        }

        Path projectRootPath = getProjectRootPath();
        // 根内 → 相对路径；根外/跨盘 → 绝对路径（旧实现在这里直接放弃快照，见 FileEntry#absolutePath）
        String relativePath = toDisplayPath(projectRootPath, absPath);

        String snapshotId = getOrCreateSnapshotId(turnId);
        SnapshotMetadata metadata = readMetadata(snapshotId);

        try {
            if (metadata == null) {
                // 当前 turn 首次创建快照
                metadata = new SnapshotMetadata();
                metadata.setSnapshotId(snapshotId);
                metadata.setTurnId(turnId);
                metadata.setSessionId(sessionId);
                metadata.setTimestamp(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
                // 项目根记「能覆盖该文件」的那个根：根外文件用文件自身所在盘符根，避免回滚时又按错根解析
                metadata.setProjectRoot(projectRootPath != null && absPath.startsWith(projectRootPath)
                        ? projectRootPath.toString()
                        : String.valueOf(absPath.getRoot()));
                Files.createDirectories(getSnapshotFilesDir(snapshotId));
            }

            // 检查是否已备份过该文件
            boolean alreadyBackedUp = metadata.getFiles().stream()
                    .anyMatch(f -> relativePath.equals(f.getRelativePath())
                            || (f.getAbsolutePath() != null && !f.getAbsolutePath().isEmpty()
                                && Path.of(f.getAbsolutePath()).normalize().equals(absPath)));
            if (alreadyBackedUp) {
                log.debug("文件已在本轮中备份，跳过: {}", relativePath);
                return toSummary(metadata);
            }

            // 备份文件
            FileEntry entry = new FileEntry();
            entry.setRelativePath(relativePath);
            entry.setAbsolutePath(absPath.toString());

            if (Files.exists(absPath)) {
                entry.setOriginalSize(Files.size(absPath));
                entry.setWasNewFile(false);
                Path targetPath = resolveBackupPath(snapshotId, metadata, entry);
                Files.createDirectories(targetPath.getParent());
                Files.copy(absPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
                log.debug("已备份文件: {} ({} bytes)", relativePath, entry.getOriginalSize());
            } else {
                // 文件尚不存在（即将由工具创建），记录为"新文件"
                entry.setOriginalSize(0);
                entry.setWasNewFile(true);
                log.debug("文件尚不存在，标记为新文件: {}", relativePath);
            }

            metadata.getFiles().add(entry);

            Path metaFile = getMetadataFile(snapshotId);
            Files.createDirectories(metaFile.getParent());
            objectMapper.writeValue(metaFile.toFile(), metadata);

            // 更新索引
            long totalSize = metadata.getFiles().stream().mapToLong(FileEntry::getOriginalSize).sum();
            updateIndex(snapshotId, turnId, sessionId, metadata.getTimestamp(),
                    metadata.getFiles().size(), totalSize);

            return toSummary(metadata);

        } catch (IOException e) {
            log.error("创建快照失败: file={}", absoluteFilePath, e);
            return null;
        }
    }

    /**
     * 列出指定会话的所有快照（按时间升序）
     */
    public List<SnapshotSummary> listSnapshots(Long sessionId) {
        if (sessionId == null) return List.of();
        SnapshotIndex index = readIndex();
        if (index == null) return List.of();

        return index.getSnapshots().stream()
                .filter(e -> sessionId.equals(e.getSessionId()))
                .sorted(Comparator.comparing(SnapshotEntry::getTimestamp))
                .map(e -> {
                    SnapshotSummary s = new SnapshotSummary();
                    s.setSnapshotId(e.getSnapshotId());
                    s.setTurnId(e.getTurnId());
                    s.setSessionId(e.getSessionId());
                    s.setTimestamp(e.getTimestamp());
                    s.setFileCount(e.getFileCount());
                    s.setTotalSize(e.getTotalSize());
                    s.setRolledBack(e.isRolledBack());
                    return s;
                })
                .collect(Collectors.toList());
    }

    /**
     * 预览回滚内容
     */
    public RollbackPreview previewRollback(String snapshotId) {
        SnapshotMetadata meta = readMetadata(snapshotId);
        if (meta == null) return null;

        RollbackPreview preview = new RollbackPreview();
        preview.setSnapshotId(meta.getSnapshotId());
        preview.setTimestamp(meta.getTimestamp());

        for (FileEntry fe : meta.getFiles()) {
            RollbackFileInfo info = new RollbackFileInfo();
            info.setRelativePath(fe.getRelativePath());
            info.setAction(fe.isWasNewFile() ? "delete" : "restore");
            preview.getFiles().add(info);
        }
        return preview;
    }

    /**
     * 执行回滚，恢复快照中的所有文件
     */
    public synchronized boolean rollback(String snapshotId) {
        SnapshotMetadata meta = readMetadata(snapshotId);
        if (meta == null) {
            log.warn("快照不存在: {}", snapshotId);
            return false;
        }

        int restoreCount = 0;
        int deleteCount = 0;
        int failedCount = 0;

        for (FileEntry fe : meta.getFiles()) {
            // 目标位置以快照记录的绝对路径为准（旧快照回退 projectRoot + relativePath），
            // 这样即使文件原本在项目根之外（跨盘）也能回滚到正确位置
            Path targetPath = resolveTargetPath(meta, fe);
            if (targetPath == null) {
                failedCount++;
                log.warn("回滚跳过（无法定位目标）: {}", fe.getRelativePath());
                continue;
            }
            try {
                if (fe.isWasNewFile()) {
                    // 删除工具创建的文件
                    Files.deleteIfExists(targetPath);
                    deleteCount++;
                    log.info("回滚删除文件: {}", fe.getRelativePath());
                    fe.setRolledBack(true);
                } else {
                    // 恢复原始文件
                    Path sourcePath = resolveBackupPath(snapshotId, meta, fe);
                    if (Files.exists(sourcePath)) {
                        Files.createDirectories(targetPath.getParent());
                        Files.copy(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING);
                        restoreCount++;
                        log.info("回滚恢复文件: {}", fe.getRelativePath());
                        fe.setRolledBack(true);
                    } else {
                        // 备份丢失：文件实际未恢复，不能标记已回滚（否则前端显示成功、内容还是坏的）
                        failedCount++;
                        log.warn("快照中文件丢失，未恢复: {}", sourcePath);
                    }
                }
            } catch (IOException e) {
                failedCount++;
                log.error("回滚文件失败: {}", fe.getRelativePath(), e);
            }
        }

        if (failedCount > 0) {
            /*
              有文件没恢复成功时不能把整份快照标成「已回滚」（2026-12-07 修复）。
              原实现无条件 setRolledBack(true) 并返回 true，前端提示回滚成功，
              实际内容还是改坏的版本，用户失去察觉机会。
             */
            log.error("回滚未完全成功: snapshotId={}, restore={}, delete={}, failed={}",
                    snapshotId, restoreCount, deleteCount, failedCount);
            return false;
        }

        // 标记快照为已回滚
        meta.setRolledBack(true);
        try {
            objectMapper.writeValue(getMetadataFile(snapshotId).toFile(), meta);
        } catch (IOException e) {
            log.error("保存回滚标记失败: {}", snapshotId, e);
        }

        // 同步更新索引中的回滚状态
        markIndexRolledBack(snapshotId);

        log.info("回滚完成: snapshotId={}, restore={}, delete={}", snapshotId, restoreCount, deleteCount);
        return true;
    }

    // ==== 内部方法 ====

    private String getOrCreateSnapshotId(String turnId) {
        return turnIdToSnapshotId.computeIfAbsent(turnId, id -> {
            String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            String shortId = id.length() > 8 ? id.substring(0, 8) : id;
            return ts + "-" + shortId;
        });
    }

    private SnapshotIndex readIndex() {
        try {
            Path file = getIndexFile();
            if (Files.exists(file)) {
                return objectMapper.readValue(file.toFile(), SnapshotIndex.class);
            }
        } catch (IOException e) {
            log.warn("读取快照索引失败", e);
        }
        SnapshotIndex idx = new SnapshotIndex();
        return idx;
    }

    private synchronized void saveIndex(SnapshotIndex index) {
        try {
            Files.createDirectories(getSnapshotsDir());
            objectMapper.writeValue(getIndexFile().toFile(), index);
        } catch (IOException e) {
            log.error("保存快照索引失败", e);
        }
    }

    private synchronized void updateIndex(String snapshotId, String turnId, Long sessionId,
                                          String timestamp, int fileCount, long totalSize) {
        SnapshotIndex index = readIndex();

        // 移除旧条目（更新场景）
        index.getSnapshots().removeIf(e -> e.getSnapshotId().equals(snapshotId));

        SnapshotEntry entry = new SnapshotEntry();
        entry.setSnapshotId(snapshotId);
        entry.setTurnId(turnId);
        entry.setSessionId(sessionId);
        entry.setTimestamp(timestamp);
        entry.setFileCount(fileCount);
        entry.setTotalSize(totalSize);
        entry.setRolledBack(false);
        index.getSnapshots().add(entry);

        index.setTotalSize(index.getSnapshots().stream().mapToLong(SnapshotEntry::getTotalSize).sum());
        saveIndex(index);

        enforceQuota(index);
    }

    /**
     * 更新索引中指定快照的回滚状态
     */
    private synchronized void markIndexRolledBack(String snapshotId) {
        SnapshotIndex index = readIndex();
        if (index == null) return;
        for (SnapshotEntry entry : index.getSnapshots()) {
            if (entry.getSnapshotId().equals(snapshotId)) {
                entry.setRolledBack(true);
                saveIndex(index);
                log.debug("索引回滚状态已更新: {}", snapshotId);
                return;
            }
        }
    }

    private SnapshotMetadata readMetadata(String snapshotId) {
        try {
            Path file = getMetadataFile(snapshotId);
            if (Files.exists(file)) {
                return objectMapper.readValue(file.toFile(), SnapshotMetadata.class);
            }
        } catch (IOException e) {
            log.warn("读取快照元数据失败: {}", snapshotId, e);
        }
        return null;
    }

    private SnapshotSummary toSummary(SnapshotMetadata meta) {
        SnapshotSummary s = new SnapshotSummary();
        s.setSnapshotId(meta.getSnapshotId());
        s.setTurnId(meta.getTurnId());
        s.setSessionId(meta.getSessionId());
        s.setTimestamp(meta.getTimestamp());
        s.setFileCount(meta.getFiles().size());
        s.setTotalSize(meta.getFiles().stream().mapToLong(FileEntry::getOriginalSize).sum());
        s.setRolledBack(meta.isRolledBack());
        return s;
    }

    /**
     * 在文件修改工具执行后调用，计算此行改动前后的 diff 统计
     *
     * @param turnId           用户消息的 turnId
     * @param absoluteFilePath 被修改文件的绝对路径
     */
    public synchronized void computeDiffStats(String turnId, String absoluteFilePath) {
        if (turnId == null || absoluteFilePath == null) return;

        String snapshotId = turnIdToSnapshotId.get(turnId);
        if (snapshotId == null) {
            log.debug("computeDiffStats: turnId 无对应快照: {}", turnId);
            return;
        }

        SnapshotMetadata meta = readMetadata(snapshotId);
        if (meta == null) return;

        Path absPath = Path.of(absoluteFilePath).normalize().toAbsolutePath();
        String displayPath = toDisplayPath(projectRootOf(meta), absPath);

        FileEntry entry = meta.getFiles().stream()
                .filter(f -> displayPath.equals(f.getRelativePath())
                        || (f.getAbsolutePath() != null && !f.getAbsolutePath().isEmpty()
                            && Path.of(f.getAbsolutePath()).normalize().equals(absPath)))
                .findFirst().orElse(null);
        if (entry == null) return;

        String relativePath = entry.getRelativePath();
        try {
            Path backupPath = resolveBackupPath(snapshotId, meta, entry);

            /*
              二进制文件（Office 文档 / 图片 / 压缩包等）不计行数（2026-12-06）。

              快照本身照常创建、回滚不受影响，这里只跳过「改了几行」这个展示项：
              强行按文本读会得到一堆乱码行，既无意义，又要把整个文件读进内存做一次
              全文件编码检测 —— 而 .docx / .xlsx 动辄几 MB，每次编辑都白跑一遍。

              判据用「文件头是否含 NUL 字节」而不是扩展名：不用维护名单，也与内容一致。
             */
            if ((Files.isRegularFile(absPath) && looksBinary(absPath))
                    || (Files.isRegularFile(backupPath) && looksBinary(backupPath))) {
                log.debug("二进制文件跳过 diff 统计（快照仍可回滚）: {}", relativePath);
                return;
            }

            /*
              第二道防线（2026-11-16）：旧版本写下的快照里可能残留目录条目
              （createSnapshot 的入口拦截只对**新**快照生效，已落盘的 metadata 不会自动清）。
              这里逐个校验「可读的普通文件」，非普通文件（目录/设备/符号链接目标）一律跳过，
              避免 Files.readAllBytes 抛 AccessDeniedException 污染日志。

              注意顺序：必须先判 isRegularFile 再读，不能靠 catch 兜 ——
              异常信息只带路径不带"为什么"，排查成本高；且本方法 synchronized，
              反复抛异常会拖慢整个快照链。
             */
            if (entry.isWasNewFile()) {
                // 新建文件：全部新增行
                if (Files.isRegularFile(absPath)) {
                    String content = FileEncodingDetector.readString(absPath);
                    entry.setLinesAdded(countLines(content));
                    entry.setLinesDeleted(0);
                }
            } else if (Files.isRegularFile(backupPath)) {
                // 修改已有文件：计算 diff（备份与当前都必须是普通文件才可比）
                String oldContent = FileEncodingDetector.readString(backupPath);
                if (Files.isRegularFile(absPath)) {
                    String newContent = FileEncodingDetector.readString(absPath);
                    int[] stats = computeLineDiff(oldContent, newContent);
                    entry.setLinesAdded(stats[0]);
                    entry.setLinesDeleted(stats[1]);
                } else {
                    // 文件被删除：全部行算删除
                    entry.setLinesAdded(0);
                    entry.setLinesDeleted(countLines(oldContent));
                }
            } else if (Files.exists(backupPath)) {
                // 备份存在但不是普通文件（历史脏数据里的目录条目）→ 无法统计，跳过并记一条 warn
                log.warn("快照备份不是普通文件，跳过 diff 统计: snapshot={}, path={}", snapshotId, backupPath);
                return;
            }

            // 持久化更新
            objectMapper.writeValue(getMetadataFile(snapshotId).toFile(), meta);
            log.debug("diff 统计已更新: {} +{} -{}", relativePath, entry.getLinesAdded(), entry.getLinesDeleted());
        } catch (IOException e) {
            log.error("computeDiffStats 失败: file={}", absoluteFilePath, e);
        }
    }

    /**
     * 丢弃「本轮针对该文件的空快照」——工具执行失败且文件一个字节都没改时调用（2026-12-07 补）。
     *
     * <p>背景：快照必须在执行前创建（保存原内容），但工具可能直接失败（参数错误 /
     * edit 原文未匹配 / 权限被拒）。这种快照会以「本轮改了这个文件」出现在回滚列表里，
     * 实际没有任何 diff，用户会以为改过。</p>
     *
     * <p><b>安全边界</b>：只在「当前内容与备份完全一致」时才丢弃。同一轮前面已有成功修改时
     * 内容不等，返回 false，调用方照常统计 diff——不会误删真实的回滚点。</p>
     *
     * @return true 表示已丢弃；false 表示无可丢弃项或文件确有改动
     */
    public synchronized boolean discardSnapshotIfUnchanged(String turnId, String absoluteFilePath) {
        if (turnId == null || absoluteFilePath == null) return false;
        String snapshotId = turnIdToSnapshotId.get(turnId);
        if (snapshotId == null) return false;

        SnapshotMetadata meta = readMetadata(snapshotId);
        if (meta == null) return false;

        Path absPath = Path.of(absoluteFilePath).normalize().toAbsolutePath();
        FileEntry entry = meta.getFiles().stream()
                .filter(f -> {
                    String a = f.getAbsolutePath();
                    return a != null && !a.isEmpty() && Path.of(a).normalize().equals(absPath);
                })
                .findFirst().orElse(null);
        if (entry == null) return false;

        // 判断文件是否真的没动过
        try {
            if (entry.isWasNewFile()) {
                if (Files.exists(absPath)) return false;   // 新文件已创建 → 有改动
            } else {
                Path backupPath = resolveBackupPath(snapshotId, meta, entry);
                if (!Files.isRegularFile(backupPath) || !Files.isRegularFile(absPath)) {
                    return false;   // 备份丢失或文件被删 → 不是「未改动」场景，保留
                }
                if (Files.mismatch(backupPath, absPath) != -1L) {
                    return false;   // 内容不同 → 有改动
                }
            }
        } catch (IOException e) {
            log.warn("判断快照是否为空失败，保留快照: file={}, err={}", absoluteFilePath, e.getMessage());
            return false;
        }

        // 移除条目与备份文件
        meta.getFiles().remove(entry);
        try {
            if (!entry.isWasNewFile()) {
                Files.deleteIfExists(resolveBackupPath(snapshotId, meta, entry));
            }
        } catch (IOException e) {
            log.warn("删除空快照备份失败: {}", absoluteFilePath, e.getMessage());
        }

        try {
            if (meta.getFiles().isEmpty()) {
                // 整轮没有任何真实改动 → 删除整个快照并从索引移除
                Files.deleteIfExists(getMetadataFile(snapshotId));
                deleteDirectoryQuietly(getSnapshotDir(snapshotId));
                SnapshotIndex index = readIndex();
                index.getSnapshots().removeIf(e -> e.getSnapshotId().equals(snapshotId));
                saveIndex(index);
                turnIdToSnapshotId.remove(turnId);
                log.info("丢弃空快照（工具未产生实际改动）: turnId={}, file={}", turnId, absoluteFilePath);
            } else {
                objectMapper.writeValue(getMetadataFile(snapshotId).toFile(), meta);
                long totalSize = meta.getFiles().stream().mapToLong(FileEntry::getOriginalSize).sum();
                updateIndex(snapshotId, meta.getTurnId(), meta.getSessionId(), meta.getTimestamp(),
                        meta.getFiles().size(), totalSize);
                log.info("丢弃单个空快照条目（工具未产生实际改动）: turnId={}, file={}", turnId, absoluteFilePath);
            }
        } catch (IOException e) {
            log.error("更新快照元数据失败: snapshotId={}, err={}", snapshotId, e.getMessage());
        }
        return true;
    }

    /** 删除目录树（失败只记日志，用于清理空快照目录） */
    private void deleteDirectoryQuietly(Path dir) {
        try {
            if (!Files.exists(dir)) return;
            try (var stream = Files.walk(dir)) {
                stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignore) {
                        // 单文件删除失败不影响其余清理
                    }
                });
            }
        } catch (IOException e) {
            log.warn("删除空快照目录失败: {}", dir, e);
        }
    }

    /**
     * 粗判文件是否二进制：读文件头 8KB，出现 NUL 字节即视为二进制。
     *
     * <p>用内容判据而不是扩展名名单：名单会漏（新的二进制格式、无扩展名文件），
     * 而 NUL 字节在文本文件里几乎不可能出现。读失败时返回 true（当作二进制跳过统计）——
     * 统计失败无伤大雅，快照与回滚不受影响。</p>
     */
    private static boolean looksBinary(Path file) {
        byte[] head = new byte[8192];
        try (java.io.InputStream in = Files.newInputStream(file)) {
            int n = in.readNBytes(head, 0, head.length);
            /*
              UTF-16 文本必须先判为文本（2026-12-06）。

              <p>UTF-16 里 ASCII 字符的高字节是 0x00，所以任何 UTF-16 编码的纯文本都会
              命中下面的 NUL 判据、被误判成二进制 —— 这类文件会静默失去「改了几行」统计
              （快照与回滚不受影响，但用户看不到 diff）。</p>

              <p>用 BOM 区分：FF FE（小端）/ FE FF（大端）开头即视为文本。没有 BOM 的 UTF-16
              无法与二进制可靠区分，维持原判据。</p>
             */
            if (n >= 2
                    && (((head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xFE)
                        || ((head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xFF))) {
                return false;
            }
            for (int i = 0; i < n; i++) {
                if (head[i] == 0) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    /**
     * 获取指定会话的所有文件改动汇总
     */
    public SessionChanges getSessionChanges(Long sessionId) {
        SessionChanges result = new SessionChanges();
        if (sessionId == null) return result;

        List<SnapshotSummary> summaries = listSnapshots(sessionId);
        if (summaries.isEmpty()) return result;

        Map<String, SessionFileChange> fileMap = new LinkedHashMap<>();
        // 按时间正序遍历，记录每条记录的改动以及最早的 snapshotId（用于回滚）
        for (SnapshotSummary ss : summaries) {
            SnapshotMetadata meta = readMetadata(ss.getSnapshotId());
            if (meta == null) continue;
            for (FileEntry fe : meta.getFiles()) {
                SessionFileChange change = fileMap.get(fe.getRelativePath());
                if (change == null) {
                    change = new SessionFileChange();
                    change.setRelativePath(fe.getRelativePath());
                    change.setSnapshotId(ss.getSnapshotId());
                    change.setTimestamp(ss.getTimestamp());
                    change.setWasNewFile(fe.isWasNewFile());
                    change.setRolledBack(fe.isRolledBack());
                    fileMap.put(fe.getRelativePath(), change);
                }
                // 累加改动行数
                change.setLinesAdded(change.getLinesAdded() + fe.getLinesAdded());
                change.setLinesDeleted(change.getLinesDeleted() + fe.getLinesDeleted());
                // 只要任意快照中该文件已回滚，就标记为已回滚
                if (fe.isRolledBack()) {
                    change.setRolledBack(true);
                }
            }
        }

        result.setFiles(new ArrayList<>(fileMap.values()));
        result.setTotalFiles(fileMap.size());
        result.setTotalLinesAdded(fileMap.values().stream().mapToInt(SessionFileChange::getLinesAdded).sum());
        result.setTotalLinesDeleted(fileMap.values().stream().mapToInt(SessionFileChange::getLinesDeleted).sum());
        return result;
    }

    /**
     * 回滚会话中指定文件的全部改动（恢复到该会话最早的快照版本）
     */
    public synchronized boolean rollbackFile(Long sessionId, String relativePath) {
        if (sessionId == null || relativePath == null) return false;

        List<SnapshotSummary> summaries = listSnapshots(sessionId);
        // 找到包含此文件的最早快照用于实际恢复
        SnapshotSummary earliest = null;
        FileEntry earliestEntry = null;
        for (SnapshotSummary ss : summaries) {
            SnapshotMetadata meta = readMetadata(ss.getSnapshotId());
            if (meta == null) continue;
            for (FileEntry fe : meta.getFiles()) {
                // relativePath 是展示名（根内是相对路径，根外是绝对路径）；顺带兼容按绝对路径精确查找
                if (fe.getRelativePath().equals(relativePath)
                        || (fe.getAbsolutePath() != null && fe.getAbsolutePath().replace('\\', '/').equals(relativePath))) {
                    if (earliest == null) {
                        earliest = ss;
                        earliestEntry = fe;
                    }
                    break;
                }
            }
        }
        if (earliest == null || earliestEntry == null) {
            log.warn("rollbackFile: 未找到文件 {} 的快照", relativePath);
            return false;
        }

        // 目标位置以「最早快照」里记录的信息为准（旧快照无 absolutePath 时回退 projectRoot + relativePath）
        SnapshotMetadata earliestMeta = readMetadata(earliest.getSnapshotId());
        Path targetPath = resolveTargetPath(earliestMeta, earliestEntry);
        if (targetPath == null) {
            log.warn("rollbackFile: 无法定位目标文件: {}", relativePath);
            return false;
        }
        Path backupPath = resolveBackupPath(earliest.getSnapshotId(), earliestMeta, earliestEntry);

        try {
            if (earliestEntry.isWasNewFile()) {
                Files.deleteIfExists(targetPath);
                log.info("回滚删除文件: {}", relativePath);
            } else {
                if (Files.exists(backupPath)) {
                    Files.createDirectories(targetPath.getParent());
                    Files.copy(backupPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
                    log.info("回滚恢复文件: {}", relativePath);
                } else {
                    log.warn("回滚跳过（快照文件丢失）: {}", backupPath);
                    return false;
                }
            }

            // 标记所有快照中该文件为已回滚
            for (SnapshotSummary ss : summaries) {
                SnapshotMetadata meta = readMetadata(ss.getSnapshotId());
                if (meta == null) continue;
                boolean changed = false;
                for (FileEntry fe : meta.getFiles()) {
                    if (fe.getRelativePath().equals(relativePath) && !fe.isRolledBack()) {
                        fe.setRolledBack(true);
                        changed = true;
                    }
                }
                if (changed) {
                    objectMapper.writeValue(getMetadataFile(ss.getSnapshotId()).toFile(), meta);
                }
            }

            return true;
        } catch (IOException e) {
            log.error("rollbackFile 失败: {}", relativePath, e);
            return false;
        }
    }

    /**
     * 回滚指定会话的全部文件改动
     */
    public synchronized boolean rollbackSession(Long sessionId) {
        if (sessionId == null) return false;

        List<SnapshotSummary> summaries = listSnapshots(sessionId);
        if (summaries.isEmpty()) return false;

        boolean allSuccess = true;
        // 收集所有不同的文件路径
        Set<String> seenFiles = new LinkedHashSet<>();
        for (SnapshotSummary ss : summaries) {
            SnapshotMetadata meta = readMetadata(ss.getSnapshotId());
            if (meta == null) continue;
            for (FileEntry fe : meta.getFiles()) {
                if (!seenFiles.contains(fe.getRelativePath())) {
                    seenFiles.add(fe.getRelativePath());
                    if (!rollbackFile(sessionId, fe.getRelativePath())) {
                        allSuccess = false;
                    }
                }
            }
        }

        log.info("回滚会话完成: sessionId={}, files={}, allSuccess={}", sessionId, seenFiles.size(), allSuccess);
        return allSuccess;
    }

    // ==== diff 工具方法 ====

    /**
     * 简单的行级 diff 统计：返回 [addedLines, deletedLines]
     * 小文件使用 LCS，大文件使用快速近似算法
     */
    static int[] computeLineDiff(String oldText, String newText) {
        String[] oldLines = oldText.split("\n", -1);
        String[] newLines = newText.split("\n", -1);

        int m = oldLines.length;
        int n = newLines.length;

        // 超大文件（>10000 行）直接返回总行数差作为近似值
        if (m > 10000 || n > 10000) {
            int added = Math.max(0, n - m);
            int deleted = Math.max(0, m - n);
            return new int[]{added, deleted};
        }

        // LCS 最长公共子序列，使用 2 行滚动数组优化内存
        int[][] dp = new int[2][n + 1];
        for (int i = 1; i <= m; i++) {
            int curr = i & 1;
            int prev = (i - 1) & 1;
            for (int j = 1; j <= n; j++) {
                if (oldLines[i - 1].equals(newLines[j - 1])) {
                    dp[curr][j] = dp[prev][j - 1] + 1;
                } else {
                    dp[curr][j] = Math.max(dp[prev][j], dp[curr][j - 1]);
                }
            }
        }

        int lcsLen = dp[m & 1][n];
        int added = n - lcsLen;
        int deleted = m - lcsLen;
        return new int[]{added, deleted};
    }

    private static int countLines(String content) {
        if (content == null || content.isEmpty()) return 0;
        return content.split("\n", -1).length;
    }

    /**
     * 快照配额管理：超过 500MB 时删除最旧快照，直到低于 300MB
     */
    private synchronized void enforceQuota(SnapshotIndex index) {
        if (index.getTotalSize() <= MAX_SNAPSHOT_SIZE) return;

        log.warn("快照空间超限 ({} / {}), 开始清理",
                formatSize(index.getTotalSize()), formatSize(MAX_SNAPSHOT_SIZE));

        List<SnapshotEntry> sorted = index.getSnapshots().stream()
                .sorted(Comparator.comparing(SnapshotEntry::getTimestamp))
                .collect(Collectors.toList());

        List<String> removed = new ArrayList<>();
        for (SnapshotEntry entry : sorted) {
            if (index.getTotalSize() <= TARGET_SNAPSHOT_SIZE) break;

            try {
                Path dir = getSnapshotDir(entry.getSnapshotId());
                if (Files.exists(dir)) {
                    deleteDirectory(dir);
                }
            } catch (IOException e) {
                log.warn("删除快照目录失败: {}", entry.getSnapshotId(), e);
            }

            index.setTotalSize(index.getTotalSize() - entry.getTotalSize());
            removed.add(entry.getSnapshotId());
        }

        index.getSnapshots().removeIf(e -> removed.contains(e.getSnapshotId()));
        saveIndex(index);

        log.info("快照清理完成: 删除 {} 个, 当前大小 {}", removed.size(), formatSize(index.getTotalSize()));
    }

    private void deleteDirectory(Path dir) throws IOException {
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /**
     * 读取指定文件在会话中最早的快照内容（用于 diff 对比）
     * @param sessionId 会话 ID
     * @param relativePath 文件相对路径
     * @return 原始内容字符串，如果是新建文件则返回 null
     */
    public String getSnapshotFileContent(Long sessionId, String relativePath) {
        if (sessionId == null || relativePath == null) return null;

        List<SnapshotSummary> summaries = listSnapshots(sessionId);
        SnapshotSummary earliest = null;
        FileEntry earliestEntry = null;
        for (SnapshotSummary ss : summaries) {
            SnapshotMetadata meta = readMetadata(ss.getSnapshotId());
            if (meta == null) continue;
            for (FileEntry fe : meta.getFiles()) {
                if (fe.getRelativePath().equals(relativePath) && !fe.isRolledBack()) {
                    if (earliest == null) {
                        earliest = ss;
                        earliestEntry = fe;
                    }
                    break;
                }
            }
        }
        if (earliest == null || earliestEntry == null) {
            return null;
        }
        // 即使文件是最早快照中的新建文件，备份目录中也有其初始内容，可用于 diff 对比
        try {
            Path sourcePath = resolveBackupPath(earliest.getSnapshotId(), readMetadata(earliest.getSnapshotId()), earliestEntry);
            if (Files.exists(sourcePath)) {
                return FileEncodingDetector.readString(sourcePath);
            }
        } catch (IOException e) {
            log.warn("读取快照文件失败: {}", relativePath, e);
        }
        return null;
    }
}
