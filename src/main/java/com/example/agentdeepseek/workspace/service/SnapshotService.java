package com.example.agentdeepseek.workspace.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 代码快照服务（workspace 域）。
 *
 * <p>在文件被修改前备份原始内容，支持按对话消息 / 按轮次 / 按文件回滚。
 * 快照存文件系统（{@code snapshots/} 目录 + JSON 索引），不落数据库。</p>
 *
 * <p>批次 9b 起为接口，实现见 {@code impl/SnapshotServiceImpl}。</p>
 *
 * <p><b>为什么 9 个数据类放在接口里</b>：它们被控制器与测试按
 * {@code SnapshotService.SnapshotMetadata} 这类写法直接引用，是接口契约的一部分；
 * 留在实现类里会迫使所有调用方依赖 impl 包（违反跨域规则）。</p>
 */
public interface SnapshotService {

    /** 应用启动初始化（创建目录、加载索引） */
    void init();

    /**
     * 为一次文件修改创建快照（同一 turnId 内多次修改复用同一个快照）。
     *
     * @param turnId           轮次 ID
     * @param sessionId        会话 ID
     * @param absoluteFilePath 被修改文件的绝对路径
     * @return 快照摘要；无法创建时返回 null（不影响文件写入本身）
     */
    SnapshotSummary createSnapshot(String turnId, Long sessionId, String absoluteFilePath);

    /**
     * 某会话的快照列表（按时间倒序）。
     *
     * @param sessionId 会话 ID
     */
    List<SnapshotSummary> listSnapshots(Long sessionId);

    /**
     * 回滚预览：列出该快照会恢复 / 删除哪些文件。
     *
     * @param snapshotId 快照 ID
     * @return 预览；快照不存在时返回 null
     */
    RollbackPreview previewRollback(String snapshotId);

    /**
     * 回滚整个快照。
     *
     * @param snapshotId 快照 ID
     * @return 是否成功
     */
    boolean rollback(String snapshotId);

    /**
     * 计算某轮次某文件的增删行数（快照后异步补充）。
     *
     * @param turnId           轮次 ID
     * @param absoluteFilePath 文件绝对路径
     */
    void computeDiffStats(String turnId, String absoluteFilePath);

    /**
     * 若该文件相对快照没有任何变化，则丢弃该快照（避免产生「空改动」记录）。
     *
     * @param turnId           轮次 ID
     * @param absoluteFilePath 文件绝对路径
     * @return 是否丢弃了快照
     */
    boolean discardSnapshotIfUnchanged(String turnId, String absoluteFilePath);

    /**
     * 某会话所有文件改动的汇总（改动回滚面板用）。
     *
     * @param sessionId 会话 ID
     */
    SessionChanges getSessionChanges(Long sessionId);

    /**
     * 回滚单个文件到它在最近一次未回滚快照中的内容。
     *
     * @param sessionId    会话 ID
     * @param relativePath 文件相对路径
     * @return 是否成功
     */
    boolean rollbackFile(Long sessionId, String relativePath);

    /**
     * 回滚整个会话的全部改动。
     *
     * @param sessionId 会话 ID
     * @return 是否成功
     */
    boolean rollbackSession(Long sessionId);

    /**
     * 取快照中某文件的原始内容（前端「查看改动前内容」用）。
     *
     * @param sessionId    会话 ID
     * @param relativePath 文件相对路径
     * @return 原始内容；快照里没有该文件时返回 null
     */
    String getSnapshotFileContent(Long sessionId, String relativePath);

    // ==================== 数据类（接口契约的一部分） ====================

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    class SnapshotIndex {
        private long totalSize = 0;
        private List<SnapshotEntry> snapshots = new ArrayList<>();
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    class SnapshotEntry {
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
    class SnapshotMetadata {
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
    class FileEntry {
        private String relativePath;
        /** 文件绝对路径：定位文件以它为准，relativePath 只作展示名（文件在根外时即绝对路径） */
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
    class SessionChanges {
        private int totalFiles;
        private int totalLinesAdded;
        private int totalLinesDeleted;
        private List<SessionFileChange> files = new ArrayList<>();
    }

    @Data
    class SessionFileChange {
        private String relativePath;
        private int linesAdded;
        private int linesDeleted;
        private String snapshotId;
        private String timestamp;
        private boolean wasNewFile;
        private boolean rolledBack;
    }

    @Data
    class SnapshotSummary {
        private String snapshotId;
        private String turnId;
        private Long sessionId;
        private String timestamp;
        private int fileCount;
        private long totalSize;
        private boolean rolledBack;
        /** 该快照所属轮次的用户提问（列表接口回填，非持久化字段） */
        private String turnPrompt;
    }

    @Data
    class RollbackPreview {
        private String snapshotId;
        private String timestamp;
        private List<RollbackFileInfo> files = new ArrayList<>();
    }

    @Data
    class RollbackFileInfo {
        private String relativePath;
        /** "restore" 或 "delete" */
        private String action;
    }
}