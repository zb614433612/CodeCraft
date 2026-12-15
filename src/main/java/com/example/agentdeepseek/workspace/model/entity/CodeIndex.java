package com.example.agentdeepseek.workspace.model.entity;

import lombok.Data;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 项目级 Java 符号索引。
 *
 * <p><b>为什么要有它</b>：靠正则扫全项目，每点一次都要读几千个文件，
 * 而且分不清「方法定义」和「方法调用」（{@code toList(} 里含 {@code List(} 就是典型误判）。
 * 这里改用 javac 语法树一次性解析出「类型 / 方法 / 实现关系」，跳转时只查内存表 —— O(1)。</p>
 *
 * <p><b>结构参考 IntelliJ 的 Stub Index</b>：</p>
 * <ul>
 *   <li>{@code files}：相对路径 → mtime+size，用于增量判断；</li>
 *   <li>{@code symbols}：相对路径 → 该文件声明的符号（这是**落盘**的权威数据）；</li>
 *   <li>运行期再展开成若干倒排表（不落盘，加载后由 {@link #rebuildInverted()} 重建）。</li>
 * </ul>
 *
 * <p>只存跨文件可见的声明（类型、方法），不存语句、局部变量 —— 与 IDEA 的 stub 取舍一致。</p>
 */
@Data
public class CodeIndex {

    /**
     * 索引格式版本：结构变了就 +1，旧缓存自动失效重建。
     *
     * <p>4.2.1 从 1 升到 2：解析器从 javac Tree API 换成了 Eclipse JDT，
     * 符号的签名格式（参数类型渲染）有细微差异，旧缓存不该继续用。</p>
     */
    public static final int VERSION = 2;

    private int version = VERSION;
    private String root;
    private long builtAt;

    /** 相对路径 → 文件戳（增量更新用） */
    private Map<String, FileStamp> files = new LinkedHashMap<>();

    /** 相对路径 → 该文件声明的符号（落盘数据） */
    private Map<String, FileSymbols> symbols = new LinkedHashMap<>();

    // ==================== 运行期倒排表（transient，不落盘） ====================

    /** 简单类名 → 类型（可能重名：不同包下的同名类） */
    private transient Map<String, List<TypeSymbol>> bySimpleName;

    /** 全限定名 → 类型 */
    private transient Map<String, TypeSymbol> byFqn;

    /** 方法简单名 → 方法 */
    private transient Map<String, List<MethodSymbol>> byMethodName;

    /** "OwnerFqn#method" → 方法 */
    private transient Map<String, List<MethodSymbol>> byOwnerAndName;

    /** 接口简单名 → 实现它的类型 */
    private transient Map<String, List<TypeSymbol>> byInterface;

    // ==================== 数据结构 ====================

    @Data
    public static class FileStamp {
        private long mtime;
        private long size;
    }

    @Data
    public static class FileSymbols {
        private String packageName = "";
        private List<TypeSymbol> types = new ArrayList<>();
        private List<MethodSymbol> methods = new ArrayList<>();
    }

    /** 类型声明（class / interface / enum / record / annotation） */
    @Data
    public static class TypeSymbol {
        /** 全限定名，如 com.demo.OrderService */
        private String fqn;
        private String simpleName;
        /** class / interface / enum / record / annotation */
        private String kind;
        private int line;
        /** 相对项目根的文件路径 */
        private String file;
        private String packageName = "";
        /** implements 的简单名列表 */
        private List<String> interfaces = new ArrayList<>();
        /** extends 的简单名（类继承 / 接口多继承只取第一个） */
        private String superClass;
    }

    /** 方法声明（不含构造器） */
    @Data
    public static class MethodSymbol {
        private String name;
        /** 所属类型简单名 */
        private String owner;
        /** 所属类型全限定名 */
        private String ownerFqn;
        private String file;
        private int line;
        /** 形如 "AgentConfig update(Long, AgentConfig)"，截断 160 字 */
        private String signature;
        /** 抽象方法（接口里的声明 / abstract 方法），实现在别处 */
        private boolean abstractMethod;
    }

    // ==================== 倒排表构建与查询 ====================

    /**
     * 重建运行期倒排表。
     *
     * <p>纯内存操作：4000 文件、几万条符号大约几十毫秒，
     * 所以「增量更新后整表重建」比维护复杂的增删逻辑更划算。</p>
     */
    public void rebuildInverted() {
        Map<String, List<TypeSymbol>> simple = new HashMap<>();
        Map<String, TypeSymbol> fqn = new HashMap<>();
        Map<String, List<MethodSymbol>> methods = new HashMap<>();
        Map<String, List<MethodSymbol>> ownerMethods = new HashMap<>();
        Map<String, List<TypeSymbol>> interfaces = new HashMap<>();

        for (Map.Entry<String, FileSymbols> entry : symbols.entrySet()) {
            String file = entry.getKey();
            FileSymbols fs = entry.getValue();
            if (fs == null) {
                continue;
            }
            if (fs.getTypes() != null) {
                for (TypeSymbol t : fs.getTypes()) {
                    t.setFile(file);
                    if (t.getSimpleName() != null) {
                        simple.computeIfAbsent(t.getSimpleName(), k -> new ArrayList<>()).add(t);
                    }
                    if (t.getFqn() != null) {
                        fqn.putIfAbsent(t.getFqn(), t);
                    }
                }
            }
            if (fs.getMethods() != null) {
                for (MethodSymbol m : fs.getMethods()) {
                    m.setFile(file);
                    if (m.getName() != null) {
                        methods.computeIfAbsent(m.getName(), k -> new ArrayList<>()).add(m);
                    }
                    if (m.getOwnerFqn() != null) {
                        ownerMethods.computeIfAbsent(m.getOwnerFqn() + "#" + m.getName(),
                                k -> new ArrayList<>()).add(m);
                    }
                }
            }
        }

        // 实现关系：implements 的每个接口名都指向这个类
        for (List<TypeSymbol> group : simple.values()) {
            for (TypeSymbol t : group) {
                if (t.getInterfaces() == null) {
                    continue;
                }
                for (String itf : t.getInterfaces()) {
                    interfaces.computeIfAbsent(itf, k -> new ArrayList<>()).add(t);
                }
            }
        }

        this.bySimpleName = simple;
        this.byFqn = fqn;
        this.byMethodName = methods;
        this.byOwnerAndName = ownerMethods;
        this.byInterface = interfaces;
    }

    private void ensureInverted() {
        if (bySimpleName == null) {
            rebuildInverted();
        }
    }

    /** 按简单名（或全限定名）查类型 */
    public List<TypeSymbol> typesNamed(String name) {
        ensureInverted();
        List<TypeSymbol> result = new ArrayList<>(bySimpleName.getOrDefault(name, List.of()));
        TypeSymbol exact = byFqn.get(name);
        if (exact != null && !result.contains(exact)) {
            result.add(exact);
        }
        return result;
    }

    /** 按方法名查所有方法 */
    public List<MethodSymbol> methodsNamed(String name) {
        ensureInverted();
        return byMethodName.getOrDefault(name, List.of());
    }

    /** 查某类型（全限定名）下的同名方法 */
    public List<MethodSymbol> methodsOf(String ownerFqn, String name) {
        ensureInverted();
        if (ownerFqn == null) {
            return List.of();
        }
        return byOwnerAndName.getOrDefault(ownerFqn + "#" + name, List.of());
    }

    /** 查实现了某接口的类型（按接口简单名） */
    public List<TypeSymbol> implementationsOf(String interfaceName) {
        ensureInverted();
        return byInterface.getOrDefault(interfaceName, List.of());
    }

    /** 索引里的文件总数（对外展示/诊断用） */
    public int fileCount() {
        return files == null ? 0 : files.size();
    }

    /**
     * 项目内所有类型简单名。
     *
     * <p>给前端画「可跳转」下划线用：不在这个集合里的大写词（{@code String} / {@code List} 等
     * JDK 类型、三方库类型）跳不过去，就不该画线。</p>
     */
    public java.util.Set<String> typeNames() {
        ensureInverted();
        return bySimpleName.keySet();
    }

    /** 项目内所有方法简单名（同上，供前端过滤下划线） */
    public java.util.Set<String> methodNames() {
        ensureInverted();
        return byMethodName.keySet();
    }

    /** 取某个文件（相对路径）定义的符号；文件不在索引里返回 null */
    public FileSymbols symbolsOf(String relPath) {
        return relPath == null ? null : symbols.get(relPath);
    }
}
