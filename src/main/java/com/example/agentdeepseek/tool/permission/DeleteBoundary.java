package com.example.agentdeepseek.tool.permission;

import com.example.agentdeepseek.util.ProjectRootContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 删除边界判定（两区模型 + 三类灾难级禁区）
 *
 * <pre>
 * 项目内 → 直接删除（受保护目录、项目根、大目录阈值等既有规则不变）
 * 项目外 → 移入系统回收站（可恢复；系统不支持回收站时拒绝删除）
 * 禁区   → 磁盘根目录 / 用户主目录本身 / 系统目录，任何模式下都拒绝
 * </pre>
 *
 * <p><b>设计意图</b>：产品默认在项目工作目录内执行任务，但也允许「把桌面的 xxx 删掉」
 * 这类明确的跨目录请求。因此项目外不做一刀切禁止，而是强制走一条可恢复的退路——
 * 系统回收站。三类禁区是「删了就装不回来」的场景（删磁盘根等于清空整块盘、
 * 删系统目录会损坏系统），保留硬拦而不走回收站：系统目录移入回收站本身也可能
 * 损坏系统，或被系统策略直接拒绝。</p>
 *
 * <p><b>为什么用真实路径（toRealPath）</b>：项目内放一个指向 {@code C:\Windows} 的软链接，
 * 若只做字符串前缀比较，删除该软链接目标会被判为「项目内」而绕过禁区。存在的路径统一
 * 解析软链接后再比较，项目根本身也做同样处理，避免「项目根是软链接」时误判为项目外。</p>
 */
public final class DeleteBoundary {

    /** 删除目标所处的边界区域 */
    public enum Zone {
        /** 项目内：直接删除 */
        INSIDE("项目内"),
        /** 项目外：允许删除，但必须走回收站 */
        OUTSIDE("项目外"),
        /** 磁盘根目录（C:\ / D:\ / 类 Unix 的 /）：拒绝 */
        BLOCKED_DISK_ROOT("磁盘根目录"),
        /** 用户主目录本身（不含其子目录）：拒绝 */
        BLOCKED_HOME("用户主目录"),
        /** 系统目录（Windows / Program Files / ProgramData、/etc、/usr 等）：拒绝 */
        BLOCKED_SYSTEM("系统目录");

        private final String label;

        Zone(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }

        /** 是否属于「禁止删除」的硬拦区 */
        public boolean isBlocked() {
            return this == BLOCKED_DISK_ROOT || this == BLOCKED_HOME || this == BLOCKED_SYSTEM;
        }
    }

    private DeleteBoundary() {
    }

    /** 使用当前项目根与运行环境判定 */
    public static Zone classify(Path target) {
        return classify(target, defaultProjectRoot(), defaultHome(), defaultSystemRoots());
    }

    /** 使用指定的项目根判定（其余环境取运行机器默认值） */
    public static Zone classify(Path target, Path projectRoot) {
        return classify(target, projectRoot, defaultHome(), defaultSystemRoots());
    }

    /**
     * 完整判定入口（环境全部显式传入，供自检程序构造固定场景，避免依赖运行机器的实际目录）。
     *
     * <p>判定顺序：磁盘根 → 系统目录 → 用户主目录本身 → 项目内 → 项目外。
     * 系统目录优先于项目内，是为了防御「项目恰好位于系统目录下」的极端配置。</p>
     */
    public static Zone classify(Path target, Path projectRoot, Path home, List<Path> systemRoots) {
        if (target == null) {
            return Zone.OUTSIDE;
        }
        Path abs = canonical(target);

        // 1) 磁盘根目录（C:\ / D:\ / 类 Unix 的 /）
        Path diskRoot = abs.getRoot();
        if (diskRoot != null && abs.equals(diskRoot)) {
            return Zone.BLOCKED_DISK_ROOT;
        }

        // 2) 系统目录（含其全部子目录）
        if (systemRoots != null) {
            for (Path sys : systemRoots) {
                if (sys != null && abs.startsWith(canonical(sys))) {
                    return Zone.BLOCKED_SYSTEM;
                }
            }
        }

        // 3) 用户主目录「本身」——桌面/下载/文档等子目录不在此拦，由项目内外判定接手
        if (home != null && abs.equals(canonical(home))) {
            return Zone.BLOCKED_HOME;
        }

        // 4) 项目内
        if (projectRoot != null && abs.startsWith(canonical(projectRoot))) {
            return Zone.INSIDE;
        }

        return Zone.OUTSIDE;
    }

    // ==================== 环境默认值 ====================

    private static Path defaultProjectRoot() {
        String root = ProjectRootContext.get();
        return (root == null || root.isBlank()) ? null : Paths.get(root);
    }

    private static Path defaultHome() {
        String home = System.getProperty("user.home");
        return (home == null || home.isBlank()) ? null : Paths.get(home);
    }

    /**
     * 当前平台的系统目录清单。
     *
     * <p>只列「删掉就会破坏系统或已安装程序」的顶层目录；{@code /var}、{@code /tmp}
     * 等允许清理的目录不列入。Windows 侧优先读环境变量（兼容系统装在非 C 盘的机器），
     * 缺失时按系统盘拼默认路径兜底。</p>
     */
    private static List<Path> defaultSystemRoots() {
        List<Path> roots = new ArrayList<>();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            addIfPresent(roots, System.getenv("SystemRoot"));
            addIfPresent(roots, System.getenv("ProgramFiles"));
            addIfPresent(roots, System.getenv("ProgramFiles(x86)"));
            addIfPresent(roots, System.getenv("ProgramData"));
            String systemDrive = System.getenv("SystemDrive");
            if (systemDrive != null && !systemDrive.isBlank()) {
                roots.add(Paths.get(systemDrive + "\\Windows"));
                roots.add(Paths.get(systemDrive + "\\Program Files"));
                roots.add(Paths.get(systemDrive + "\\Program Files (x86)"));
                roots.add(Paths.get(systemDrive + "\\ProgramData"));
            }
        } else {
            for (String dir : new String[]{"/etc", "/usr", "/bin", "/sbin", "/boot", "/dev", "/proc", "/sys",
                    "/System", "/Library", "/Applications"}) {
                roots.add(Paths.get(dir));
            }
        }
        return roots;
    }

    private static void addIfPresent(List<Path> roots, String value) {
        if (value != null && !value.isBlank()) {
            roots.add(Paths.get(value));
        }
    }

    /**
     * 规范化 + 解析软链接：存在的路径取真实路径，防止「项目内软链接指向系统目录」绕过判定；
     * 不存在的路径（即将创建）退回普通规范化。
     */
    private static Path canonical(Path path) {
        Path abs = path.toAbsolutePath().normalize();
        try {
            if (Files.exists(abs)) {
                return abs.toRealPath();
            }
            /*
              不存在的路径（即将创建的文件）：对最近存在的祖先取真实路径，再拼回剩余段。
              否则 Windows 短名（如 RUNNER~1）会让「项目根 realpath」与「新文件短名路径」
              前缀比较失败，把项目内的新文件误判成项目外。
             */
            Path existing = abs.getParent();
            Path remainder = abs.getFileName();
            while (existing != null && !Files.exists(existing)) {
                Path name = existing.getFileName();
                remainder = (name == null) ? remainder : (remainder == null ? name : name.resolve(remainder));
                existing = existing.getParent();
            }
            if (existing != null && remainder != null) {
                return existing.toRealPath().resolve(remainder).normalize();
            }
        } catch (Exception ignored) {
            // 权限不足 / 竞态删除等场景退回规范化路径，不阻断主流程
        }
        return abs;
    }
}
