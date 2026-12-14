package com.example.agentdeepseek.knowledge.service.skill;

import java.nio.file.Path;
import java.util.List;

/**
 * 技能附件仓库：用户数据区下的目录约定 + 实时扫描。
 *
 * <p><b>不把附件清单存数据库，每次实时扫磁盘。</b>用户完全可能用文件管理器直接往目录里拖文件，
 * 我们不该要求「必须先上传」才能生效。实时扫描的代价只是一次目录遍历，
 * 换来的是「放进去就能用」。</p>
 *
 * <p>目录根解析与 {@code DetourHintCacheStore} 保持一致：优先 {@code -Dapp.userdata}
 * （Electron 启动时传入），缺失时退到 {@code user.dir/runtime}（IDE 直接运行时的开发场景）。</p>
 *
 * <p><b>为什么常量与静态方法放在接口里</b>：{@code CATEGORIES / IMPORT_MAX_FILE_BYTES} 等被
 * 导出器、导入器、工具、控制器共同引用（导入侧的限制要在导出时提前提示用户），
 * {@code humanSize} 是纯格式化函数。放接口可以保持 {@code SkillAssetService.XXX} 的引用形式不变，
 * 实现类只承担真正的文件系统操作。</p>
 */
public interface SkillAssetService {

    /** 三类附件子目录（与 Agent Skills 规范一致） */
    List<String> CATEGORIES = List.of("scripts", "references", "assets");

    /** 每类最多列出多少个文件：超过就截断，避免一个几百文件的目录把上下文刷满 */
    int MAX_FILES_PER_CATEGORY = 20;

    /**
     * 导入时单个附件的大小上限。
     *
     * <p>放在这里而不是导入器里，是因为<b>导出也需要引用它</b>：导出本身是全量的
     * （不丢用户的东西），但要提前告诉用户「对方导入时会跳过哪些」。
     * 两边共用一个常量，限制调整时不会漏改一处。</p>
     */
    long IMPORT_MAX_FILE_BYTES = 10L * 1024 * 1024;

    /** 导入时的附件总数上限，同理导出侧会引用它做提示 */
    int IMPORT_MAX_FILE_COUNT = 50;

    /**
     * 技能目录根（所有技能的父目录）。
     * <p>只做路径拼接，不保证存在——调用方需要时自己判断。</p>
     */
    Path skillsRoot();

    /** 某个技能的目录（不保证存在） */
    Path skillDir(long skillId);

    /**
     * 扫描某个技能的附件。
     *
     * <p>目录不存在 = 没有附件（正常状态，不是错误）。扫描失败也只记日志返回空清单——
     * 附件是锦上添花，绝不能让「技能加载」因为一个坏文件而失败。</p>
     */
    AssetListing list(long skillId);

    /**
     * 确保技能目录存在（导入附件、或首次写入时用）。
     * <p>同时把三个子目录建出来——空目录本身就是一种「说明书」，
     * 用户打开目录一眼就知道脚本该放哪儿。</p>
     */
    boolean ensureDir(long skillId);

    /**
     * 把一段内容写入技能目录下的指定相对路径（导入附件用）。
     *
     * <p><b>必须做越界校验</b>：{@code relativePath} 来自外部文件结构，
     * 一个 {@code "../../evil"} 就能写到用户数据区之外。实现必须解析后强制检查
     * 目标仍在技能目录内，不通过直接拒绝。</p>
     *
     * @param skillId      技能 ID
     * @param relativePath 相对技能目录的路径（如 {@code scripts/rotate.py}）
     * @param content      文件内容
     * @return 是否写入成功
     */
    boolean writeAsset(long skillId, String relativePath, byte[] content);

    /**
     * 删除某个技能的整个附件目录（删除技能时调用）。
     *
     * <p><b>失败只记日志，不抛异常</b>：技能已经从数据库删掉了，如果因为某个附件文件被占用
     * 就让整个删除操作失败，用户会看到「技能删不掉」这种更糟糕的结果。
     * 残留目录下次 {@link #ensureDir} 时会被复用，不会造成故障。</p>
     *
     * @return 是否清理成功（供调用方决定要不要在结果里提一句）
     */
    boolean deleteSkillDir(long skillId);

    /** 人类可读的文件大小（写进提示词给模型看，不需要精确到字节） */
    static String humanSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /**
     * 单个附件。
     *
     * @param category     类别目录名（scripts / references / assets）
     * @param relativePath 相对技能目录的路径（含类别前缀，如 {@code scripts/rotate.py}）
     * @param sizeBytes    文件大小
     * @param oversized    是否超过逐个列举的大小上限（此时不保证能用工具直接读）
     */
    record Asset(String category, String relativePath, long sizeBytes, boolean oversized) {
    }

    /**
     * 扫描结果。
     *
     * @param dir       技能目录绝对路径（要写进提示词，让模型知道该往哪儿找）
     * @param assets    附件清单（按类别 + 路径排序）
     * @param truncated 是否因为文件过多被截断
     */
    record AssetListing(Path dir, List<Asset> assets, boolean truncated) {

        /** 是否有任何附件 */
        public boolean isEmpty() {
            return assets.isEmpty();
        }
    }
}